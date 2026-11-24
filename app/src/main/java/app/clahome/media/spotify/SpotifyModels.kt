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
    /** What the playback was started from (a playlist, an album, an artist...); null for a lone track or a queue. */
    val context: PlayContext? = null,
    /** The track playing (null for an ad or between items). */
    val item: SpotifyTrack? = null,
)

/** `context` of `GET /v1/me/player`: [uri] is a spotify: uri, [type] "playlist", "album", "artist", "show"... */
@Serializable
data class PlayContext(val uri: String? = null, val type: String? = null)

/** `GET /v1/me`: who a token belongs to. Needs no scope for these two fields. */
@Serializable
data class SpotifyUser(val id: String, @SerialName("display_name") val displayName: String? = null)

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
data class SpotifyAlbum(
    val images: List<SpotifyImage>? = null,
    val uri: String? = null,
    val name: String? = null,
)

/** A track as `/me/player/recently-played` returns it (only the fields the music card uses). */
@Serializable
data class SpotifyTrack(
    val id: String? = null,
    val uri: String? = null,
    val name: String? = null,
    val artists: List<SpotifyArtist>? = null,
    val album: SpotifyAlbum? = null,
    @SerialName("is_local") val isLocal: Boolean = false,
    @SerialName("duration_ms") val durationMs: Long? = null,
)

@Serializable
data class PlayHistoryItem(
    val track: SpotifyTrack? = null,
    @SerialName("played_at") val playedAt: String? = null,
    /** Where it was played from (a playlist, an album...), when Spotify knows. */
    val context: PlayContext? = null,
)

/** `GET /v1/me/player/recently-played`. */
@Serializable
data class RecentlyPlayedResponse(val items: List<PlayHistoryItem?> = emptyList())

@Serializable
data class SpotifyTrackCount(val total: Int? = null)

/** `GET /v1/search?type=track`: only the tracks page is read. */
@Serializable
data class SearchResponse(val tracks: SearchTracks? = null)

@Serializable
data class SearchTracks(val items: List<SpotifyTrack?>? = null)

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

/**
 * Body of `PUT /v1/me/player/play`: [uris] for tracks, or [contextUri] for a playlist/album, optionally starting at
 * [offset] (a song of that context). Nulls are omitted.
 */
@Serializable
data class PlayRequest(
    val uris: List<String>? = null,
    @SerialName("context_uri") val contextUri: String? = null,
    val offset: PlayOffset? = null,
)

/** Where in a context playback starts: the song's [uri] (or its [position], 0-based). */
@Serializable
data class PlayOffset(val uri: String? = null, val position: Int? = null)

/** One entry of a playlist's track page. Newer responses name the track "item"; read whichever is present. */
@Serializable
data class PlaylistEntry(val track: SpotifyTrack? = null, val item: SpotifyTrack? = null) {
    val song: SpotifyTrack? get() = track ?: item
}

/** A page of `GET /v1/playlists/{id}/tracks` (or the first page inside the playlist object). */
@Serializable
data class PlaylistTrackPage(
    val items: List<PlaylistEntry?>? = null,
    val total: Int? = null,
    val next: String? = null,
)

/** `GET /v1/playlists/{id}` with the [OkHttpSpotifyApi.PLAYLIST_FIELDS] filter. */
@Serializable
data class PlaylistDetail(
    val uri: String? = null,
    val name: String? = null,
    val images: List<SpotifyImage>? = null,
    val tracks: PlaylistTrackPage? = null,
    /** Newer responses name the track page "items". */
    val items: PlaylistTrackPage? = null,
) {
    val page: PlaylistTrackPage? get() = tracks ?: items
}

/** A page of an album's (simplified) tracks: no album object, the album's own art is used. */
@Serializable
data class AlbumTrackPage(
    val items: List<SpotifyTrack?>? = null,
    val total: Int? = null,
    val next: String? = null,
)

/** `GET /v1/albums/{id}`: the album with its first page of tracks. */
@Serializable
data class AlbumDetail(
    val uri: String? = null,
    val name: String? = null,
    val images: List<SpotifyImage>? = null,
    val artists: List<SpotifyArtist>? = null,
    val tracks: AlbumTrackPage? = null,
    @SerialName("total_tracks") val totalTracks: Int? = null,
)
