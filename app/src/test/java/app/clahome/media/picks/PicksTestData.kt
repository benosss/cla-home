package app.clahome.media.picks

import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.Packages
import app.clahome.core.QueueItem
import app.clahome.media.spotify.ApiResult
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
) : SpotifyLibraryApi {
    private val recent = ArrayDeque(recent)
    private val playlists = ArrayDeque(playlists)
    private val devices = ArrayDeque(devices)
    var recentCalls = 0
    var playlistCalls = 0
    var deviceCalls = 0
    val plays = mutableListOf<Pair<String, PlayRequest>>()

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
