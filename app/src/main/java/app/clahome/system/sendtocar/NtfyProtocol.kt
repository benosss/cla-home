package app.clahome.system.sendtocar

import app.clahome.core.Clock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.min
import kotlin.random.Random

/** One line of ntfy's `/json` subscription stream (https://docs.ntfy.sh/subscribe/api/). Untrusted input. */
@Serializable
internal data class NtfyEvent(
    val id: String? = null,
    /** Unix seconds (server clock). For `open` and `keepalive` this is the server's current time. */
    val time: Long? = null,
    val event: String? = null,
    val topic: String? = null,
    val message: String? = null,
)

internal object NtfyProtocol {
    const val EVENT_OPEN = "open"
    const val EVENT_KEEPALIVE = "keepalive"
    const val EVENT_MESSAGE = "message"

    /** Longest stream line we read. ntfy messages are at most 4 KB; anything longer is a protocol error. */
    const val MAX_LINE_BYTES = 16L * 1024

    /** On every (re)connect, fetch what was sent while we were away (docs/REQUIREMENTS.md C6). */
    const val SINCE = "30m"

    val DEFAULT_BASE: HttpUrl = "https://ntfy.sh/".toHttpUrl()

    /**
     * A topic is [MIN_TOPIC_CHARS]..[MAX_TOPIC_CHARS] characters of [A-Za-z0-9_-] (REQUIREMENTS C6; the owner's is 32).
     * deploy/common.sh (`ntfy_topic_check`) applies the same rule on the Mac before provisioning.
     */
    const val MIN_TOPIC_CHARS = 24
    const val MAX_TOPIC_CHARS = 64
    private val TOPIC = Regex("[A-Za-z0-9_-]{$MIN_TOPIC_CHARS,$MAX_TOPIC_CHARS}")
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun isValidTopic(topic: String): Boolean = TOPIC.matches(topic)

    /** The topic in [raw] (a provisioned file's text) with surrounding whitespace trimmed, or null if it isn't one. */
    fun parseTopic(raw: String): String? = raw.trim().takeIf(::isValidTopic)

    fun parse(line: String): NtfyEvent? = try {
        json.decodeFromString(NtfyEvent.serializer(), line)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** `<base>/<topic>/json?since=30m`. SECRET: contains the topic; never log it. */
    fun subscribeUrl(base: HttpUrl, topic: String): HttpUrl =
        base.newBuilder().addPathSegment(topic).addPathSegment("json").addQueryParameter("since", SINCE).build()

    /** The URL the iPhone Shortcut POSTs to. SECRET: contains the topic. */
    fun publishUrl(base: HttpUrl, topic: String): String = base.newBuilder().addPathSegment(topic).build().toString()
}

/**
 * The ntfy server's clock, from the `time` of `open` / `keepalive` events, advanced with our monotonic clock.
 * Message ages are measured against it, so a wrong head-unit wall clock right after a cold boot (before network
 * time) cannot make old messages look fresh or fresh ones look old.
 */
internal class ServerClock(private val clock: Clock, private val wallSeconds: () -> Long) {
    private var refSec: Long? = null
    private var refAtMs = 0L

    fun update(serverSec: Long?) {
        if (serverSec == null || serverSec <= 0) return
        refSec = serverSec
        refAtMs = clock.nowMs()
    }

    /** Server "now" in unix seconds; falls back to our wall clock before the first `open`. */
    fun nowSec(): Long = refSec?.let { it + (clock.nowMs() - refAtMs) / 1000 } ?: wallSeconds()
}

/** Why a message was not acted on. Logged by name only (never the content). */
internal enum class Rejection { BAD_ID, WRONG_TOPIC, DUPLICATE, NO_TIME, TOO_OLD, FROM_FUTURE, EMPTY, TOO_LARGE, NOT_A_ROUTE, RATE_LIMITED }

internal sealed interface Verdict {
    data class Accept(val id: String, val timeSec: Long, val route: RouteRequest) : Verdict

    data class Reject(val id: String?, val timeSec: Long?, val why: Rejection) : Verdict
}

/** Strict validation of a `message` event (docs/REQUIREMENTS.md C6). Pure. */
internal object MessagePolicy {
    const val MAX_MESSAGE_BYTES = 2048
    const val MAX_AGE_SEC = 30 * 60L

    /** Tolerated clock skew for messages stamped slightly ahead of the reference. */
    const val MAX_FUTURE_SEC = 5 * 60L

    private val ID = Regex("[A-Za-z0-9]{1,64}")

    /**
     * [watermarkSec]: server time of the newest route ever accepted. Anything older is a replay, whatever its id (the
     * id set is bounded, so a flood could push an old id out of it).
     */
    fun evaluate(
        event: NtfyEvent,
        expectedTopic: String,
        nowSec: Long,
        watermarkSec: Long? = null,
        isSeen: (String) -> Boolean,
    ): Verdict {
        val id = event.id?.takeIf { ID.matches(it) } ?: return Verdict.Reject(null, event.time, Rejection.BAD_ID)
        val time = event.time
        if (event.topic != null && event.topic != expectedTopic) return Verdict.Reject(id, time, Rejection.WRONG_TOPIC)
        if (isSeen(id)) return Verdict.Reject(id, time, Rejection.DUPLICATE)
        if (time == null) return Verdict.Reject(id, null, Rejection.NO_TIME)
        val age = nowSec - time
        if (age > MAX_AGE_SEC) return Verdict.Reject(id, time, Rejection.TOO_OLD)
        if (age < -MAX_FUTURE_SEC) return Verdict.Reject(id, time, Rejection.FROM_FUTURE)
        if (watermarkSec != null && time < watermarkSec) return Verdict.Reject(id, time, Rejection.DUPLICATE)
        val message = event.message
        if (message.isNullOrBlank()) return Verdict.Reject(id, time, Rejection.EMPTY)
        if (message.toByteArray(Charsets.UTF_8).size > MAX_MESSAGE_BYTES) return Verdict.Reject(id, time, Rejection.TOO_LARGE)
        val route = RouteParser.parse(message) ?: return Verdict.Reject(id, time, Rejection.NOT_A_ROUTE)
        return Verdict.Accept(id, time, route)
    }
}

/**
 * Message ids already handled, with their server time, so the 30-minute replay on every reconnect (and after a
 * process restart) never re-triggers a route. Bounded; entries older than [RETAIN_SEC] are dropped. Only accepted
 * routes are added (junk can't evict them), and [watermarkSec], the newest accepted route's time, rejects any older
 * replay even if its id fell out. Stores ids and times only, never content.
 */
internal class SeenIds(private val persisted: Persistence = Persistence.None) {
    interface Persistence {
        fun load(): String?

        fun save(value: String)

        object None : Persistence {
            override fun load(): String? = null
            override fun save(value: String) = Unit
        }
    }

    private val entries = LinkedHashMap<String, Long>()
    private var loaded = false
    private var watermark: Long? = null

    @Synchronized
    fun contains(id: String): Boolean {
        load()
        return id in entries
    }

    /** Server time of the newest accepted route, or null before the first. */
    val watermarkSec: Long?
        @Synchronized get() {
            load()
            return watermark
        }

    @Synchronized
    fun add(id: String, timeSec: Long, nowSec: Long) {
        load()
        entries.remove(id)
        entries[id] = timeSec
        watermark = maxOf(watermark ?: timeSec, timeSec)
        entries.entries.removeAll { nowSec - it.value > RETAIN_SEC }
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        persisted.save("w=${watermark};" + entries.entries.joinToString(",") { "${it.key}:${it.value}" })
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val raw = persisted.load() ?: return
        val list = if (raw.startsWith("w=")) {
            watermark = raw.substringAfter("w=").substringBefore(';').toLongOrNull()
            raw.substringAfter(';', "")
        } else {
            raw
        }
        list.split(',').forEach { e ->
            val parts = e.split(':')
            val id = parts.getOrNull(0)?.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) } ?: return@forEach
            val time = parts.getOrNull(1)?.toLongOrNull() ?: return@forEach
            entries[id] = time
        }
    }

    companion object {
        const val MAX_ENTRIES = 64
        const val RETAIN_SEC = 2 * 60 * 60L
    }
}

/** Exponential backoff with jitter: base, 2×, 4×, … capped at [maxMs]. */
internal class Backoff(
    private val baseMs: Long = 2_000L,
    private val maxMs: Long = 5 * 60_000L,
    private val random: Random = Random.Default,
) {
    private var attempt = 0

    fun nextDelayMs(): Long {
        val exp = baseMs shl min(attempt, 20)
        attempt++
        val capped = min(exp.coerceAtLeast(baseMs), maxMs)
        // ±20 % jitter so a fleet of reconnects (or a flapping network) doesn't synchronise.
        val jitter = (capped * 0.2 * (random.nextDouble() * 2 - 1)).toLong()
        return (capped + jitter).coerceIn(baseMs / 2, maxMs)
    }

    fun reset() {
        attempt = 0
    }

    val attempts: Int get() = attempt
}
