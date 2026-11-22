package app.clahome.media.picks

import android.graphics.Bitmap
import android.graphics.Color
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.PlayRequest
import app.clahome.media.spotify.SpotifyDevice
import app.clahome.media.spotify.SpotifyLibraryApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.Executors

/**
 * StrictMode-style check for the music card's data side (REQUIREMENTS J1, "never block the main thread"): every call
 * the UI makes ([MusicPicks.list], [MusicPicks.refresh], [MusicPicks.play], building the loader) returns on the
 * caller's thread without touching the network or the disk, and every Web API call, cache read or write, cover download
 * and cover-cache file access runs on the picks' IO dispatcher instead. The UI thread here is the test thread.
 */
@RunWith(RobolectricTestRunner::class)
class PicksOffMainThreadTest {

    @get:Rule val tmp = TemporaryFolder()

    private val ioPool = Executors.newFixedThreadPool(2) { r -> Thread(r, IO_THREAD) }
    private val io: ExecutorCoroutineDispatcher = ioPool.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val server = MockWebServer()

    /** Where each network or disk touch ran: "<what>@<thread name>". */
    private val touches: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val uiThread = threadName()

    /** The thread's own name, without the " @coroutine#n" suffix kotlinx debug mode adds. */
    private fun threadName(): String = Thread.currentThread().name.substringBefore(" @coroutine")

    private fun touch(what: String) {
        touches += "$what@${threadName()}"
    }

    @After
    fun tearDown() {
        scope.cancel()
        io.close()
        server.shutdown()
    }

    @Test
    fun listsCacheAndPlayTouchTheNetworkAndDiskOnlyOffTheUiThread() = runBlocking {
        val api = RecordingApi(FakeLibraryApi())
        val store = RecordingStore(MemoryPicksStore())
        val picks = MusicPicksImpl(
            scope = scope,
            io = io,
            clock = { 1_000_000L },
            media = FakeMedia(),
            account = FakeAccount(),
            api = api,
            store = store,
            covers = CoverSource { _, _ -> null },
            player = PlayOnCar(api, FakeAccount(), scope, deepLink = { true }, parked = { true }, sleep = {}),
            homeVisible = MutableStateFlow(true),
            log = {},
        )
        assertTrue("constructing touches nothing: $touches", touches.isEmpty())

        picks.start()
        picks.refresh(PickTab.RECENT)
        picks.refresh(PickTab.PLAYLISTS)
        assertTrue("start and refresh return before any network or disk: $touches", touches.none { it.endsWith("@$uiThread") })
        awaitTrue { picks.list(PickTab.RECENT).value is PickList.Ready && picks.list(PickTab.PLAYLISTS).value is PickList.Ready }

        picks.play(Pick("spotify:playlist:drivehome", "Drive Home", "38 songs", null, Pick.Kind.PLAYLIST))
        awaitTrue { touches.any { it.startsWith("play@") } }

        assertTrue("the lists, the cache and play all ran: $touches", listOf("load@", "recent@", "playlists@", "save@", "devices@", "play@").all { p -> touches.any { it.startsWith(p) } })
        val offIo = touches.filterNot { it.endsWith("@$IO_THREAD") }
        assertEquals("every network and disk touch runs on the picks' IO dispatcher", emptyList<String>(), offIo)
    }

    @Test
    fun coversDownloadDecodeAndCacheOffTheUiThread() = runBlocking {
        val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 80, 150)) }
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        server.enqueue(MockResponse().setBody(Buffer().write(png)))
        server.start()
        val loader = CoverLoader(
            httpClient = { touch("client"); OkHttpClient() },
            dir = { touch("dir"); tmp.root.resolve("covers") },
            io = io,
            scope = scope,
            requireHttps = false,
        )
        assertTrue("building the loader builds no OkHttp client and opens no folder: $touches", touches.isEmpty())

        assertNotNull(loader.cover(server.url("/cover").toString(), 116))

        assertTrue("the client and the cache folder were used: $touches", touches.any { it.startsWith("client@") } && touches.any { it.startsWith("dir@") })
        val offIo = touches.filterNot { it.endsWith("@$IO_THREAD") }
        assertEquals("the download and the disk cache run on the picks' IO dispatcher", emptyList<String>(), offIo)
    }

    private suspend fun awaitTrue(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) {
            yield()
            Thread.sleep(5)
        }
    }

    private inner class RecordingApi(private val inner: SpotifyLibraryApi) : SpotifyLibraryApi {
        override suspend fun grantedScopes(): ApiResult<Set<String>> = inner.grantedScopes().also { touch("scopes") }
        override suspend fun recentlyPlayed(limit: Int) = inner.recentlyPlayed(limit).also { touch("recent") }
        override suspend fun playlists(limit: Int) = inner.playlists(limit).also { touch("playlists") }
        override suspend fun devices(): ApiResult<List<SpotifyDevice>> = inner.devices().also { touch("devices") }
        override suspend fun play(deviceId: String, request: PlayRequest) = inner.play(deviceId, request).also { touch("play") }
    }

    private inner class RecordingStore(private val inner: PicksStore) : PicksStore {
        override fun load() = inner.load().also { touch("load") }
        override fun save(lists: Map<PickTab, List<Pick>>) = inner.save(lists).also { touch("save") }
        override fun clear() = inner.clear().also { touch("clear") }
    }

    private companion object {
        const val IO_THREAD = "picks-io-test"
    }
}
