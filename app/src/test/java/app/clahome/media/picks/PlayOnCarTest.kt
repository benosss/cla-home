package app.clahome.media.picks

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.MatchKind
import app.clahome.media.spotify.PlayOffset
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.SpotifyDevice
import app.clahome.media.spotify.SpotifyLibraryApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tapping a Recent or Playlist cover: the Web API on the unit's device, else Spotify's media session, else (parked only) the deep link. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayOnCarTest {

    private val track = Pick("spotify:track:t1", "Ocean Static", "Tidewater", null, Pick.Kind.TRACK)
    private val playlist = Pick("spotify:playlist:p1", "Drive Home", "38 songs", null, Pick.Kind.PLAYLIST)

    private class Run(val route: PlayRoute, val links: List<String>, val sleeps: List<Long>)

    private suspend fun TestScope.play(
        api: SpotifyLibraryApi,
        account: FakeAccount = FakeAccount(),
        pick: Pick = track,
        linkWorks: Boolean = true,
        parked: Boolean = true,
    ): Run {
        val links = mutableListOf<String>()
        val sleeps = mutableListOf<Long>()
        val route = PlayOnCar(
            api,
            account,
            backgroundScope,
            deepLink = { links += it; linkWorks },
            parked = { parked },
            sleep = { sleeps += it; delay(it) },
        ).play(pick)
        return Run(route, links, sleeps)
    }

    @Test
    fun aTrackPlaysOnTheUnitWithUris() = runTest {
        val api = FakeLibraryApi()
        val account = FakeAccount()
        val run = play(api, account)
        assertEquals(PlayRoute.WEB_API, run.route)
        assertEquals(listOf("unit" to PlayRequest(uris = listOf("spotify:track:t1"))), api.plays)
        assertTrue(run.links.isEmpty())
        assertEquals(MatchKind.NAME, account.remembered.single().kind)
    }

    @Test
    fun aPlaylistPlaysWithContextUri() = runTest {
        val api = FakeLibraryApi()
        assertEquals(PlayRoute.WEB_API, play(api, pick = playlist).route)
        assertEquals(listOf("unit" to PlayRequest(contextUri = "spotify:playlist:p1")), api.plays)
    }

    @Test
    fun theRequestBodiesAreWhatSpotifyExpects() {
        val json = PicksTestData.json
        assertEquals("""{"uris":["spotify:track:t1"]}""", json.encodeToString(PlayRequest.serializer(), PlayOnCar.requestFor(track)!!))
        assertEquals("""{"context_uri":"spotify:playlist:p1"}""", json.encodeToString(PlayRequest.serializer(), PlayOnCar.requestFor(playlist)!!))
        assertEquals(null, PlayOnCar.requestFor(Pick("queue:3", "Night Drive", "", null, Pick.Kind.QUEUE_ITEM, 3)))
        assertEquals(null, PlayOnCar.requestFor(track.copy(key = "https://open.example.test/t1")))
    }

    @Test
    fun whenTheUnitIsntListedSpotifyIsStartedAndTheNewDeviceUsed() = runTest {
        val appeared = SpotifyDevice(id = "new", name = "Head unit", type = "Automobile")
        val api = FakeLibraryApi(
            devices = listOf(
                ApiResult.Ok(listOf(PicksTestData.phone)),
                ApiResult.Ok(listOf(PicksTestData.phone)),
                ApiResult.Ok(listOf(PicksTestData.phone, appeared)),
            ),
        )
        val account = FakeAccount().apply { deviceMatcher = deviceMatcher.copy(localNames = listOf("Something else")) }
        val run = play(api, account)
        assertEquals(PlayRoute.WEB_API, run.route)
        assertEquals(1, account.spotifyStarts)
        assertEquals("new", api.plays.single().first)
        assertEquals(listOf(1_500L), run.sleeps)
    }

    @Test
    fun noDeviceFallsBackToTheDeepLinkWhenParked() = runTest {
        val api = FakeLibraryApi(devices = listOf(ApiResult.Ok(listOf(PicksTestData.phone))))
        val account = FakeAccount().apply { startResult = false } // Spotify already running but not in Connect
        val run = play(api, account)
        assertEquals(PlayRoute.DEEP_LINK, run.route)
        assertEquals(listOf("spotify:track:t1"), account.backgroundPlays) // the quiet route was tried first
        assertEquals(listOf("spotify:track:t1"), run.links)
        assertTrue(api.plays.isEmpty())
    }

    @Test
    fun spotifysMediaSessionIsTheFallbackAndOpensNoScreen() = runTest {
        val api = FakeLibraryApi(playResult = ApiResult.Http(403))
        val account = FakeAccount().apply { backgroundResult = true }
        for (parked in listOf(true, false)) {
            val run = play(api, account, pick = playlist, parked = parked)
            assertEquals(PlayRoute.MEDIA_SESSION, run.route)
            assertTrue(run.links.isEmpty())
        }
        assertEquals(listOf("spotify:playlist:p1", "spotify:playlist:p1"), account.backgroundPlays)
    }

    @Test
    fun webApiFailuresFallBackToTheDeepLinkWhenParked() = runTest {
        for (failure in listOf(ApiResult.Http(404), ApiResult.Http(403), ApiResult.Http(429, 5), ApiResult.Http(502), ApiResult.SignedOut)) {
            val api = FakeLibraryApi(playResult = failure)
            val run = play(api, pick = playlist)
            assertEquals("$failure", PlayRoute.DEEP_LINK, run.route)
            assertEquals(listOf("spotify:playlist:p1"), run.links)
        }
        val offline = FakeLibraryApi(devices = listOf(ApiResult.Network("offline")))
        assertEquals(PlayRoute.DEEP_LINK, play(offline).route)
        assertTrue(offline.plays.isEmpty())
    }

    @Test
    fun movingAndOfflineNeverOpensTheDeepLink() = runTest {
        val cases = listOf(
            FakeLibraryApi(devices = listOf(ApiResult.Network("offline"))),
            FakeLibraryApi(scopes = ApiResult.SignedOut),
            FakeLibraryApi(scopes = ApiResult.Network("token store unavailable")),
            FakeLibraryApi(playResult = ApiResult.Http(404)),
            FakeLibraryApi(devices = listOf(ApiResult.Ok(listOf(PicksTestData.phone)))),
        )
        for (api in cases) {
            val account = FakeAccount().apply { startResult = false }
            val run = play(api, account, parked = false)
            assertEquals(PlayRoute.DROPPED, run.route)
            assertTrue("moving: no full-screen Spotify over the map", run.links.isEmpty())
            assertEquals(listOf("spotify:track:t1"), account.backgroundPlays)
        }
        val unconfigured = play(FakeLibraryApi(), FakeAccount(isConfigured = false), parked = false)
        assertEquals(PlayRoute.DROPPED, unconfigured.route)
        assertTrue(unconfigured.links.isEmpty())
    }

    @Test
    fun aDroppedConnectionAfterThePlayRequestTriesNothingElse() = runTest {
        // The request may have reached Spotify: a second start would restart the track (or cover the map).
        val api = FakeLibraryApi(playResult = ApiResult.Network("SocketTimeoutException"))
        val account = FakeAccount().apply { backgroundResult = true }
        val run = play(api, account)
        assertEquals(PlayRoute.DROPPED, run.route)
        assertEquals(1, api.plays.size)
        assertTrue(account.backgroundPlays.isEmpty())
        assertTrue(run.links.isEmpty())
    }

    @Test
    fun aSlowWebApiIsCutOffAtTheDeadlineAndNeverOpensAScreenLate() = runTest {
        // Weak signal: every devices() call takes 20 s (the OkHttp call timeout). Nothing may pop up later.
        val slow = SlowApi(FakeLibraryApi(), devicesDelayMs = 20_000)
        val start = currentTime
        val run = play(slow, parked = true)
        assertEquals(PlayOnCar.DEADLINE_MS, currentTime - start)
        assertEquals(PlayRoute.DROPPED, run.route) // the quiet route had no session here, and late = no screen
        assertTrue(run.links.isEmpty())
        advanceTimeBy(60_000)
        assertTrue("the cancelled attempt never plays", slow.inner.plays.isEmpty())

        val quiet = FakeAccount().apply { backgroundResult = true }
        assertEquals(PlayRoute.MEDIA_SESSION, play(SlowApi(FakeLibraryApi(), devicesDelayMs = 20_000), quiet).route)
    }

    @Test
    fun theDeadlinePassingAfterThePlayRequestWasSentTriesNothingElse() = runTest {
        val slow = SlowApi(FakeLibraryApi(), playDelayMs = 20_000)
        val account = FakeAccount().apply { backgroundResult = true }
        val run = play(slow, account)
        assertEquals(PlayRoute.DROPPED, run.route)
        assertTrue(account.backgroundPlays.isEmpty())
        assertTrue(run.links.isEmpty())
    }

    @Test
    fun noAccountNoScopeOrNoClientIdSkipsTheWebApi() = runTest {
        val signedOut = FakeLibraryApi(scopes = ApiResult.SignedOut)
        assertEquals(PlayRoute.DEEP_LINK, play(signedOut).route)
        assertEquals(0, signedOut.deviceCalls)
        val readOnly = FakeLibraryApi(scopes = ApiResult.Ok(setOf("user-read-recently-played")))
        assertEquals(PlayRoute.DEEP_LINK, play(readOnly).route)
        assertEquals(0, readOnly.deviceCalls)
        val unconfigured = FakeLibraryApi()
        assertEquals(PlayRoute.DEEP_LINK, play(unconfigured, FakeAccount(isConfigured = false)).route)
        assertEquals(0, unconfigured.deviceCalls)
    }

    @Test
    fun aDeepLinkWithNoSpotifyAppIsReportedAsFailed() = runTest {
        val api = FakeLibraryApi(scopes = ApiResult.SignedOut)
        assertEquals(PlayRoute.FAILED, play(api, linkWorks = false).route)
    }

    // ---- The Media page: a song in its playlist or album ----

    private suspend fun TestScope.playIn(api: SpotifyLibraryApi, account: FakeAccount, track: String?, shuffle: Boolean?, parked: Boolean = true): Pair<PlayRoute, List<String>> {
        val links = mutableListOf<String>()
        val route = PlayOnCar(api, account, backgroundScope, deepLink = { links += it; true }, parked = { parked }, sleep = {})
            .playInContext("spotify:playlist:p1", track, shuffle)
        return route to links
    }

    @Test
    fun aSongPlaysInItsPlaylistWithAnOffset() = runTest {
        val api = FakeLibraryApi()
        assertEquals(PlayRoute.WEB_API, playIn(api, FakeAccount(), "spotify:track:s2", shuffle = null).first)
        assertEquals(listOf("unit" to PlayRequest(contextUri = "spotify:playlist:p1", offset = PlayOffset(uri = "spotify:track:s2"))), api.plays)
        assertTrue("shuffle left as it was", api.shuffles.isEmpty())
    }

    @Test
    fun playAndShuffleSetSpotifysShuffleAfterThePlay() = runTest {
        val api = FakeLibraryApi()
        playIn(api, FakeAccount(), null, shuffle = false)
        assertEquals(PlayRequest(contextUri = "spotify:playlist:p1"), api.plays.single().second)
        assertEquals(listOf("unit" to false), api.shuffles)
        playIn(api, FakeAccount(), "spotify:track:s7", shuffle = true)
        assertEquals("unit" to true, api.shuffles.last())
    }

    @Test
    fun withoutTheWebApiTheSongItselfGoesToSpotifysSessionAndNeverAScreenWhileMoving() = runTest {
        val account = FakeAccount().apply { backgroundResult = true }
        val signedOut = FakeLibraryApi(scopes = ApiResult.SignedOut)
        assertEquals(PlayRoute.MEDIA_SESSION, playIn(signedOut, account, "spotify:track:s2", null, parked = false).first)
        assertEquals(listOf("spotify:track:s2"), account.backgroundPlays)
        // Nothing quiet left: dropped while moving (the deep link would cover the map), the deep link parked.
        val noSession = FakeAccount()
        val moving = playIn(signedOut, noSession, "spotify:track:s2", null, parked = false)
        assertEquals(PlayRoute.DROPPED to emptyList<String>(), moving)
        assertEquals(PlayRoute.DEEP_LINK to listOf("spotify:playlist:p1"), playIn(signedOut, noSession, null, null, parked = true))
    }

    @Test
    fun onlyPlaylistsAndAlbumsAreContexts() {
        assertEquals(null, PlayOnCar.requestForContext("spotify:artist:r1", null))
        assertEquals(PlayRequest(contextUri = "spotify:album:a1"), PlayOnCar.requestForContext("spotify:album:a1", "https://open.example.test/t"))
    }

    /** [inner] with slow devices() and play() calls (virtual time). */
    private class SlowApi(val inner: FakeLibraryApi, val devicesDelayMs: Long = 0, val playDelayMs: Long = 0) : SpotifyLibraryApi by inner {
        override suspend fun devices(): ApiResult<List<SpotifyDevice>> {
            delay(devicesDelayMs)
            return inner.devices()
        }

        override suspend fun play(deviceId: String, request: PlayRequest): ApiResult<Unit> {
            delay(playDelayMs)
            return inner.play(deviceId, request)
        }
    }
}
