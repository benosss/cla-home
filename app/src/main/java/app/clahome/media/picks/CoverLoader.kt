package app.clahome.media.picks

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.media.scaledToFit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Where covers come from (the [CoverLoader] in production, a fake in tests). */
internal fun interface CoverSource {
    suspend fun cover(url: String, sizePx: Int): ImageBitmap?

    /** Forgets every cover, decoded and on disk (signed out). Blocking file work: call off the main thread. */
    fun clear() = Unit
}

/**
 * Cover images for the music card (spec round 3, section 5): downloaded with the app's OkHttp client, kept as the
 * encoded file in a small disk cache under cacheDir (at most [diskBytes], least recently used files go first), decoded
 * with `inSampleSize` to about the drawn size and kept decoded in an [LruCache] of about [memoryBytes]. Everything
 * runs on [io]; at most [PARALLEL] downloads or decodes at once (the MT6771 is slow), and concurrent requests for the
 * same cover share one load. HTTPS only, bodies over [MAX_BODY_BYTES] are refused. Never logs URLs.
 */
internal class CoverLoader(
    /** Built on first download (on [io]), so constructing the loader never builds an OkHttp client on the main thread. */
    httpClient: () -> OkHttpClient,
    private val dir: () -> File,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    memoryBytes: Int = MEMORY_BYTES,
    private val diskBytes: Long = DISK_BYTES,
    private val requireHttps: Boolean = true,
) : CoverSource {

    private val http: OkHttpClient by lazy(httpClient)

    private val memory = object : LruCache<String, ImageBitmap>(memoryBytes) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.asAndroidBitmap().allocationByteCount
    }
    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    private val permits = Semaphore(PARALLEL)

    /** Bumped by [clear]: a load that started before it keeps nothing (no memory entry, no file). */
    private val epoch = AtomicInteger(0)

    override suspend fun cover(url: String, sizePx: Int): ImageBitmap? {
        if (sizePx <= 0 || !allowed(url)) return null
        val key = "$sizePx|$url"
        memory.get(key)?.let { return it }
        // The load runs in [scope], not the caller's: a cover scrolled away mid-download still lands in the caches.
        val started = epoch.get()
        val load = scope.async(io, start = CoroutineStart.LAZY) {
            permits.withPermit {
                memory.get(key) ?: load(url, sizePx, started)?.also { if (epoch.get() == started) memory.put(key, it) }
            }
        }
        val shared = inFlight.putIfAbsent(key, load) ?: load.also {
            it.invokeOnCompletion { inFlight.remove(key, load) }
            it.start()
        }
        if (shared !== load) load.cancel()
        return shared.await()
    }

    private fun allowed(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps || !requireHttps
    }

    /**
     * Signed out: the decoded covers and the cache directory go (the owner's playlist and album art, custom playlist
     * images included, are the last trace of the account on the unit). Loads still running keep nothing.
     */
    override fun clear() {
        epoch.incrementAndGet()
        memory.evictAll()
        try {
            dir().deleteRecursively()
        } catch (e: SecurityException) {
            Log.w(TAG, "Cover cache not cleared: ${e.javaClass.simpleName}")
        }
    }

    private fun load(url: String, sizePx: Int, started: Int): ImageBitmap? = try {
        val file = File(dir(), fileName(url))
        val bytes = readCached(file) ?: download(url)?.also { if (epoch.get() == started) write(file, it) } ?: return null
        val bitmap = decode(bytes, sizePx)
        if (bitmap == null) file.delete() // A corrupt download must not stick.
        bitmap?.asImageBitmap()?.also { it.prepareToDraw() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        null // Offline or a broken cover: the card shows its placeholder.
    } catch (e: RuntimeException) {
        Log.w(TAG, "Cover unusable: ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        memory.evictAll()
        null
    }

    private fun readCached(file: File): ByteArray? {
        if (!file.isFile) return null
        val bytes = file.readBytes()
        file.setLastModified(System.currentTimeMillis()) // least recently USED goes first when trimming
        return bytes
    }

    private fun download(url: String): ByteArray? {
        http.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
            if (!r.isSuccessful) return null
            val body = r.body ?: return null
            if (body.contentLength() > MAX_BODY_BYTES) return null
            return body.byteStream().use { it.readAtMost(MAX_BODY_BYTES) }
        }
    }

    private fun write(file: File, bytes: ByteArray) {
        val parent = file.parentFile ?: return
        try {
            parent.mkdirs()
            val tmp = File(parent, file.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) tmp.delete()
            trim(parent)
        } catch (e: IOException) {
            // Disk full: the cover still shows from memory.
        }
    }

    private fun trim(parent: File) {
        val files = parent.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        val entries = files.map { CoverDisk.Entry(it.name, it.length(), it.lastModified()) }
        for (name in CoverDisk.toDelete(entries, diskBytes)) File(parent, name).delete()
    }

    companion object {
        private const val TAG = "MusicPicks"
        const val MEMORY_BYTES = 8 * 1024 * 1024
        const val DISK_BYTES = 16L * 1024 * 1024
        const val MAX_BODY_BYTES = 2L * 1024 * 1024
        const val DIR_NAME = "picks-covers"
        private const val PARALLEL = 3

        /** A stable file name for [url] that reveals nothing about it. */
        fun fileName(url: String): String =
            MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** Decodes [bytes] to about [sizePx] on its longest side: `inSampleSize` first, then an exact scale down. */
        fun decode(bytes: ByteArray, sizePx: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = CoverDisk.sampleSize(bounds.outWidth, bounds.outHeight, sizePx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.scaledToFit(sizePx)
        }

        private fun InputStream.readAtMost(limit: Long): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) return null
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }
}

/** The pure parts of the cover cache, unit-tested. */
internal object CoverDisk {
    data class Entry(val name: String, val bytes: Long, val lastUsedMs: Long)

    /** Files to delete so the rest fits in [capBytes]: least recently used first. */
    fun toDelete(entries: List<Entry>, capBytes: Long): List<String> {
        var total = entries.sumOf { it.bytes }
        if (total <= capBytes) return emptyList()
        val out = ArrayList<String>()
        for (e in entries.sortedWith(compareBy<Entry> { it.lastUsedMs }.thenBy { it.name })) {
            if (total <= capBytes) break
            out += e.name
            total -= e.bytes
        }
        return out
    }

    /** The largest power-of-two `inSampleSize` that keeps the longest side at or above [targetPx]. */
    fun sampleSize(width: Int, height: Int, targetPx: Int): Int {
        val longest = maxOf(width, height)
        if (targetPx <= 0 || longest <= targetPx) return 1
        var sample = 1
        while (longest / (sample * 2) >= targetPx) sample *= 2
        return sample
    }
}
