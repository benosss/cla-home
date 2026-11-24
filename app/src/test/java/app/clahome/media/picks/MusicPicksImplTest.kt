package app.clahome.media.picks

import app.clahome.core.Packages
import app.clahome.core.QueueItem
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.RecentlyPlayedResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picks orchestration with a fake Web API, a fake clock and an in-memory cache: what each chip shows, when the
 * lists hit the network, sign-in, sign-out, the cache and the taps. Everything runs in backgroundScope (the collectors
 * never end), which only runCurrent() drives.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicPicksImplTest {

    private var now = 1_000_000L
    private val cached = listOf(Pick("spotify:track:t9", "Coastline", "Quiet Pier", null, Pick.Kind.TRACK))

    private class Rig(
        val picks: MusicPicksImpl,
        val api: FakeLibraryApi,
        val account: FakeAccount,
        val store: MemoryPicksStore,
        val media: FakeMedia,
        val visible: MutableStateFlow<Boolean>,
        val online: MutableStateFlow<Boolean>,
        val covers: CountingCovers,
    )

    class CountingCovers : CoverSource {
        var clears = 0
        val requested = mutableListOf<String>()
        override suspend fun cover(url: String, sizePx: Int): androidx.compose.ui.graphics.ImageBitmap? {
            requested += url
            return null
        }
        override fun clear() {
            clears++
        }
    }

    private fun TestScope.rig(
        api: FakeLibraryApi = FakeLibraryApi(),
        account: FakeAccount = FakeAccount(),
        store: MemoryPicksStore = MemoryPicksStore(),
        media: FakeMedia = FakeMedia(),
        visible: Boolean = true,
    ): Rig {
        val io = StandardTestDispatcher(testScheduler)
        val homeVisible = MutableStateFlow(visible)
        val online = MutableStateFlow(true)
        val covers = CountingCovers()
        val picks = MusicPicksImpl(
            scope = backgroundScope,
            io = io,
            clock = { now },
            media = media,
            account = account,
            api = api,
            store = store,
            covers = covers,
            player = PlayOnCar(api, account, backgroundScope, deepLink = { true }, parked = { true }, sleep = {}),
            homeVisible = homeVisible,
            online = online,
            log = {},
        )
        return Rig(picks, api, account, store, media, homeVisible, online, covers)
    }

    private fun Rig.shows(tab: PickTab) = picks.list(tab).value

    private fun titles(list: PickList) = (list as PickList.Ready).items.map { it.title }

    @Test
    fun startLoadsBothListsAndCachesThem() = runTest {
        val r = rig()
        assertEquals(PickList.Loading, r.shows(PickTab.RECENT))
        r.picks.start()
        runCurrent()
        assertEquals(listOf("Ocean Static", "Night Drive", "Coastline", "Slow Burn", "Paper Moons"), titles(r.shows(PickTab.RECENT)))
        assertEquals(false, (r.shows(PickTab.RECENT) as PickList.Ready).stale)
        assertEquals(listOf("Drive Home", "Sunday Slow", "Road Mix", "Focus Hour"), titles(r.shows(PickTab.PLAYLISTS)))
        assertEquals(setOf(PickTab.RECENT, PickTab.PLAYLISTS), r.store.lists.keys)
        assertEquals(1, r.api.recentCalls)
        assertEquals(1, r.api.playlistCalls)
    }

    @Test
    fun anotherPhonesAccountDropsTheListsAndFetchesItsOwnAtOnce() = runTest {
        val r = rig()
        r.picks.start()
        runCurrent()
        assertEquals(1, r.api.recentCalls)
        // Her phone connects: her account has played nothing yet.
        r.api.scriptRecent(ApiResult.Ok(RecentlyPlayedResponse(emptyList())))
        r.account.accountFlow.value = "partner"
        runCurrent()
        assertEquals("fetched again at once, inside the minute", 2, r.api.recentCalls)
        assertEquals(2, r.api.playlistCalls)
        assertEquals(PickList.Empty, r.shows(PickTab.RECENT))
        assertEquals("his Recent is gone from the cache", null, r.store.lists[PickTab.RECENT])
        // The account going from none to known (the old sign-in moved over) is the same account: nothing refetches.
        val fresh = rig()
        fresh.account.accountFlow.value = null
        fresh.picks.start()
        runCurrent()
        fresh.account.accountFlow.value = "owner"
        runCurrent()
        assertEquals(1, fresh.api.recentCalls)
    }

    @Test
    fun theCachedCopyShowsAtOnceAsStaleThenTheFreshOneReplacesIt() = runTest {
        // The Keystore isn't ready at the first refresh (early boot): the restored copy stays, marked stale.
        val api = FakeLibraryApi(scopes = ApiResult.Network("token store unavailable"))
        val r = rig(api = api, store = MemoryPicksStore(mapOf(PickTab.RECENT to cached)))
        r.picks.start()
        runCurrent()
        assertEquals(PickList.Ready(cached, stale = true), r.shows(PickTab.RECENT))
        assertEquals("nothing cached yet: still loading (a retry is due), never \"No playlists yet\"", PickList.Loading, r.shows(PickTab.PLAYLISTS))
        api.scopes = ApiResult.Ok(PicksTestData.ALL_SCOPES)
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals(PickList.Ready(PicksMapping.recent(PicksTestData.recent())), r.shows(PickTab.RECENT))
    }

    @Test
    fun offlineKeepsTheCachedCopyQuietly() = runTest {
        val api = FakeLibraryApi(recent = listOf(ApiResult.Network("UnknownHostException")))
        val r = rig(api = api, store = MemoryPicksStore(mapOf(PickTab.RECENT to cached)))
        r.picks.start()
        runCurrent()
        assertEquals(PickList.Ready(cached, stale = true), r.shows(PickTab.RECENT))
        assertEquals("the cache is kept for next time", cached, r.store.lists[PickTab.RECENT])
        // A server error is just as quiet.
        api.scriptRecent(ApiResult.Http(503))
        now += 60_000
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals(PickList.Ready(cached, stale = true), r.shows(PickTab.RECENT))
    }

    @Test
    fun aTokenWithoutTheNewScopesAsksForSignInWithoutTouchingTheNetwork() = runTest {
        val api = FakeLibraryApi(scopes = ApiResult.Ok(PicksTestData.LEGACY))
        val r = rig(api = api, store = MemoryPicksStore(mapOf(PickTab.RECENT to cached)))
        r.picks.start()
        runCurrent()
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.RECENT))
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.PLAYLISTS))
        assertEquals(0, r.api.recentCalls + r.api.playlistCalls)
        assertTrue("a list the token can't read isn't kept", r.store.lists.isEmpty())

        r.picks.signIn()
        assertEquals(1, r.account.signInOpened)

        // The sign-in screen covered Home; after a fresh consent Home comes back and the lists load at once, even
        // though the last attempt was less than a minute ago.
        r.visible.value = false
        runCurrent()
        api.scopes = ApiResult.Ok(PicksTestData.ALL_SCOPES)
        now += 5_000
        r.visible.value = true
        runCurrent()
        assertEquals(5, (r.shows(PickTab.RECENT) as PickList.Ready).items.size)
        assertEquals(4, (r.shows(PickTab.PLAYLISTS) as PickList.Ready).items.size)
    }

    @Test
    fun onlyTheMissingScopeBlocksItsList() = runTest {
        val api = FakeLibraryApi(scopes = ApiResult.Ok(PicksTestData.LEGACY + "user-read-recently-played"))
        val r = rig(api = api)
        r.picks.start()
        runCurrent()
        assertTrue(r.shows(PickTab.RECENT) is PickList.Ready)
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.PLAYLISTS))
    }

    @Test
    fun noAccountOrARefusedTokenAsksForSignIn() = runTest {
        val signedOut = rig(api = FakeLibraryApi(scopes = ApiResult.SignedOut), account = FakeAccount(signedIn = false))
        signedOut.picks.start()
        runCurrent()
        assertEquals(PickList.NeedsSignIn, signedOut.shows(PickTab.RECENT))
        assertEquals(PickList.NeedsSignIn, signedOut.shows(PickTab.PLAYLISTS))

        for (code in listOf(401, 403)) {
            val r = rig(api = FakeLibraryApi(recent = listOf(ApiResult.Http(code))))
            r.picks.start()
            runCurrent()
            assertEquals("HTTP $code", PickList.NeedsSignIn, r.shows(PickTab.RECENT))
        }
    }

    @Test
    fun aBuildWithoutAClientIdShowsEmptyLists() = runTest {
        val r = rig(account = FakeAccount(isConfigured = false))
        r.picks.start()
        runCurrent()
        assertEquals(PickList.Empty, r.shows(PickTab.RECENT))
        assertEquals(0, r.api.recentCalls)
    }

    @Test
    fun eachListHitsTheNetworkAtMostOnceAMinute() = runTest {
        val r = rig()
        r.picks.start()
        runCurrent()
        assertEquals(1, r.api.recentCalls)
        repeat(5) {
            now += 10_000
            r.picks.refresh(PickTab.RECENT)
            runCurrent()
        }
        assertEquals("five chip opens within 50 s", 1, r.api.recentCalls)
        now += 10_000 // 60 s after the first fetch
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals(2, r.api.recentCalls)
        assertEquals("the other list wasn't touched", 1, r.api.playlistCalls)
        r.picks.refresh(PickTab.UP_NEXT) // live, never fetched
        runCurrent()
    }

    @Test
    fun a429WaitsForRetryAfter() = runTest {
        val api = FakeLibraryApi(recent = listOf(ApiResult.Ok(PicksTestData.recent()), ApiResult.Http(429, retryAfterSec = 300), ApiResult.Ok(PicksTestData.recent())))
        val r = rig(api = api)
        r.picks.start()
        runCurrent()
        now += 60_000
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals(2, api.recentCalls)
        assertEquals(true, (r.shows(PickTab.RECENT) as PickList.Ready).stale)
        now += 120_000
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals("still inside Retry-After", 2, api.recentCalls)
        now += 180_000
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals(3, api.recentCalls)
        assertEquals(false, (r.shows(PickTab.RECENT) as PickList.Ready).stale)
    }

    @Test
    fun aSpotifyTrackChangeRefreshesRecentWhileHomeIsVisible() = runTest {
        val media = FakeMedia(PicksTestData.media(title = "Ocean Static"))
        val r = rig(media = media)
        r.picks.start()
        runCurrent()
        assertEquals(1, r.api.recentCalls)
        now += 61_000
        media.state.value = PicksTestData.media(title = "Night Drive")
        runCurrent()
        assertEquals(2, r.api.recentCalls)
        assertEquals("playlists follow track changes only every 10 minutes", 1, r.api.playlistCalls)

        now += 61_000
        media.state.value = PicksTestData.media(title = "Coastline", app = Packages.YT_MUSIC)
        runCurrent()
        assertEquals("other apps never reach Spotify's recently played", 2, r.api.recentCalls)

        r.visible.value = false
        runCurrent()
        now += 61_000
        media.state.value = PicksTestData.media(title = "Slow Burn")
        runCurrent()
        assertEquals("nothing is fetched while Home is hidden", 2, r.api.recentCalls)
        now += 600_000
        r.visible.value = true
        runCurrent()
        assertEquals("back in view: both refresh", 3, r.api.recentCalls)
        assertEquals(2, r.api.playlistCalls)
    }

    @Test
    fun signingOutClearsTheListsAndTheCache() = runTest {
        val r = rig()
        r.picks.start()
        runCurrent()
        assertTrue(r.store.lists.isNotEmpty())
        r.account.signedInFlow.value = false
        runCurrent()
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.RECENT))
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.PLAYLISTS))
        assertTrue(r.store.lists.isEmpty())
        assertEquals("the cover cache goes with the account", 1, r.covers.clears)
    }

    @Test
    fun offlineAtStartWithNothingCachedKeepsLoadingAndRetriesOnItsOwn() = runTest {
        // Just after boot: no network for the first seconds, no cache yet (first run). Home stays in front.
        val api = FakeLibraryApi(
            recent = listOf(ApiResult.Network("UnknownHostException"), ApiResult.Network("UnknownHostException"), ApiResult.Ok(PicksTestData.recent())),
        )
        val r = rig(api = api)
        r.picks.start()
        runCurrent()
        assertEquals("never \"Nothing played lately\" for an account that has data", PickList.Loading, r.shows(PickTab.RECENT))
        advanceTimeBy(5_001)
        assertEquals(2, api.recentCalls)
        assertEquals(PickList.Loading, r.shows(PickTab.RECENT))
        advanceTimeBy(15_001)
        assertEquals(3, api.recentCalls)
        assertEquals(PickList.Ready(PicksMapping.recent(PicksTestData.recent())), r.shows(PickTab.RECENT))
        advanceTimeBy(10 * 60_000)
        assertEquals("loaded: the retries stop", 3, api.recentCalls)
    }

    @Test
    fun theNetworkComingBackRefreshesAListThatHasNotLoaded() = runTest {
        val api = FakeLibraryApi(recent = listOf(ApiResult.Network("UnknownHostException"), ApiResult.Ok(PicksTestData.recent())))
        val r = rig(api = api)
        r.online.value = false
        r.picks.start()
        runCurrent()
        assertEquals(PickList.Loading, r.shows(PickTab.RECENT))
        r.online.value = true
        runCurrent()
        assertEquals(2, api.recentCalls)
        assertTrue(r.shows(PickTab.RECENT) is PickList.Ready)
        val playlistCalls = api.playlistCalls
        r.online.value = false
        runCurrent()
        r.online.value = true
        runCurrent()
        assertEquals("fresh lists wait for the minute gate", playlistCalls, api.playlistCalls)
    }

    @Test
    fun a401KeepsTheOfflineCopyOnlyASignOutOrMissingScopeWipesIt() = runTest {
        val api = FakeLibraryApi(recent = listOf(ApiResult.Http(401)))
        val r = rig(api = api, store = MemoryPicksStore(mapOf(PickTab.RECENT to cached)))
        r.picks.start()
        runCurrent()
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.RECENT))
        assertEquals("a single 401 keeps the cached copy", cached, r.store.lists[PickTab.RECENT])
        api.scopes = ApiResult.SignedOut
        now += 60_000
        r.picks.refresh(PickTab.RECENT)
        runCurrent()
        assertEquals(null, r.store.lists[PickTab.RECENT])
    }

    @Test
    fun signingInAgainLoadsTheListsThatAskedForIt() = runTest {
        val api = FakeLibraryApi(scopes = ApiResult.SignedOut)
        val r = rig(api = api, account = FakeAccount(signedIn = false))
        r.picks.start()
        runCurrent()
        assertEquals(PickList.NeedsSignIn, r.shows(PickTab.RECENT))
        api.scopes = ApiResult.Ok(PicksTestData.ALL_SCOPES)
        now += 1_000
        r.account.signedInFlow.value = true
        runCurrent()
        assertTrue(r.shows(PickTab.RECENT) is PickList.Ready)
        assertTrue(r.shows(PickTab.PLAYLISTS) is PickList.Ready)
    }

    @Test
    fun upNextCdnArtLoadsThroughTheCoverCacheWithoutASpotifySignIn() = runTest {
        val queue = listOf(QueueItem("Night Drive", "Tidewater", id = 21, artUrl = "https://i.scdn.co/image/ab12cd34"))
        val r = rig(media = FakeMedia(PicksTestData.media(queue = queue)), api = FakeLibraryApi(scopes = ApiResult.SignedOut), account = FakeAccount(signedIn = false))
        r.picks.start()
        runCurrent()
        val pick = (r.shows(PickTab.UP_NEXT) as PickList.Ready).items.single()
        r.picks.cover(pick.artUrl!!, 116)
        assertEquals(listOf("https://i.scdn.co/image/ab12cd34"), r.covers.requested)
    }

    @Test
    fun upNextFollowsTheSessionQueueAndATapSkipsToTheItem() = runTest {
        val queue = listOf(QueueItem("Night Drive", "Tidewater", id = 11), QueueItem("Coastline", null, id = 12))
        val media = FakeMedia(PicksTestData.media(queue = queue))
        val r = rig(media = media)
        r.picks.start()
        runCurrent()
        val upNext = r.shows(PickTab.UP_NEXT) as PickList.Ready
        assertEquals(listOf(11L, 12L), upNext.items.map { it.queueId })
        assertEquals(false, upNext.stale)

        r.picks.play(upNext.items[1])
        assertEquals("the repository's own item, so its re-check by title works", listOf(queue[1]), media.skipped)
        assertTrue(r.api.plays.isEmpty())

        media.state.value = PicksTestData.media(queue = emptyList())
        runCurrent()
        assertEquals(PickList.Empty, r.shows(PickTab.UP_NEXT))
        media.state.value = null
        runCurrent()
        assertEquals(PickList.Empty, r.shows(PickTab.UP_NEXT))
    }

    @Test
    fun aTapOnAQueueItemThatLeftTheQueueStillGoesToTheRepository() = runTest {
        val r = rig()
        r.picks.start()
        runCurrent()
        r.picks.play(Pick("queue:5", "Paper Moons", "Tidewater", null, Pick.Kind.QUEUE_ITEM, queueId = 5))
        assertEquals(listOf(QueueItem("Paper Moons", "Tidewater", id = 5)), r.media.skipped)
    }

    @Test
    fun coverTapsPlayOnTheCarAndOnlyTheLatestOfQuickTapsRuns() = runTest {
        val r = rig()
        r.picks.start()
        runCurrent()
        val recent = (r.shows(PickTab.RECENT) as PickList.Ready).items
        val drive = (r.shows(PickTab.PLAYLISTS) as PickList.Ready).items.first()
        r.picks.play(recent[0])
        r.picks.play(drive)
        runCurrent()
        assertEquals(listOf("unit" to PlayRequest(contextUri = "spotify:playlist:p1")), r.api.plays)
        r.picks.play(recent[1])
        runCurrent()
        assertEquals("unit" to PlayRequest(uris = listOf("spotify:track:t2")), r.api.plays.last())
    }

    // ---- The Media page's playlists ----

    @Test
    fun aPlaylistLoadsPageByPageAndIsKeptInMemory() = runTest {
        val api = FakeLibraryApi(
            playlistResult = ApiResult.Ok(PicksTestData.detail(PicksTestData.playlistDetail(total = 250, first = 100))),
            pages = mutableMapOf(
                100 to ApiResult.Ok(PicksTestData.trackPage(PicksTestData.page(100, 200, 250, next = true))),
                200 to ApiResult.Ok(PicksTestData.trackPage(PicksTestData.page(200, 250, 250, next = false))),
            ),
        )
        val r = rig(api = api)
        val flow = r.picks.collection("spotify:playlist:p1")
        assertEquals(CollectionState.Loading, flow.value)
        runCurrent()
        val c = (flow.value as CollectionState.Ready).collection
        assertEquals(250, c.songs.size)
        assertEquals("spotify:track:s249", c.songs.last().uri)
        assertTrue(c.complete)
        assertEquals(listOf(100, 200), api.pageOffsets)
        assertEquals(listOf("p1"), api.playlistCallsById)
        r.picks.collection("spotify:playlist:p1")
        runCurrent()
        assertEquals("kept in memory: no second request", listOf("p1"), api.playlistCallsById)
    }

    @Test
    fun aFailedLaterPageKeepsWhatLoaded() = runTest {
        val api = FakeLibraryApi(playlistResult = ApiResult.Ok(PicksTestData.detail(PicksTestData.playlistDetail(total = 150, first = 100))))
        val r = rig(api = api)
        val flow = r.picks.collection("spotify:playlist:p1")
        runCurrent()
        val c = (flow.value as CollectionState.Ready).collection
        assertEquals(100, c.songs.size)
        assertEquals(150, c.total)
    }

    @Test
    fun signedOutOrNoPlaylistScopeAsksForSignIn() = runTest {
        val signedOut = rig(api = FakeLibraryApi(scopes = ApiResult.SignedOut))
        val a = signedOut.picks.collection("spotify:playlist:p1")
        runCurrent()
        assertEquals(CollectionState.NeedsSignIn, a.value)
        assertEquals(0, signedOut.api.playlistCallsById.size)

        val legacy = rig(api = FakeLibraryApi(scopes = ApiResult.Ok(PicksTestData.LEGACY)))
        val b = legacy.picks.collection("spotify:playlist:p1")
        runCurrent()
        assertEquals(CollectionState.NeedsSignIn, b.value)
        // An album needs no scope beyond a token.
        val album = legacy.picks.collection("spotify:album:a1")
        runCurrent()
        assertEquals("Low Tide Radio", (album.value as CollectionState.Ready).collection.title)
    }

    @Test
    fun offlineSaysSoAndTriesAgainWhenTheConnectionIsBack() = runTest {
        val api = FakeLibraryApi(playlistResult = ApiResult.Network("UnknownHostException"))
        val r = rig(api = api)
        r.picks.start()
        runCurrent()
        val flow = r.picks.collection("spotify:playlist:p1")
        runCurrent()
        assertEquals(CollectionState.Unavailable(CollectionState.Reason.OFFLINE), flow.value)
        r.picks.collection("spotify:playlist:p1")
        runCurrent()
        assertEquals("not again within 10 s", 1, api.playlistCallsById.size)
        api.playlistResult = ApiResult.Ok(PicksTestData.detail(PicksTestData.playlistDetail(total = 3)))
        r.online.value = false
        runCurrent()
        r.online.value = true
        runCurrent()
        assertEquals(3, (flow.value as CollectionState.Ready).collection.songs.size)
    }

    @Test
    fun aNotFoundPlaylistSaysSo() = runTest {
        val r = rig(api = FakeLibraryApi(playlistResult = ApiResult.Http(404)))
        val flow = r.picks.collection("spotify:playlist:p1")
        runCurrent()
        assertEquals(CollectionState.Unavailable(CollectionState.Reason.NOT_FOUND), flow.value)
        val odd = r.picks.collection("spotify:artist:r1")
        runCurrent()
        assertEquals(CollectionState.Unavailable(CollectionState.Reason.NOT_FOUND), odd.value)
    }

    @Test
    fun aSongRowPlaysInItsContextOnTheCar() = runTest {
        val r = rig()
        r.picks.playInContext("spotify:playlist:p1", "spotify:track:s2")
        runCurrent()
        assertEquals(PlayRequest(contextUri = "spotify:playlist:p1", offset = app.clahome.media.spotify.PlayOffset(uri = "spotify:track:s2")), r.api.plays.single().second)
    }

    @Test
    fun eachSpotifySongChangeAsksWhatItPlaysFrom() = runTest {
        val media = FakeMedia(PicksTestData.media(title = "Ocean Static"))
        val api = FakeLibraryApi(playback = ApiResult.Ok(PicksTestData.player()))
        val r = rig(api = api, media = media)
        r.picks.start()
        runCurrent()
        assertEquals(PlayingContext("spotify:playlist:p1", "spotify:track:s2", "Ocean Static"), r.picks.playing.value)
        assertEquals(1, api.playbackCalls)
        // The Media page asking again within 5 s costs nothing.
        r.picks.refreshPlaying()
        runCurrent()
        assertEquals(1, api.playbackCalls)
        // A YT Music song: no Spotify context.
        media.state.value = PicksTestData.media(title = "Coastline", app = Packages.YT_MUSIC)
        runCurrent()
        assertEquals(null, r.picks.playing.value)
    }

    @Test
    fun theWebApiLaggingBehindASongChangeIsAskedOnceMore() = runTest {
        val media = FakeMedia(PicksTestData.media(title = "Night Drive"))
        val api = FakeLibraryApi(playback = ApiResult.Ok(PicksTestData.player())) // still says Ocean Static
        val r = rig(api = api, media = media)
        r.picks.start()
        runCurrent()
        assertEquals(1, api.playbackCalls)
        assertEquals(null, r.picks.playing.value)
        advanceTimeBy(MusicPicksImpl.PLAYING_SETTLE_MS + 1)
        runCurrent()
        assertEquals(2, api.playbackCalls)
        assertEquals("still another song: nothing shown rather than the wrong playlist", null, r.picks.playing.value)
    }

    @Test
    fun signingOutForgetsThePlaylists() = runTest {
        val r = rig()
        r.picks.start()
        runCurrent()
        r.picks.collection("spotify:playlist:p1")
        runCurrent()
        r.account.signedInFlow.value = false
        runCurrent()
        r.api.scopes = ApiResult.SignedOut
        assertEquals(CollectionState.Loading, r.picks.collection("spotify:playlist:p1").value)
        runCurrent()
        assertEquals(CollectionState.NeedsSignIn, r.picks.collection("spotify:playlist:p1").value)
    }
}
