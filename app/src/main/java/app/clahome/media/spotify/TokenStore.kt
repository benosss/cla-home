package app.clahome.media.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface TokenStore {
    /** null = signed out. Throws [TokenStoreUnavailable] when the store can't be read right now. */
    fun load(): SpotifyTokens?

    /** Throws [TokenStoreUnavailable] when the tokens can't be encrypted right now. */
    fun save(tokens: SpotifyTokens)

    fun clear()
}

/** The Keystore is temporarily unusable (e.g. early at boot). Not a sign-out: try again later. */
class TokenStoreUnavailable(cause: Throwable) : Exception("token store unavailable: ${cause.javaClass.simpleName}", cause)

/** Where the encrypted blob lives. SharedPreferences on the device, a map in tests. */
interface BlobStore {
    fun get(): String?
    fun put(value: String)
    fun remove()
}

/** Authenticated encryption for the token blob. */
interface SecretCipher {
    /** Returns IV + ciphertext + tag. */
    fun encrypt(plain: ByteArray): ByteArray

    /** Throws [AEADBadTagException]/[InvalidKeyException] if the blob or the key is no good. */
    fun decrypt(blob: ByteArray): ByteArray
}

/**
 * Spotify tokens encrypted at rest (REQUIREMENTS D4 "EncryptedSharedPreferences", SPEC section 5 "Keystore-backed
 * encryption"): a JSON blob sealed with AES-256-GCM under a key that never leaves the Android Keystore, stored in
 * a private SharedPreferences file. This is what EncryptedSharedPreferences does, without the deprecated
 * security-crypto/Tink dependency (see docs/CONTRACTS.md section 2).
 *
 * A blob that fails authentication (tampered, or the key was wiped) signs the user out. A Keystore that is
 * merely unavailable raises [TokenStoreUnavailable] and keeps the blob, so a slow boot never signs anyone out.
 *
 * Use off the main thread (Keystore calls are binder calls). Credential-encrypted storage: only after unlock.
 */
class EncryptedTokenStore(private val blobs: BlobStore, private val cipher: SecretCipher) : TokenStore {

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Stored(val access: String, val refresh: String, val expiresAtWallMs: Long, val scopes: String? = null)

    @Synchronized
    override fun load(): SpotifyTokens? {
        val blob = blobs.get() ?: return null
        val plain = try {
            cipher.decrypt(Base64.getDecoder().decode(blob))
        } catch (e: AEADBadTagException) {
            return signOut()
        } catch (e: InvalidKeyException) { // includes KeyPermanentlyInvalidatedException
            return signOut()
        } catch (e: IllegalArgumentException) { // not Base64, or too short to hold an IV
            return signOut()
        } catch (e: GeneralSecurityException) {
            throw TokenStoreUnavailable(e)
        } catch (e: RuntimeException) { // ProviderException and friends from the Keystore daemon
            throw TokenStoreUnavailable(e)
        }
        return try {
            val s = json.decodeFromString(Stored.serializer(), String(plain, Charsets.UTF_8))
            SpotifyTokens(s.access, s.refresh, s.expiresAtWallMs, s.scopes)
        } catch (e: SerializationException) {
            signOut()
        }
    }

    @Synchronized
    override fun save(tokens: SpotifyTokens) {
        val plain = json.encodeToString(Stored.serializer(), Stored(tokens.accessToken, tokens.refreshToken, tokens.expiresAtWallMs, tokens.scopes))
        val sealed = try {
            cipher.encrypt(plain.toByteArray(Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            throw TokenStoreUnavailable(e)
        } catch (e: RuntimeException) {
            throw TokenStoreUnavailable(e)
        }
        blobs.put(Base64.getEncoder().encodeToString(sealed))
    }

    @Synchronized
    override fun clear() = blobs.remove()

    private fun signOut(): SpotifyTokens? {
        blobs.remove()
        return null
    }

    companion object {
        /**
         * The production store: Keystore AES-GCM key, blob in the private `spotify_tokens` preferences. [accountId]
         * null is the single sign-in from before several accounts (key `blob`); an account's own blob is `blob.<id>`.
         */
        fun create(context: Context, accountId: String? = null): EncryptedTokenStore =
            EncryptedTokenStore(PrefsBlobStore(context.applicationContext, accountId?.let { "$KEY_BLOB.$it" } ?: KEY_BLOB), KeystoreCipher())

        private const val KEY_BLOB = "blob"
    }
}

/** Tokens in memory only: a sign-in's code exchange, before the account it belongs to is known. */
class MemoryTokenStore : TokenStore {
    @Volatile private var tokens: SpotifyTokens? = null
    override fun load(): SpotifyTokens? = tokens
    override fun save(tokens: SpotifyTokens) { this.tokens = tokens }
    override fun clear() { tokens = null }
}

/** One encrypted blob ([key]) in a private SharedPreferences file (opened lazily, off the main thread). */
private class PrefsBlobStore(private val context: Context, private val key: String) : BlobStore {
    private val prefs: SharedPreferences by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

    override fun get(): String? = prefs.getString(key, null)

    // commit(): the tokens must be on disk before we report a successful sign-in or refresh (off the main thread).
    @SuppressLint("ApplySharedPref")
    override fun put(value: String) {
        prefs.edit().putString(key, value).commit()
    }

    // Only this blob: the file holds every account's.
    @SuppressLint("ApplySharedPref")
    override fun remove() {
        prefs.edit().remove(key).commit()
    }

    private companion object {
        const val FILE = "spotify_tokens"
    }
}

/** AES-256-GCM with a non-exportable key in the Android Keystore. The Keystore picks a fresh IV per message. */
class KeystoreCipher : SecretCipher {

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(AAD)
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > IV_BYTES) { "blob too short" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
        cipher.updateAAD(AAD)
        return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
    }

    private fun key(): SecretKey {
        val ks = try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
        } catch (e: java.io.IOException) {
            throw java.security.KeyStoreException(e)
        }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "clahome.spotify.tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val AAD = "clahome-spotify-v1".toByteArray(Charsets.US_ASCII)
    }
}
