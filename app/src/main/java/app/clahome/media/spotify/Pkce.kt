package app.clahome.media.spotify

import android.net.Uri
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Authorization Code + PKCE (RFC 7636) for a public client: no client secret anywhere. */
object Pkce {
    const val REDIRECT_URI = "clahome://callback"
    /**
     * What the sign-in asks for: playback state and control (handoff, play on the car), recently played and the
     * owner's playlists (the music card's Recent and Playlists chips).
     */
    const val SCOPES = "user-read-playback-state user-modify-playback-state user-read-recently-played " +
        "playlist-read-private playlist-read-collaborative"

    /** What sign-ins before round 3 granted. Tokens stored without a scope record carry exactly these. */
    const val LEGACY_SCOPES = "user-read-playback-state user-modify-playback-state"

    const val SCOPE_RECENTLY_PLAYED = "user-read-recently-played"
    const val SCOPE_PLAYLISTS_PRIVATE = "playlist-read-private"
    const val SCOPE_PLAYLISTS_COLLABORATIVE = "playlist-read-collaborative"
    const val SCOPE_MODIFY_PLAYBACK = "user-modify-playback-state"
    const val SCOPE_READ_PLAYBACK = "user-read-playback-state"

    /** A space-separated scope string as a set. */
    fun scopeSet(scopes: String): Set<String> = scopes.split(' ', '\t', '\n').filter { it.isNotBlank() }.toSet()
    const val AUTHORIZE_URL = "https://accounts.spotify.com/authorize"
    const val TOKEN_URL = "https://accounts.spotify.com/api/token"

    private val random = SecureRandom()
    private const val VERIFIER_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    fun newVerifier(length: Int = 64): String =
        String(CharArray(length) { VERIFIER_CHARS[random.nextInt(VERIFIER_CHARS.length)] })

    fun newState(): String = newVerifier(24)

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun authorizeUrl(clientId: String, verifier: String, state: String): String =
        Uri.parse(AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge(verifier))
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", state)
            .build()
            .toString()
}
