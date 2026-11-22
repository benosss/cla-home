package app.clahome.media

import app.clahome.media.spotify.BlobStore
import app.clahome.media.spotify.EncryptedTokenStore
import app.clahome.media.spotify.KeystoreCipher
import app.clahome.media.spotify.SecretCipher
import app.clahome.media.spotify.SpotifyTokens
import app.clahome.media.spotify.TokenStoreUnavailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.ProviderException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Tokens at rest: sealed with AES-256-GCM (a JVM key stands in for the Keystore one, same transformation and
 * AAD), never readable in the stored blob, tamper-evident, and a temporarily unavailable Keystore never signs
 * anyone out.
 */
class TokenStoreTest {

    private class MemoryBlobs : BlobStore {
        var value: String? = null
        override fun get() = value
        override fun put(value: String) { this.value = value }
        override fun remove() { value = null }
    }

    /** The production format (IV + ciphertext + tag, same AAD) with a software key. */
    private class JvmGcmCipher(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : SecretCipher {
        var fail: RuntimeException? = null

        override fun encrypt(plain: ByteArray): ByteArray {
            fail?.let { throw it }
            val iv = ByteArray(KeystoreCipher.IV_BYTES).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance(KeystoreCipher.TRANSFORMATION)
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(KeystoreCipher.TAG_BITS, iv))
            c.updateAAD(KeystoreCipher.AAD)
            return iv + c.doFinal(plain)
        }

        override fun decrypt(blob: ByteArray): ByteArray {
            fail?.let { throw it }
            require(blob.size > KeystoreCipher.IV_BYTES)
            val c = Cipher.getInstance(KeystoreCipher.TRANSFORMATION)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(KeystoreCipher.TAG_BITS, blob, 0, KeystoreCipher.IV_BYTES))
            c.updateAAD(KeystoreCipher.AAD)
            return c.doFinal(blob, KeystoreCipher.IV_BYTES, blob.size - KeystoreCipher.IV_BYTES)
        }
    }

    private val tokens = SpotifyTokens("access-SECRET", "refresh-SECRET", 1_234L)

    @Test
    fun roundTripsAndNeverStoresPlaintext() {
        val blobs = MemoryBlobs()
        val store = EncryptedTokenStore(blobs, JvmGcmCipher())
        assertNull(store.load())
        store.save(tokens)
        assertEquals(tokens, store.load())
        val raw = String(Base64.getDecoder().decode(blobs.value!!), Charsets.ISO_8859_1)
        assertFalse(raw.contains("SECRET"))
        assertFalse(blobs.value!!.contains("SECRET"))
    }

    @Test
    fun eachSaveUsesAFreshIv() {
        val blobs = MemoryBlobs()
        val store = EncryptedTokenStore(blobs, JvmGcmCipher())
        store.save(tokens)
        val first = blobs.value
        store.save(tokens)
        assertTrue(first != blobs.value)
    }

    @Test
    fun aTamperedBlobSignsOut() {
        val blobs = MemoryBlobs()
        val store = EncryptedTokenStore(blobs, JvmGcmCipher())
        store.save(tokens)
        val bytes = Base64.getDecoder().decode(blobs.value!!)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        blobs.value = Base64.getEncoder().encodeToString(bytes)
        assertNull(store.load())
        assertNull("the bad blob is removed", blobs.value)
    }

    @Test
    fun aLostKeySignsOut() {
        val blobs = MemoryBlobs()
        EncryptedTokenStore(blobs, JvmGcmCipher()).save(tokens)
        assertNull(EncryptedTokenStore(blobs, JvmGcmCipher()).load()) // a different key: AEADBadTagException
        assertNull(blobs.value)
    }

    @Test
    fun garbageSignsOut() {
        val blobs = MemoryBlobs().apply { value = "%%% not base64 %%%" }
        assertNull(EncryptedTokenStore(blobs, JvmGcmCipher()).load())
        assertNull(blobs.value)
    }

    @Test
    fun anUnavailableKeystoreKeepsTheTokens() {
        val blobs = MemoryBlobs()
        val cipher = JvmGcmCipher()
        val store = EncryptedTokenStore(blobs, cipher)
        store.save(tokens)
        cipher.fail = ProviderException("keystore daemon not ready")
        val thrown = runCatching { store.load() }.exceptionOrNull()
        assertTrue(thrown is TokenStoreUnavailable)
        assertNotNull("not signed out", blobs.value)
        assertTrue(runCatching { store.save(tokens) }.exceptionOrNull() is TokenStoreUnavailable)
        cipher.fail = null
        assertEquals(tokens, store.load())
    }

    @Test
    fun clearSignsOut() {
        val blobs = MemoryBlobs()
        val store = EncryptedTokenStore(blobs, JvmGcmCipher())
        store.save(tokens)
        store.clear()
        assertNull(store.load())
    }

    @Test
    fun grantedScopesSurviveTheStoreAndOldBlobsReadAsLegacy() {
        val blobs = MemoryBlobs()
        val cipher = JvmGcmCipher()
        val store = EncryptedTokenStore(blobs, cipher)
        store.save(tokens.copy(scopes = "user-read-playback-state user-read-recently-played"))
        assertEquals(setOf("user-read-playback-state", "user-read-recently-played"), store.load()!!.grantedScopes())
        // A blob written before scopes were recorded (round 2 and earlier).
        val old = """{"access":"a","refresh":"r","expiresAtWallMs":5}""".toByteArray()
        blobs.value = Base64.getEncoder().encodeToString(cipher.encrypt(old))
        val loaded = store.load()!!
        assertNull(loaded.scopes)
        assertEquals(setOf("user-read-playback-state", "user-modify-playback-state"), loaded.grantedScopes())
    }
}
