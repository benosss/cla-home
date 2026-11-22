package app.clahome.media.picks

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

/** Covers: downloaded once, decoded to the drawn size, then served from memory and from the disk cache. */
@RunWith(RobolectricTestRunner::class)
class CoverLoaderTest {

    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before fun setUp() = server.start()

    @After fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun png(size: Int): Buffer {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 90, 160)) }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Buffer().write(out.toByteArray())
    }

    private fun loader(requireHttps: Boolean = false) = CoverLoader(
        httpClient = { OkHttpClient() },
        dir = { tmp.root.resolve("covers") },
        io = Dispatchers.IO,
        scope = scope,
        requireHttps = requireHttps,
    )

    @Test
    fun aCoverIsDownloadedOnceAndDecodedToTheDrawnSize() = runBlocking {
        server.enqueue(MockResponse().setBody(png(640)))
        val url = server.url("/image/cover-a").toString()
        val l = loader()
        val bitmap = l.cover(url, 136)
        assertNotNull(bitmap)
        assertEquals(136, bitmap!!.asAndroidBitmap().width)
        assertSame("memory hit", bitmap, l.cover(url, 136))
        assertEquals(1, server.requestCount)
        // A new process (empty memory) reads the disk cache.
        assertNotNull(loader().cover(url, 116))
        assertEquals(1, server.requestCount)
        assertEquals(1, tmp.root.resolve("covers").listFiles()!!.size)
    }

    @Test
    fun failuresAndRefusedUrlsGiveNull() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(loader().cover(server.url("/missing").toString(), 136))
        server.enqueue(MockResponse().setBody("not an image"))
        assertNull(loader().cover(server.url("/garbage").toString(), 136))
        assertEquals("a corrupt download isn't kept", 0, tmp.root.resolve("covers").listFiles()?.size ?: 0)
        assertNull("plain HTTP is refused in production", loader(requireHttps = true).cover(server.url("/x").toString(), 136))
        assertNull(loader().cover("spotify:track:t1", 136))
        assertNull(loader().cover(server.url("/x").toString(), 0))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun signingOutForgetsEveryCoverInMemoryAndOnDisk() = runBlocking {
        server.enqueue(MockResponse().setBody(png(640)))
        server.enqueue(MockResponse().setBody(png(640)))
        val url = server.url("/image/cover-b").toString()
        val l = loader()
        val first = l.cover(url, 136)
        assertNotNull(first)
        assertEquals(1, tmp.root.resolve("covers").listFiles()!!.size)
        l.clear()
        assertEquals("the cache directory is gone", false, tmp.root.resolve("covers").exists())
        val again = l.cover(url, 136)
        assertNotNull(again)
        assertTrue("not served from memory", again !== first)
        assertEquals("downloaded again, not read from disk", 2, server.requestCount)
    }
}
