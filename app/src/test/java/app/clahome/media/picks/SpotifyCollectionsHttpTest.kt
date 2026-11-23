package app.clahome.media.picks

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.OkHttpSpotifyApi
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.PlayOffset
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.SpotifyTokens
import app.clahome.media.spotify.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The Web API calls behind the Media page's playlist view: the playlist and its pages, albums, the playing context. */
class SpotifyCollectionsHttpTest {

    private val server = MockWebServer()
    private val wall = 1_000_000L

    private class MemoryStore(var tokens: SpotifyTokens?) : TokenStore {
        override fun load() = tokens
        override fun save(tokens: SpotifyTokens) { this.tokens = tokens }
        override fun clear() { tokens = null }
    }

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.shutdown()

    private fun api() = OkHttpSpotifyApi(
        clientId = "test-client",
        tokens = MemoryStore(SpotifyTokens("access-1", "refresh-1", wall + 3_600_000, Pkce.SCOPES)),
        io = Dispatchers.IO,
        wallClock = { wall },
        apiBase = server.url("/v1/"),
        tokenUrl = server.url("/api/token"),
    )

    @Test
    fun thePlaylistIsAskedForWithAFieldsFilter() = runTest {
        server.enqueue(MockResponse().setBody(PicksTestData.playlistDetail(total = 3)))
        val r = api().playlist("p1")
        val req = server.takeRequest()
        val url = "http://x${req.path}".toHttpUrl()
        assertEquals("/v1/playlists/p1", url.encodedPath)
        assertEquals(OkHttpSpotifyApi.PLAYLIST_FIELDS, url.queryParameter("fields"))
        assertEquals("Bearer access-1", req.getHeader("Authorization"))
        assertEquals(3, CollectionMapping.songsOf((r as ApiResult.Ok).value.page).size)
    }

    @Test
    fun laterPagesAskForAHundredFromTheOffset() = runTest {
        server.enqueue(MockResponse().setBody(PicksTestData.page(100, 102, 102, next = false)))
        val r = api().playlistTracks("p1", 100, 100)
        val url = "http://x${server.takeRequest().path}".toHttpUrl()
        assertEquals("/v1/playlists/p1/tracks", url.encodedPath)
        assertEquals("100", url.queryParameter("offset"))
        assertEquals("100", url.queryParameter("limit"))
        assertEquals(OkHttpSpotifyApi.PAGE_FIELDS, url.queryParameter("fields"))
        assertEquals(2, CollectionMapping.songsOf((r as ApiResult.Ok).value).size)
    }

    @Test
    fun whenTracksIsGoneTheItemsEndpointIsAsked() = runTest {
        server.enqueue(MockResponse().setResponseCode(410))
        server.enqueue(MockResponse().setBody("""{"total":1,"items":[{"item":{"uri":"spotify:track:t1","name":"Low Tide"}}]}"""))
        val r = api().playlistTracks("p1", 0, 100)
        server.takeRequest()
        val url = "http://x${server.takeRequest().path}".toHttpUrl()
        assertEquals("/v1/playlists/p1/items", url.encodedPath)
        assertEquals(null, url.queryParameter("fields"))
        assertEquals(listOf("Low Tide"), CollectionMapping.songsOf((r as ApiResult.Ok).value).map { it.title })
    }

    @Test
    fun anIdCanOnlyBeOnePathSegment() = runTest {
        server.enqueue(MockResponse().setBody("{}"))
        api().playlist("p1/../../me")
        assertEquals("/v1/playlists/p1me", "http://x${server.takeRequest().path}".toHttpUrl().encodedPath)
    }

    @Test
    fun albumsAndTheirPages() = runTest {
        server.enqueue(MockResponse().setBody(PicksTestData.ALBUM_JSON))
        server.enqueue(MockResponse().setBody("""{"total":60,"next":null,"items":[]}"""))
        val a = api()
        assertEquals("Low Tide Radio", (a.album("a1") as ApiResult.Ok).value.name)
        assertEquals("/v1/albums/a1", server.takeRequest().path)
        a.albumTracks("a1", 50, 50)
        assertEquals("/v1/albums/a1/tracks?offset=50&limit=50", server.takeRequest().path)
    }

    @Test
    fun thePlayingContextComesFromThePlayer() = runTest {
        server.enqueue(MockResponse().setBody(PicksTestData.PLAYER_JSON))
        server.enqueue(MockResponse().setResponseCode(204))
        val a = api()
        val p = CollectionMapping.playing((a.currentPlayback() as ApiResult.Ok).value)
        assertEquals("/v1/me/player", server.takeRequest().path)
        assertEquals("spotify:playlist:p1", p?.contextUri)
        assertEquals(ApiResult.Ok(null), a.currentPlayback())
    }

    @Test
    fun aSongPlaysInItsContextAndShuffleIsItsOwnCall() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))
        val a = api()
        a.play("unit-id", PlayRequest(contextUri = "spotify:playlist:p1", offset = PlayOffset(uri = "spotify:track:s2")))
        assertEquals("""{"context_uri":"spotify:playlist:p1","offset":{"uri":"spotify:track:s2"}}""", server.takeRequest().body.readUtf8())
        a.shuffle("unit-id", true)
        val shuffle = server.takeRequest()
        assertEquals("PUT", shuffle.method)
        assertEquals("/v1/me/player/shuffle?state=true&device_id=unit-id", shuffle.path)
    }
}
