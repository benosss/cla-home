package app.clahome.media.picks

import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.QueueItem
import app.clahome.media.spotify.AlbumDetail
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.PlayerState
import app.clahome.media.spotify.PlaylistDetail
import app.clahome.media.spotify.PlaylistTrackPage
import app.clahome.media.spotify.DeviceMatch
import app.clahome.media.spotify.DeviceMatcher
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.PlaylistsResponse
import app.clahome.media.spotify.RecentlyPlayedResponse
import app.clahome.media.spotify.SpotifyDevice
import app.clahome.media.spotify.SpotifyLibraryApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json

/** Fictional data only (spec round 3, section 9): no real titles, people or places. */
internal object PicksTestData {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    fun track(id: String, name: String, artist: String, playedAt: String, art: Boolean = true) = """
        {"track":{"id":"$id","uri":"spotify:track:$id","name":"$name","is_local":false,
          "artists":[{"name":"$artist"}],
          "album":{"images":${if (art) images(id) else "[]"}}},
         "played_at":"$playedAt"}
    """.trimIndent()

    private fun images(id: String) = """[
        {"url":"https://i.example.test/$id-640","width":640,"height":640},
        {"url":"https://i.example.test/$id-300","width":300,"height":300},
        {"url":"https://i.example.test/$id-64","width":64,"height":64}]"""

    fun recentBody(vararg items: String) = """{"items":[${items.joinToString(",")}],"limit":50}"""

    fun playlist(id: String, name: String, total: Int?) = """
        {"id":"$id","uri":"spotify:playlist:$id","name":"$name",
         "images":[{"url":"https://mosaic.example.test/$id","width":null,"height":null}],
         "tracks":${if (total == null) "null" else """{"href":"https://api.example.test/t","total":$total}"""}}
    """.trimIndent()

    fun playlistsBody(vararg items: String) = """{"items":[${items.joinToString(",")}],"total":${items.size}}"""

    val RECENT_JSON = recentBody(
        track("t1", "Ocean Static", "Tidewater", "2026-11-20T18:04:00.000Z"),
        track("t2", "Night Drive", "Tidewater", "2026-11-20T17:58:00.000Z"),
        track("t1", "Ocean Static", "Tidewater", "2026-11-20T17:50:00.000Z"),
        track("t3", "Coastline", "Quiet Pier", "2026-11-20T17:40:00Z"),
        track("t4", "Slow Burn", "Quiet Pier", "2026-11-20T17:30:00.000Z"),
        track("t5", "Paper Moons", "Tidewater", "2026-11-20T17:20:00.000Z"),
    )

    val PLAYLISTS_JSON = playlistsBody(
        playlist("p1", "Drive Home", 38),
        playlist("p2", "Sunday Slow", 21),
        playlist("p3", "Road Mix", 64),
        playlist("p4", "Focus Hour", 15),
    )

    fun recent(): RecentlyPlayedResponse = json.decodeFromString(RecentlyPlayedResponse.serializer(), RECENT_JSON)

    fun playlists(): PlaylistsResponse = json.decodeFromString(PlaylistsResponse.serializer(), PLAYLISTS_JSON)

    /** One playlist song as the fields filter returns it (track [n] of a fictional list). */
    fun song(n: Int, title: String = "Song $n", artist: String = "Tidewater", ms: Long = 200_000L) =
        """{"track":{"uri":"spotify:track:s$n","name":"$title","duration_ms":$ms,"is_local":false,
            "artists":[{"name":"$artist"}],"album":{"uri":"spotify:album:a$n","images":${images("s$n")}}}}"""

    fun page(from: Int, until: Int, total: Int, next: Boolean) =
        """{"total":$total,"next":${if (next) NEXT_URL else "null"},"items":[${(from until until).joinToString(",") { song(it) }}]}"""

    private const val NEXT_URL = "\"https://api.example.test/next\""

    /** A playlist of [total] songs whose first page holds [first]. */
    fun playlistDetail(name: String = "Night Drive", total: Int = 3, first: Int = total) =
        """{"uri":"spotify:playlist:p1","name":"$name","images":${images("p1")},"tracks":${page(0, first, total, first < total)}}"""

    fun detail(body: String): PlaylistDetail = json.decodeFromString(PlaylistDetail.serializer(), body)

    fun trackPage(body: String): PlaylistTrackPage = json.decodeFromString(PlaylistTrackPage.serializer(), body)

    val ALBUM_JSON = """{"uri":"spotify:album:a1","name":"Low Tide Radio","images":${images("a1")},
        "artists":[{"name":"Tidewater"}],"total_tracks":2,
        "tracks":{"total":2,"next":null,"items":[
          {"uri":"spotify:track:x1","name":"Ocean Static","duration_ms":243000,"artists":[{"name":"Tidewater"}]},
          {"uri":"spotify:track:x2","name":"Harbour Lights","duration_ms":301000,"artists":[{"name":"Tidewater"}]}]}}"""

    fun album(): AlbumDetail = json.decodeFromString(AlbumDetail.serializer(), ALBUM_JSON)

    val PLAYER_JSON = """{"is_playing":true,"progress_ms":1000,"device":{"id":"unit","name":"CLA Home","type":"Tablet"},
        "context":{"type":"playlist","uri":"spotify:playlist:p1"},
        "item":{"uri":"spotify:track:s2","name":"Ocean Static","duration_ms":200000,"artists":[{"name":"Tidewater"}]}}"""

    fun player(): PlayerState = json.decodeFromString(PlayerState.serializer(), PLAYER_JSON)

    val ALL_SCOPES: Set<String> = Pkce.scopeSet(Pkce.SCOPES)
    val LEGACY: Set<String> = Pkce.scopeSet(Pkce.LEGACY_SCOPES)

    val unit = SpotifyDevice(id = "unit", name = "CLA Home", type = "Tablet")
    val phone = SpotifyDevice(id = "phone", name = "Owner phone", type = "Smartphone", isActive = true)

    fun media(queue: List<QueueItem> = emptyList(), title: String = "Ocean Static", app: String = Packages.SPOTIFY) = MediaState(
        appPackage = app,
        appLabel = "Spotify",
        title = title,
        artist = "Tidewater",
        album = null,
        art = null,
        durationMs = 200_000,
        positionMs = 0,
        positionUpdatedAtMs = 0,
        isPlaying = true,
        queue = queue,
    )
}

/** A scripted Web API: each list call returns the head of its script (the last answer repeats). */
internal class FakeLibraryApi(
    var scopes: ApiResult<Set<String>> = ApiResult.Ok(PicksTestData.ALL_SCOPES),
    recent: List<ApiResult<RecentlyPlayedResponse>> = listOf(ApiResult.Ok(PicksTestData.recent())),
    playlists: List<ApiResult<PlaylistsResponse>> = listOf(ApiResult.Ok(PicksTestData.playlists())),
    devices: List<ApiResult<List<SpotifyDevice>>> = listOf(ApiResult.Ok(listOf(PicksTestData.phone, PicksTestData.unit))),
    var playResult: ApiResult<Unit> = ApiResult.Ok(Unit),
    var playlistResult: ApiResult<PlaylistDetail> = ApiResult.Ok(PicksTestData.detail(PicksTestData.playlistDetail())),
    /** Pages after the first, by offset. */
    val pages: MutableMap<Int, ApiResult<PlaylistTrackPage>> = mutableMapOf(),
    var albumResult: ApiResult<AlbumDetail> = ApiResult.Ok(PicksTestData.album()),
    var playback: ApiResult<PlayerState?> = ApiResult.Ok(null),
) : SpotifyLibraryApi {
    private val recent = ArrayDeque(recent)
    private val playlists = ArrayDeque(playlists)
    private val devices = ArrayDeque(devices)
    var recentCalls = 0
    var playlistCalls = 0
    var deviceCalls = 0
    val plays = mutableListOf<Pair<String, PlayRequest>>()
    val shuffles = mutableListOf<Pair<String, Boolean>>()
    var playlistCallsById = mutableListOf<String>()
    val pageOffsets = mutableListOf<Int>()
    var playbackCalls = 0

    private fun <T> ArrayDeque<T>.next(): T = if (size > 1) removeFirst() else first()

    fun scriptRecent(vararg results: ApiResult<RecentlyPlayedResponse>) {
        recent.clear()
        recent.addAll(results)
    }

    override suspend fun grantedScopes() = scopes

    override suspend fun recentlyPlayed(limit: Int): ApiResult<RecentlyPlayedResponse> {
        recentCalls++
        return recent.next()
    }

    override suspend fun playlists(limit: Int): ApiResult<PlaylistsResponse> {
        playlistCalls++
        return playlists.next()
    }

    override suspend fun devices(): ApiResult<List<SpotifyDevice>> {
        deviceCalls++
        return devices.next()
    }

    override suspend fun play(deviceId: String, request: PlayRequest): ApiResult<Unit> {
        plays += deviceId to request
        return playResult
    }

    override suspend fun shuffle(deviceId: String, on: Boolean): ApiResult<Unit> {
        shuffles += deviceId to on
        return ApiResult.Ok(Unit)
    }

    override suspend fun currentPlayback(): ApiResult<PlayerState?> {
        playbackCalls++
        return playback
    }

    override suspend fun playlist(id: String): ApiResult<PlaylistDetail> {
        playlistCallsById += id
        return playlistResult
    }

    override suspend fun playlistTracks(id: String, offset: Int, limit: Int): ApiResult<PlaylistTrackPage> {
        pageOffsets += offset
        return pages[offset] ?: ApiResult.Http(500)
    }

    override suspend fun album(id: String): ApiResult<AlbumDetail> = albumResult
}

internal class FakeMedia(initial: MediaState? = null) : MediaRepository {
    override val state = MutableStateFlow(initial)
    val skipped = mutableListOf<QueueItem>()
    override fun next() = Unit
    override fun previous() = Unit
    override fun playPause() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun openApp(packageName: String) = Unit
    override fun skipToQueueItem(item: QueueItem) {
        skipped += item
    }
}

internal class FakeAccount(signedIn: Boolean = true, override val isConfigured: Boolean = true) : PicksAccount, CarSpotify {
    val signedInFlow = MutableStateFlow(signedIn)
    override val isSignedIn: StateFlow<Boolean> = signedInFlow
    val accountFlow = MutableStateFlow<String?>("owner")
    override val accountId: StateFlow<String?> = accountFlow
    var signInOpened = 0
    var spotifyStarts = 0
    var startResult = true
    val remembered = mutableListOf<DeviceMatch>()
    var deviceMatcher = DeviceMatcher(localNames = listOf("CLA Home"))

    override fun openSignIn() {
        signInOpened++
    }

    override fun matcher() = deviceMatcher

    override suspend fun startSpotify(): Boolean {
        spotifyStarts++
        return startResult
    }

    override fun remember(match: DeviceMatch) {
        remembered += match
    }

    /** Uris handed to Spotify's media session; [backgroundResult] false = no session to take them. */
    val backgroundPlays = mutableListOf<String>()
    var backgroundResult = false

    override suspend fun playInBackground(uri: String): Boolean {
        backgroundPlays += uri
        return backgroundResult
    }
}

internal class MemoryPicksStore(var lists: Map<PickTab, List<Pick>> = emptyMap()) : PicksStore {
    var saves = 0
    override fun load() = lists
    override fun save(lists: Map<PickTab, List<Pick>>) {
        saves++
        this.lists = lists.toMap()
    }
    override fun clear() {
        lists = emptyMap()
    }
}
