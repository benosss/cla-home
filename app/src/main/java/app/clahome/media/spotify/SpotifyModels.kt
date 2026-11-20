package app.clahome.media.spotify

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SpotifyDevice(
    val id: String? = null,
    val name: String = "",
    val type: String = "",
    @SerialName("is_active") val isActive: Boolean = false,
    @SerialName("is_restricted") val isRestricted: Boolean = false,
)

@Serializable
data class PlayerState(
    val device: SpotifyDevice? = null,
    @SerialName("is_playing") val isPlaying: Boolean = false,
    @SerialName("progress_ms") val progressMs: Long? = null,
)

@Serializable
internal data class DevicesResponse(val devices: List<SpotifyDevice> = emptyList())

@Serializable
internal data class TransferRequest(@SerialName("device_ids") val deviceIds: List<String>, val play: Boolean)

@Serializable
internal data class TokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long = 3600,
    @SerialName("refresh_token") val refreshToken: String? = null,
)

/** OAuth tokens. Never logged; [toString] is redacted. Stored encrypted (see [TokenStore]). */
data class SpotifyTokens(val accessToken: String, val refreshToken: String, val expiresAtWallMs: Long) {
    override fun toString(): String = "SpotifyTokens(<redacted>, expiresAtWallMs=$expiresAtWallMs)"
}

/** Result of one Web API call. [Http] carries the status (and Retry-After for 429), never the body. */
sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>
    data class Http(val code: Int, val retryAfterSec: Long? = null) : ApiResult<Nothing>

    /** No usable connection (or the token store is temporarily unreadable). Worth retrying later. */
    data class Network(val reason: String) : ApiResult<Nothing>
    data object SignedOut : ApiResult<Nothing>
}
