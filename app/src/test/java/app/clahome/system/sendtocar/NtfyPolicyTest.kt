package app.clahome.system.sendtocar

import app.clahome.core.Clock
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class NtfyPolicyTest {

    private val topic = "test_topic_0123456789abcdefXYZ-_" // fake (32 chars): never the real one
    private val now = 1_800_000_000L

    private fun msg(id: String? = "abc123", time: Long? = now - 60, message: String? = "10 Downing Street, London", t: String? = topic) =
        NtfyEvent(id = id, time = time, event = "message", topic = t, message = message)

    private fun eval(e: NtfyEvent, seen: Set<String> = emptySet()) = MessagePolicy.evaluate(e, topic, now) { it in seen }

    private fun rejection(e: NtfyEvent, seen: Set<String> = emptySet()) = (eval(e, seen) as Verdict.Reject).why

    @Test
    fun acceptsAFreshValidRoute() {
        val v = eval(msg()) as Verdict.Accept
        assertEquals("abc123", v.id)
        assertEquals(now - 60, v.timeSec)
        assertEquals("10 Downing Street, London", v.route.label)
    }

    @Test
    fun rejectsInvalidMessages() {
        assertEquals(Rejection.BAD_ID, rejection(msg(id = null)))
        assertEquals(Rejection.BAD_ID, rejection(msg(id = "../x")))
        assertEquals(Rejection.WRONG_TOPIC, rejection(msg(t = "another_topic_0123456789abcdef")))
        assertEquals(Rejection.DUPLICATE, rejection(msg(), seen = setOf("abc123")))
        assertEquals(Rejection.NO_TIME, rejection(msg(time = null)))
        assertEquals(Rejection.TOO_OLD, rejection(msg(time = now - MessagePolicy.MAX_AGE_SEC - 1)))
        assertEquals(Rejection.FROM_FUTURE, rejection(msg(time = now + MessagePolicy.MAX_FUTURE_SEC + 1)))
        assertEquals(Rejection.EMPTY, rejection(msg(message = " ")))
        assertEquals(Rejection.TOO_LARGE, rejection(msg(message = "ll=51.5,-0.1 " + "x".repeat(MessagePolicy.MAX_MESSAGE_BYTES))))
        assertEquals(Rejection.NOT_A_ROUTE, rejection(msg(message = "https://example.com/phish")))
        // Exactly 30 minutes old is still accepted.
        assertTrue(eval(msg(time = now - MessagePolicy.MAX_AGE_SEC)) is Verdict.Accept)
    }

    @Test
    fun twoKilobyteLimitCountsUtf8Bytes() {
        val multiByte = "é".repeat(1100) // 2200 bytes, 1100 chars
        assertEquals(Rejection.TOO_LARGE, rejection(msg(message = multiByte)))
    }

    @Test
    fun protocolParsing() {
        val e = NtfyProtocol.parse("""{"id":"Xy1","time":1700000000,"expires":1700043200,"event":"message","topic":"t","message":"hi","tags":["a"]}""")!!
        assertEquals("Xy1", e.id)
        assertEquals(1_700_000_000L, e.time)
        assertEquals("message", e.event)
        assertNull(NtfyProtocol.parse("not json"))
        assertNull(NtfyProtocol.parse("""{"id": 5, "time": "soon"}"""))
        assertTrue(NtfyProtocol.isValidTopic(topic))
        assertFalse(NtfyProtocol.isValidTopic(""))
        assertFalse(NtfyProtocol.isValidTopic("short"))
        // 24..64 characters of [A-Za-z0-9_-] (C6; the owner's topic is 32).
        assertTrue(NtfyProtocol.isValidTopic("a".repeat(24)))
        assertTrue(NtfyProtocol.isValidTopic("Z-_9".repeat(16)))
        assertFalse(NtfyProtocol.isValidTopic("a".repeat(23)))
        assertFalse(NtfyProtocol.isValidTopic("a".repeat(65)))
        assertFalse(NtfyProtocol.isValidTopic("has/slash/0123456789abcdefghij"))
        assertFalse(NtfyProtocol.isValidTopic("has space 0123456789abcdefghij"))
        assertFalse(NtfyProtocol.isValidTopic("caf\u00e9_0123456789abcdefghijkl"))
        assertFalse(NtfyProtocol.isValidTopic("$topic\n"))
        val url = NtfyProtocol.subscribeUrl("https://ntfy.sh/".toHttpUrl(), topic)
        assertEquals("/$topic/json", url.encodedPath)
        assertEquals("30m", url.queryParameter("since"))
        assertEquals("https", url.scheme)
        assertEquals("https://ntfy.sh/$topic", NtfyProtocol.publishUrl(NtfyProtocol.DEFAULT_BASE, topic))
    }

    @Test
    fun anythingOlderThanTheNewestAcceptedRouteIsAReplayEvenIfItsIdWasForgotten() {
        val e = NtfyEvent(id = "evicted1", time = now - 120, event = NtfyProtocol.EVENT_MESSAGE, topic = topic, message = "Abbey Road")
        assertTrue(MessagePolicy.evaluate(e, topic, now, watermarkSec = null) { false } is Verdict.Accept)
        val replay = MessagePolicy.evaluate(e, topic, now, watermarkSec = now - 60) { false }
        assertEquals(Rejection.DUPLICATE, (replay as Verdict.Reject).why)
        // Same second as the watermark, different id: a second real share, accepted.
        assertTrue(MessagePolicy.evaluate(e.copy(time = now - 60), topic, now, watermarkSec = now - 60) { false } is Verdict.Accept)
    }

    @Test
    fun serverClockAdvancesWithTheMonotonicClock() {
        var elapsed = 5_000L
        val clock = ServerClock(Clock { elapsed }) { 42L }
        assertEquals(42L, clock.nowSec()) // wall-clock fallback before any open event
        clock.update(now)
        elapsed += 90_000
        assertEquals(now + 90, clock.nowSec())
        clock.update(null)
        clock.update(-1)
        assertEquals(now + 90, clock.nowSec())
    }

    @Test
    fun seenIdsArePersistedBoundedAndPruned() {
        var stored: String? = null
        val persistence = object : SeenIds.Persistence {
            override fun load() = stored
            override fun save(value: String) {
                stored = value
            }
        }
        val a = SeenIds(persistence)
        a.add("old", now - SeenIds.RETAIN_SEC - 10, now - SeenIds.RETAIN_SEC - 10)
        a.add("m1", now - 60, now)
        assertFalse(a.contains("old")) // pruned
        assertTrue(a.contains("m1"))
        // A new process sees the same ids (only ids and times are stored, no content).
        val b = SeenIds(persistence)
        assertTrue(b.contains("m1"))
        assertEquals("w=${now - 60};m1:${now - 60}", stored)
        assertEquals(now - 60, b.watermarkSec)
        repeat(SeenIds.MAX_ENTRIES + 10) { b.add("id$it", now, now) }
        assertFalse(b.contains("id0"))
        assertTrue(b.contains("id${SeenIds.MAX_ENTRIES + 9}"))
        // The old format (no watermark) still loads; junk in storage is ignored.
        stored = "bad entry,:,x:y,ok:5"
        val c = SeenIds(persistence)
        assertTrue(c.contains("ok"))
        assertFalse(c.contains("bad entry"))
    }

    @Test
    fun backoffGrowsExponentiallyWithJitterAndCaps() {
        val b = Backoff(baseMs = 1_000, maxMs = 30_000, random = Random(7))
        val delays = List(8) { b.nextDelayMs() }
        assertEquals(1_000.0, delays[0].toDouble(), 200.0)
        assertEquals(2_000.0, delays[1].toDouble(), 400.0)
        assertEquals(4_000.0, delays[2].toDouble(), 800.0)
        assertTrue(delays.all { it in 500..30_000 })
        assertEquals(30_000.0, delays.last().toDouble(), 6_000.0)
        b.reset()
        assertEquals(1_000.0, b.nextDelayMs().toDouble(), 200.0)
    }
}
