package app.clahome.media.picks

import androidx.core.util.AtomicFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/**
 * The last good Recent and Playlists lists, kept across restarts so the card shows covers at once (as stale) while
 * the fresh copy loads. Only what the card draws: keys (spotify: uris), titles, subtitles and image URLs. Never
 * tokens, never the Up next queue (it belongs to the playing app and is live anyway). Called off the main thread.
 */
internal interface PicksStore {
    fun load(): Map<PickTab, List<Pick>>

    fun save(lists: Map<PickTab, List<Pick>>)

    fun clear()
}

/**
 * [PicksStore] as one small JSON file (in no-backup storage on the device: it is a cache of the owner's account and
 * must not leave the unit in a backup). Written atomically; an unreadable or foreign file reads as empty.
 */
internal class FilePicksStore(private val file: () -> File) : PicksStore {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Serializable
    private data class Stored(val version: Int = VERSION, val lists: Map<String, List<StoredPick>> = emptyMap())

    @Serializable
    private data class StoredPick(val key: String, val title: String, val subtitle: String = "", val art: String? = null, val kind: String)

    @Synchronized
    override fun load(): Map<PickTab, List<Pick>> {
        val f = file()
        if (!f.exists()) return emptyMap()
        val stored = try {
            json.decodeFromString(Stored.serializer(), String(AtomicFile(f).readFully(), Charsets.UTF_8))
        } catch (e: IOException) {
            return emptyMap()
        } catch (e: SerializationException) {
            return emptyMap()
        } catch (e: IllegalArgumentException) {
            return emptyMap()
        }
        if (stored.version != VERSION) return emptyMap()
        val out = HashMap<PickTab, List<Pick>>()
        for ((name, items) in stored.lists) {
            val tab = PERSISTED.firstOrNull { it.name == name } ?: continue
            val picks = items.mapNotNull { it.toPick(tab) }.take(PicksMapping.KEEP)
            if (picks.isNotEmpty()) out[tab] = picks
        }
        return out
    }

    @Synchronized
    override fun save(lists: Map<PickTab, List<Pick>>) {
        val stored = Stored(
            lists = lists.filterKeys { it in PERSISTED }
                .filterValues { it.isNotEmpty() }
                .map { (tab, picks) -> tab.name to picks.take(PicksMapping.KEEP).map { StoredPick(it.key, it.title, it.subtitle, it.artUrl, it.kind.name) } }
                .toMap(),
        )
        val f = file()
        if (stored.lists.isEmpty()) {
            clearLocked(f)
            return
        }
        val atomic = AtomicFile(f)
        val out = try {
            f.parentFile?.mkdirs()
            atomic.startWrite()
        } catch (e: IOException) {
            return // A full or read-only disk only costs the cached copy.
        }
        try {
            out.write(json.encodeToString(Stored.serializer(), stored).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(out)
        } catch (e: IOException) {
            atomic.failWrite(out)
        }
    }

    @Synchronized
    override fun clear() = clearLocked(file())

    private fun clearLocked(f: File) {
        AtomicFile(f).delete()
    }

    private fun StoredPick.toPick(tab: PickTab): Pick? {
        val kind = Pick.Kind.entries.firstOrNull { it.name == kind } ?: return null
        val expected = if (tab == PickTab.RECENT) Pick.Kind.TRACK else Pick.Kind.PLAYLIST
        if (kind != expected || !key.startsWith("spotify:") || title.isBlank()) return null
        return Pick(key = key, title = title, subtitle = subtitle, artUrl = art?.takeIf { it.startsWith("https://") }, kind = kind)
    }

    companion object {
        const val FILE_NAME = "music_picks.json"
        private const val VERSION = 1

        /** The lists worth keeping: the Web API ones. */
        val PERSISTED = setOf(PickTab.RECENT, PickTab.PLAYLISTS)
    }
}

/**
 * When a list may hit the network: at most once per [minIntervalMs] per list (spec: "at most once a minute"), and
 * never before a 429's Retry-After has passed. [admit] records the attempt. Thread-safe.
 */
internal class RefreshGate(private val minIntervalMs: Long = MIN_INTERVAL_MS) {
    private val lastAttempt = HashMap<PickTab, Long>()
    private val backoffUntil = HashMap<PickTab, Long>()

    /**
     * True (and the attempt recorded) when [tab] may fetch at [nowMs]. [force] skips the minimum interval (a list that
     * just became loadable after a sign-in) but never a back-off. [intervalMs] lets background triggers ask for less.
     */
    @Synchronized
    fun admit(tab: PickTab, nowMs: Long, force: Boolean = false, intervalMs: Long = minIntervalMs): Boolean {
        backoffUntil[tab]?.let { if (nowMs < it) return false }
        if (!force) lastAttempt[tab]?.let { if (nowMs - it < intervalMs) return false }
        lastAttempt[tab] = nowMs
        return true
    }

    /** Spotify said 429: wait Retry-After (default 30 s, at most an hour) before [tab] fetches again. */
    @Synchronized
    fun backOff(tab: PickTab, nowMs: Long, retryAfterSec: Long?) {
        backoffUntil[tab] = nowMs + (retryAfterSec ?: DEFAULT_RETRY_AFTER_SEC).coerceIn(1, MAX_RETRY_AFTER_SEC) * 1000
    }

    companion object {
        const val MIN_INTERVAL_MS = 60_000L
        private const val DEFAULT_RETRY_AFTER_SEC = 30L
        private const val MAX_RETRY_AFTER_SEC = 3_600L
    }
}
