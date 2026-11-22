package app.clahome.media.picks

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.OkHttpSpotifyApi
import app.clahome.media.spotify.Pkce
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.SpotifyTokens
import app.clahome.media.spotify.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Web API calls behind the music card's lists and "play on the car", and the scopes kept with the token. */
class SpotifyLibraryHttpTest {

    private val server = MockWebServer()
    private val wall = 1_000_000L

    private class MemoryStore(var tokens: SpotifyTokens?) : TokenStore {
        override fun load() = tokens
        override fun save(tokens: SpotifyTokens) { this.tokens = tokens }
        override fun clear() { tokens = null }
    }

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.shutdown()

    private fun api(store: TokenStore) = OkHttpSpotifyApi(
        clientId = "test-client",
        tokens = store,
        io = Dispatchers.IO,
        wallClock = { wall },
        apiBase = server.url("/v1/"),
        tokenUrl = server.url("/api/token"),
    )

    private fun valid(scopes: String? = Pkce.SCOPES) = MemoryStore(SpotifyTokens("access-1", "refresh-1", wall + 3_600_000, scopes))

    @Test
    fun recentlyPlayedAsksForFiftyAndParses() = runTest {
        server.enqueue(MockResponse().setBody(PicksTestData.RECENT_JSON))
        val r = api(valid()).recentlyPlayed(PicksMapping.FETCH_LIMIT)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/v1/me/player/recently-played?limit=50", req.path)
        assertEquals("Bearer access-1", req.getHeader("Authorization"))
        assertEquals(5, PicksMapping.recent((r as ApiResult.Ok).value).size)
    }

    @Test
    fun playlistsAreTheOwnersOwnAndFollowed() = runTest {
        server.enqueue(MockResponse().setBody(PicksTestData.PLAYLISTS_JSON))
        val r = api(valid()).playlists(PicksMapping.FETCH_LIMIT)
        assertEquals("/v1/me/playlists?limit=50", server.takeRequest().path)
        assertEquals(listOf("38 songs", "21 songs", "64 songs", "15 songs"), PicksMapping.playlists((r as ApiResult.Ok).value).map { it.subtitle })
    }

    @Test
    fun playPutsUrisOrContextUriOnTheUnitsDevice() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(202))
        val a = api(valid())
        assertEquals(ApiResult.Ok(Unit), a.play("unit-id", PlayRequest(uris = listOf("spotify:track:t1"))))
        assertEquals(ApiResult.Ok(Unit), a.play("unit-id", PlayRequest(contextUri = "spotify:playlist:p1")))
        val track = server.takeRequest()
        assertEquals("PUT", track.method)
        assertEquals("/v1/me/player/play?device_id=unit-id", track.path)
        assertEquals("""{"uris":["spotify:track:t1"]}""", track.body.readUtf8())
        assertEquals("""{"context_uri":"spotify:playlist:p1"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun playErrorsKeepTheirStatus() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(ApiResult.Http(404), api(valid()).play("gone", PlayRequest(uris = listOf("spotify:track:t1"))))
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(ApiResult.Http(403), api(valid()).recentlyPlayed(50))
    }

    @Test
    fun scopesComeFromTheStoredTokenWithoutANetworkCall() = runTest {
        assertEquals(ApiResult.Ok(PicksTestData.ALL_SCOPES), api(valid()).grantedScopes())
        assertEquals("a token from before round 3", ApiResult.Ok(PicksTestData.LEGACY), api(valid(scopes = null)).grantedScopes())
        assertEquals(ApiResult.SignedOut, api(MemoryStore(null)).grantedScopes())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun theSignInAsksForTheNewScopesAndKeepsWhatSpotifyGranted() = runTest {
        for (scope in listOf("user-read-recently-played", "playlist-read-private", "playlist-read-collaborative", "user-modify-playback-state", "user-read-playback-state")) {
            assertTrue(scope, scope in Pkce.scopeSet(Pkce.SCOPES))
        }
        val store = MemoryStore(null)
        server.enqueue(MockResponse().setBody("""{"access_token":"a","expires_in":3600,"refresh_token":"r","scope":"user-read-recently-played user-read-playback-state"}"""))
        assertEquals(ApiResult.Ok(Unit), api(store).exchangeCode("the-code", "the-verifier"))
        assertEquals(setOf("user-read-recently-played", "user-read-playback-state"), store.tokens!!.grantedScopes())
    }

    @Test
    fun aRefreshKeepsTheScopesWhenSpotifyDoesntRepeatThem() = runTest {
        val store = MemoryStore(SpotifyTokens("old", "refresh-1", wall - 1, Pkce.SCOPES))
        server.enqueue(MockResponse().setBody("""{"access_token":"new","expires_in":3600}"""))
        server.enqueue(MockResponse().setBody(PicksTestData.PLAYLISTS_JSON))
        assertTrue(api(store).playlists(50) is ApiResult.Ok)
        assertEquals(Pkce.SCOPES, store.tokens!!.scopes)
        assertEquals("new", store.tokens!!.accessToken)
    }
}
