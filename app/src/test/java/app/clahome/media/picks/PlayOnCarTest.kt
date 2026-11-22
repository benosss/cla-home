package app.clahome.media.picks

import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.MatchKind
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.SpotifyDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tapping a Recent or Playlist cover: the Web API on the unit's device, else the deep link into Spotify. */
class PlayOnCarTest {

    private val track = Pick("spotify:track:t1", "Ocean Static", "Tidewater", null, Pick.Kind.TRACK)
    private val playlist = Pick("spotify:playlist:p1", "Drive Home", "38 songs", null, Pick.Kind.PLAYLIST)

    private class Run(val route: PlayRoute, val links: List<String>, val sleeps: List<Long>)

    private suspend fun play(api: FakeLibraryApi, account: FakeAccount = FakeAccount(), pick: Pick = track, linkWorks: Boolean = true): Run {
        val links = mutableListOf<String>()
        val sleeps = mutableListOf<Long>()
        val route = PlayOnCar(api, account, deepLink = { links += it; linkWorks }, sleep = { sleeps += it }).play(pick)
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
    fun noDeviceFallsBackToTheDeepLink() = runTest {
        val api = FakeLibraryApi(devices = listOf(ApiResult.Ok(listOf(PicksTestData.phone))))
        val account = FakeAccount().apply { startResult = false } // Spotify already running but not in Connect
        val run = play(api, account)
        assertEquals(PlayRoute.DEEP_LINK, run.route)
        assertEquals(listOf("spotify:track:t1"), run.links)
        assertTrue(api.plays.isEmpty())
    }

    @Test
    fun webApiFailuresFallBackToTheDeepLink() = runTest {
        for (failure in listOf(ApiResult.Http(404), ApiResult.Http(403), ApiResult.Http(429, 5), ApiResult.Http(502), ApiResult.Network("offline"), ApiResult.SignedOut)) {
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
    fun noAccountNoScopeOrNoClientIdGoesStraightToTheDeepLink() = runTest {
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
}
