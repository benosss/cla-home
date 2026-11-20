package app.clahome.system.sendtocar

import app.clahome.core.Clock
import app.clahome.core.RelayState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit

/** The ntfy subscription loop against a local MockWebServer standing in for ntfy.sh. */
class RelayEngineTest {

    private val topic = "test_topic_0123456789abcdefXYZ-_" // fake (32 chars): never the real one
    private val serverNow = 1_800_000_000L
    private lateinit var server: MockWebServer
    private val routes = Channel<RouteRequest>(Channel.UNLIMITED)
    private val logs: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val scope = CoroutineScope(Dispatchers.Default + Job())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        scope.coroutineContext[Job]?.cancel()
        server.shutdown()
    }

    private fun engine(
        seen: SeenIds = SeenIds(),
        backoffBaseMs: Long = 20,
        limiter: StartLimiter = StartLimiter(minGapMs = 0, maxPerWindow = 100),
    ) = RelayEngine(
        http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build(),
        base = server.url("/"),
        topic = topic,
        clock = Clock { System.nanoTime() / 1_000_000 },
        wallSeconds = { 0L }, // deliberately wrong: ages must come from the server's open event
        seen = seen,
        backoff = Backoff(baseMs = backoffBaseMs, maxMs = maxOf(100, backoffBaseMs * 2)),
        settleMs = 150,
        healthyAfterMs = 60_000,
        rateLimitDelayMs = 50,
        limiter = limiter,
        onRoute = { routes.send(it) },
        log = { logs += it },
    )

    private fun open(time: Long = serverNow) = """{"id":"o1","time":$time,"event":"open","topic":"$topic"}"""

    private fun keepalive(time: Long = serverNow) = """{"id":"k1","time":$time,"event":"keepalive","topic":"$topic"}"""

    private fun message(id: String, ageSec: Long, text: String) =
        """{"id":"$id","time":${serverNow - ageSec},"event":"message","topic":"$topic","message":${quote(text)}}"""

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun stream(vararg lines: String) = MockResponse()
        .setHeader("Content-Type", "application/x-ndjson")
        .setBody(lines.joinToString("\n", postfix = "\n"))

    private suspend fun nextRoute(timeoutMs: Long = 5_000): RouteRequest? = withTimeoutOrNull(timeoutMs) { routes.receive() }

    @Test
    fun replaysLastThirtyMinutesOnEveryConnectDedupesAndValidates() = runBlocking {
        server.enqueue(
            stream(
                open(),
                message("m1", ageSec = 600, text = "https://waze.com/ul?ll=51.50135,-0.14189&navigate=yes"),
                message("old", ageSec = 3_600, text = "10 Downing Street, London"), // older than 30 min
                message("bad", ageSec = 30, text = "https://evil.example/phish"), // not a route
            ),
        )
        server.enqueue(
            stream(
                open(serverNow + 5),
                message("m1", ageSec = 600, text = "https://waze.com/ul?ll=51.50135,-0.14189&navigate=yes"), // replayed
                message("m2", ageSec = 2, text = "Trafalgar Square"),
            ),
        )
        val gate = MutableStateFlow(RelayGate(awake = true, online = true))
        // Reconnect slower than the settle window, so the two streams' routes stay separate.
        val e = engine(backoffBaseMs = 500)
        val job = scope.launch { e.run(gate) }

        val first = nextRoute() as RouteRequest.Coordinates
        assertEquals(51.50135, first.lat, 1e-9)
        val second = nextRoute() as RouteRequest.Query
        assertEquals("Trafalgar Square", second.text)
        assertNull("m1 must not be replayed twice", nextRoute(600))
        job.cancelAndJoin()

        val r1 = server.takeRequest(1, TimeUnit.SECONDS)!!
        val r2 = server.takeRequest(1, TimeUnit.SECONDS)!!
        listOf(r1, r2).forEach { r ->
            assertEquals("/$topic/json", r.requestUrl!!.encodedPath)
            assertEquals("30m", r.requestUrl!!.queryParameter("since"))
            assertEquals("GET", r.method)
        }
        assertTrue(logs.any { it == "Message ignored: TOO_OLD" })
        assertTrue(logs.any { it == "Message ignored: NOT_A_ROUTE" })
        // Logs never contain the topic or any destination.
        assertTrue(logs.none { it.contains(topic) || it.contains("Trafalgar") || it.contains("51.5") })
    }

    @Test
    fun aReplayedBurstStartsOnlyTheNewestRoute() = runBlocking {
        server.enqueue(
            stream(
                open(),
                message("a", ageSec = 900, text = "Kings Cross Station"),
                message("c", ageSec = 60, text = "Paddington Station"),
                message("b", ageSec = 300, text = "Euston Station"),
                keepalive(),
            ),
        )
        val e = engine()
        val job = scope.launch { e.run(MutableStateFlow(RelayGate(awake = true, online = true))) }
        assertEquals("Paddington Station", (nextRoute() as RouteRequest.Query).text)
        assertNull(nextRoute(500))
        job.cancelAndJoin()
    }

    @Test
    fun startedRoutesAreRateLimitedSoALeakedTopicCantKeepReroutingWaze() = runBlocking {
        // A route was started a moment ago; a second one now is dropped, not started.
        val limiter = StartLimiter(minGapMs = 60_000, maxPerWindow = 5)
        assertTrue(limiter.tryStart(System.nanoTime() / 1_000_000)) // the engine's clock
        server.enqueue(stream(open(), message("r2", 2, "Baker Street")))
        val e = engine(limiter = limiter)
        val job = scope.launch { e.run(MutableStateFlow(RelayGate(awake = true, online = true))) }
        assertNull(nextRoute(700))
        assertTrue(logs.any { it == "Message ignored: RATE_LIMITED" })
        job.cancelAndJoin()
    }

    @Test
    fun startLimiterAllowsOnePerGapAndFivePerWindow() {
        val l = StartLimiter(minGapMs = 30_000, maxPerWindow = 5, windowMs = 600_000)
        assertTrue(l.tryStart(0))
        assertFalse(l.tryStart(29_999))
        for (i in 1..4) assertTrue(l.tryStart(i * 30_000L))
        assertFalse("sixth within ten minutes", l.tryStart(5 * 30_000L))
        assertTrue("first one aged out", l.tryStart(600_000L))
    }

    @Test
    fun seenIdsSurviveARestart() = runBlocking {
        val seen = SeenIds()
        server.enqueue(stream(open(), message("m1", 60, "Abbey Road")))
        val job1 = scope.launch { engine(seen).run(MutableStateFlow(RelayGate(awake = true, online = true))) }
        assertEquals("Abbey Road", (nextRoute() as RouteRequest.Query).text)
        job1.cancelAndJoin()

        server.enqueue(stream(open(), message("m1", 61, "Abbey Road")))
        val job2 = scope.launch { engine(seen).run(MutableStateFlow(RelayGate(awake = true, online = true))) }
        assertNull(nextRoute(700))
        job2.cancelAndJoin()
    }

    @Test
    fun staysDisconnectedWhilePausedOrOfflineAndClosesTheStreamWhenTheGateShuts() = runBlocking {
        val gate = MutableStateFlow(RelayGate(awake = false, online = true))
        val e = engine()
        val job = scope.launch { e.run(gate) }
        withTimeout(2_000) { e.status.first { it.state == RelayState.PAUSED } }
        gate.value = RelayGate(awake = true, online = false)
        withTimeout(2_000) { e.status.first { it.state == RelayState.OFFLINE } }
        delay(200)
        assertEquals("no request while paused or offline", 0, server.requestCount)

        // A long, slowly delivered stream: open, then keepalives trickling in.
        server.enqueue(
            stream(open(), *Array(200) { keepalive() }).throttleBody(64, 50, TimeUnit.MILLISECONDS),
        )
        gate.value = RelayGate(awake = true, online = true)
        withTimeout(3_000) { e.status.first { it.state == RelayState.LISTENING } }
        assertEquals(1, server.requestCount)

        gate.value = RelayGate(awake = false, online = true) // screen off / standby
        withTimeout(3_000) { e.status.first { it.state == RelayState.PAUSED } }
        delay(300)
        assertEquals("no reconnect while paused", 1, server.requestCount)

        server.enqueue(stream(open(), message("m9", 5, "Covent Garden")))
        gate.value = RelayGate(awake = true, online = true)
        assertEquals("Covent Garden", (nextRoute() as RouteRequest.Query).text)
        assertTrue(server.requestCount >= 2) // plus the reconnect after that stream ended
        job.cancelAndJoin()
    }

    @Test
    fun aDefaultNetworkSwitchReconnectsAtOnce() = runBlocking {
        server.enqueue(stream(open(), *Array(200) { keepalive() }).throttleBody(64, 50, TimeUnit.MILLISECONDS))
        val gate = MutableStateFlow(RelayGate(awake = true, online = true, network = 1L))
        // A long backoff proves the reconnect after the switch doesn't wait for it.
        val e = engine(backoffBaseMs = 10_000)
        val job = scope.launch { e.run(gate) }
        withTimeout(3_000) { e.status.first { it.state == RelayState.LISTENING } }
        server.enqueue(stream(open(), message("w1", 5, "Leicester Square")))
        gate.value = RelayGate(awake = true, online = true, network = 2L) // SIM -> Wi-Fi
        assertEquals("Leicester Square", (nextRoute(3_000) as RouteRequest.Query).text)
        assertTrue(server.requestCount >= 2)
        job.cancelAndJoin()
    }

    @Test
    fun httpErrorsBackOffAndRecover() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(stream(open(), message("m1", 10, "Hyde Park Corner")))
        val e = engine()
        val job = scope.launch { e.run(MutableStateFlow(RelayGate(awake = true, online = true))) }
        assertEquals("Hyde Park Corner", (nextRoute() as RouteRequest.Query).text)
        assertTrue(server.requestCount >= 3)
        assertTrue(logs.any { it.startsWith("Stream failed (HTTP 500)") })
        assertTrue(logs.any { it.startsWith("Stream failed (HTTP 429)") })
        withTimeout(2_000) { e.status.first { it.lastMessageAtMs != null } }
        job.cancelAndJoin()
    }

    @Test
    fun anOverlongLineIsAProtocolErrorNotAMemoryHog() = runBlocking {
        server.enqueue(stream(open(), "x".repeat(NtfyProtocol.MAX_LINE_BYTES.toInt() + 10)))
        server.enqueue(stream(open(), message("m1", 10, "Marble Arch")))
        val e = engine()
        val job = scope.launch { e.run(MutableStateFlow(RelayGate(awake = true, online = true))) }
        assertEquals("Marble Arch", (nextRoute() as RouteRequest.Query).text)
        assertTrue(server.requestCount >= 2)
        assertTrue(logs.any { it.startsWith("Stream failed (EOFException)") })
        job.cancelAndJoin()
    }
}
