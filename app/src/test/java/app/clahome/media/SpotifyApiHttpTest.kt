package app.clahome.media

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.OkHttpSpotifyApi
import app.clahome.media.spotify.SpotifyTokens
import app.clahome.media.spotify.TokenStore
import app.clahome.media.spotify.TokenStoreUnavailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The HTTP layer: status mapping, token refresh, request shapes (MockWebServer, no real network). */
class SpotifyApiHttpTest {

    private val server = MockWebServer()
    private var wall = 1_000_000L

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

    private fun valid() = MemoryStore(SpotifyTokens("access-1", "refresh-1", wall + 3_600_000))

    @Test
    fun noContentMeansNothingPlaying() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        val r = api(valid()).player()
        assertEquals(ApiResult.Ok(null), r)
        assertEquals("Bearer access-1", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun parsesPlayerAndDevices() = runTest {
        server.enqueue(MockResponse().setBody("""{"device":{"id":"p","name":"iPhone","type":"Smartphone","is_active":true},"is_playing":true,"x":1}"""))
        server.enqueue(MockResponse().setBody("""{"devices":[{"id":"u","name":"8227L","type":"Smartphone","is_active":false}]}"""))
        val a = api(valid())
        val p = (a.player() as ApiResult.Ok).value!!
        assertTrue(p.isPlaying)
        assertEquals("p", p.device?.id)
        assertEquals("8227L", (a.devices() as ApiResult.Ok).value.single().name)
    }

    @Test
    fun transferSendsDeviceIdsAndPlay() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(ApiResult.Ok(Unit), api(valid()).transfer("unit"))
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/v1/me/player", req.path)
        assertEquals("""{"device_ids":["unit"],"play":true}""", req.body.readUtf8())
    }

    @Test
    fun rateLimitCarriesRetryAfter() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7"))
        assertEquals(ApiResult.Http(429, 7), api(valid()).player())
    }

    @Test
    fun refreshesAnExpiredTokenBeforeCalling() = runTest {
        val store = MemoryStore(SpotifyTokens("old", "refresh-1", wall - 1))
        server.enqueue(MockResponse().setBody("""{"access_token":"new","expires_in":3600}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(ApiResult.Ok(null), api(store).player())
        val tokenReq = server.takeRequest()
        assertEquals("/api/token", tokenReq.path)
        val form = tokenReq.body.readUtf8()
        assertTrue(form.contains("grant_type=refresh_token"))
        assertTrue(form.contains("client_id=test-client"))
        assertEquals("Bearer new", server.takeRequest().getHeader("Authorization"))
        assertEquals("refresh-1", store.tokens!!.refreshToken) // kept when Spotify doesn't rotate it
    }

    @Test
    fun retriesOnceAfter401WithARefreshedToken() = runTest {
        val store = valid()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody("""{"access_token":"new","expires_in":3600,"refresh_token":"refresh-2"}"""))
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(ApiResult.Ok(null), api(store).player())
        assertEquals("refresh-2", store.tokens!!.refreshToken)
    }

    @Test
    fun revokedRefreshTokenSignsOut() = runTest {
        val store = MemoryStore(SpotifyTokens("old", "revoked", wall - 1))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        assertEquals(ApiResult.SignedOut, api(store).player())
        assertNull(store.tokens)
        assertEquals(ApiResult.SignedOut, api(store).player())
        assertEquals("no Web API call after the refresh failed", 1, server.requestCount)
    }

    @Test
    fun a401ThatSurvivesTheRefreshIsReportedNotLooped() = runTest {
        val store = valid()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody("""{"access_token":"new","expires_in":3600}"""))
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(ApiResult.Http(401), api(store).player())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun aRefreshThatCantCompleteAfterA401IsOfflineNotUnauthorized() = runTest {
        // A wrong clock just after boot gives an early 401; a dropped connection during the refresh must not read as
        // "this token can't read it" (which would ask for sign-in and drop the offline copy).
        val store = valid()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertTrue(api(store).player() is ApiResult.Network)
        assertEquals("refresh-1", store.tokens!!.refreshToken)

        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(api(store).player() is ApiResult.Network)
    }

    @Test
    fun anUnreadableTokenStoreIsRetryableNotASignOut() = runTest {
        val broken = object : TokenStore {
            override fun load(): SpotifyTokens? = throw TokenStoreUnavailable(IllegalStateException("keystore busy"))
            override fun save(tokens: SpotifyTokens) = throw TokenStoreUnavailable(IllegalStateException("keystore busy"))
            override fun clear() = Unit
        }
        assertTrue(api(broken).player() is ApiResult.Network)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun serverErrorsAndGarbageMapToRetryableResults() = runTest {
        server.enqueue(MockResponse().setResponseCode(502))
        assertEquals(ApiResult.Http(502), api(valid()).transfer("unit"))
        server.enqueue(MockResponse().setBody("not json"))
        assertTrue(api(valid()).devices() is ApiResult.Network)
    }

    @Test
    fun codeExchangeSendsThePkceVerifierAndStoresTokens() = runTest {
        val store = MemoryStore(null)
        server.enqueue(MockResponse().setBody("""{"access_token":"a","expires_in":3600,"refresh_token":"r"}"""))
        assertEquals(ApiResult.Ok(Unit), api(store).exchangeCode("the-code", "the-verifier"))
        val form = server.takeRequest().body.readUtf8()
        assertTrue(form.contains("grant_type=authorization_code"))
        assertTrue(form.contains("code_verifier=the-verifier"))
        assertTrue(form.contains("redirect_uri=clahome%3A%2F%2Fcallback"))
        assertEquals("r", store.tokens!!.refreshToken)
    }

    @Test
    fun tokensNeverAppearInToString() {
        assertTrue("access" !in SpotifyTokens("access-secret", "refresh-secret", 0).toString().substringBefore("expires"))
    }
}
