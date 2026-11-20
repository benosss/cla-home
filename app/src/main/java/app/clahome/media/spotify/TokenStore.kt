package app.clahome.media.spotify

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface TokenStore {
    fun load(): SpotifyTokens?
    fun save(tokens: SpotifyTokens)
    fun clear()
}

/**
 * Tokens encrypted at rest with an AES-256-GCM key that never leaves the Android Keystore. The ciphertext
 * (IV + GCM output) lives in a private SharedPreferences file. If the key is ever lost or invalidated, the
 * blob can't be decrypted and the user is simply signed out.
 *
 * Use off the main thread (Keystore calls are binder calls). Credential-encrypted storage: only after unlock.
 */
class KeystoreTokenStore(context: Context) : TokenStore {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE) }
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Stored(val access: String, val refresh: String, val expiresAtWallMs: Long)

    @Synchronized
    override fun load(): SpotifyTokens? {
        val blob = prefs.getString(KEY_BLOB, null) ?: return null
        return try {
            val bytes = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            cipher.updateAAD(AAD)
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            val s = json.decodeFromString(Stored.serializer(), String(plain, Charsets.UTF_8))
            SpotifyTokens(s.access, s.refresh, s.expiresAtWallMs)
        } catch (e: GeneralSecurityException) {
            clear()
            null
        } catch (e: IllegalArgumentException) {
            clear()
            null
        }
    }

    @Synchronized
    override fun save(tokens: SpotifyTokens) {
        val plain = json.encodeToString(Stored.serializer(), Stored(tokens.accessToken, tokens.refreshToken, tokens.expiresAtWallMs))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key()) // The Keystore picks a fresh random IV.
        cipher.updateAAD(AAD)
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(KEY_BLOB, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    @Synchronized
    override fun clear() {
        prefs.edit().clear().apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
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

    private companion object {
        const val FILE = "spotify_tokens"
        const val KEY_BLOB = "blob"
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "clahome.spotify.tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val AAD = "clahome-spotify-v1".toByteArray(Charsets.US_ASCII)
    }
}
