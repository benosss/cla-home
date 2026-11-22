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
    /** Space-separated scopes this token carries; Spotify sends it on the code exchange and on refreshes. */
    val scope: String? = null,
)

/**
 * OAuth tokens. Never logged; [toString] is redacted. Stored encrypted (see [TokenStore]). [scopes] is the
 * space-separated scope list Spotify granted; null = a token stored before scopes were recorded (it carries
 * [Pkce.LEGACY_SCOPES]).
 */
data class SpotifyTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtWallMs: Long,
    val scopes: String? = null,
) {
    /** The scopes this token can use. */
    fun grantedScopes(): Set<String> = Pkce.scopeSet(scopes ?: Pkce.LEGACY_SCOPES)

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

/** One image Spotify offers for an album or playlist; width and height are null for some playlist images. */
@Serializable
data class SpotifyImage(val url: String? = null, val width: Int? = null, val height: Int? = null)

@Serializable
data class SpotifyArtist(val name: String? = null)

@Serializable
data class SpotifyAlbum(val images: List<SpotifyImage>? = null)

/** A track as `/me/player/recently-played` returns it (only the fields the music card uses). */
@Serializable
data class SpotifyTrack(
    val id: String? = null,
    val uri: String? = null,
    val name: String? = null,
    val artists: List<SpotifyArtist>? = null,
    val album: SpotifyAlbum? = null,
    @SerialName("is_local") val isLocal: Boolean = false,
)

@Serializable
data class PlayHistoryItem(val track: SpotifyTrack? = null, @SerialName("played_at") val playedAt: String? = null)

/** `GET /v1/me/player/recently-played`. */
@Serializable
data class RecentlyPlayedResponse(val items: List<PlayHistoryItem?> = emptyList())

@Serializable
data class SpotifyTrackCount(val total: Int? = null)

/** A simplified playlist from `GET /v1/me/playlists`. Spotify sometimes puts null entries in the list. */
@Serializable
data class SpotifyPlaylist(
    val id: String? = null,
    val uri: String? = null,
    val name: String? = null,
    val images: List<SpotifyImage>? = null,
    val tracks: SpotifyTrackCount? = null,
    /** Newer responses name the track reference "items"; read whichever is present. */
    val items: SpotifyTrackCount? = null,
)

/** `GET /v1/me/playlists`. */
@Serializable
data class PlaylistsResponse(val items: List<SpotifyPlaylist?> = emptyList())

/** Body of `PUT /v1/me/player/play`: [uris] for tracks, or [contextUri] for a playlist/album. Nulls are omitted. */
@Serializable
data class PlayRequest(
    val uris: List<String>? = null,
    @SerialName("context_uri") val contextUri: String? = null,
)
