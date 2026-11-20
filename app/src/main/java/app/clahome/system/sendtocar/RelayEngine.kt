package app.clahome.system.sendtocar

import app.clahome.core.Clock
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.IOException

/**
 * When the relay may hold its connection: screen on, unit not in MCU standby, and a network up. [network]
 * identifies the default network; when it changes (SIM -> Wi-Fi / hotspot) the stream reconnects at once.
 */
internal data class RelayGate(val awake: Boolean, val online: Boolean, val network: Long = 0L) {
    val open: Boolean get() = awake && online
}

/**
 * The ntfy.sh subscription loop (docs/REQUIREMENTS.md C6), free of Android types so it is unit-tested against
 * MockWebServer.
 *
 * - One streaming `GET <base>/<topic>/json?since=30m` at a time. Every (re)connect asks for the last 30 minutes;
 *   [SeenIds] makes the replay idempotent.
 * - Exponential backoff with jitter on errors; immediate retry when the network comes back.
 * - Closes the stream while the [RelayGate] is shut (screen off, standby, offline) and doesn't reconnect until
 *   it opens again.
 * - A burst of accepted messages (the replay after a reconnect) is settled for [settleMs] and only the newest
 *   one is handed to [onRoute], so Waze isn't sent through every route of the last half hour.
 * - Started routes are rate limited ([StartLimiter]): if the topic ever leaked, a stream of posts can't keep
 *   rerouting Waze and flashing the banner while driving. The excess is dropped as RATE_LIMITED.
 * - Never logs the topic, URLs, message content or destinations: [log] gets fixed strings and enum names.
 */
internal class RelayEngine(
    private val http: OkHttpClient,
    private val base: HttpUrl,
    private val topic: String,
    private val clock: Clock,
    private val wallSeconds: () -> Long,
    private val seen: SeenIds,
    private val backoff: Backoff = Backoff(),
    private val settleMs: Long = SETTLE_MS,
    private val healthyAfterMs: Long = HEALTHY_AFTER_MS,
    private val rateLimitDelayMs: Long = RATE_LIMIT_DELAY_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val limiter: StartLimiter = StartLimiter(),
    private val onRoute: suspend (RouteRequest) -> Unit,
    private val log: (String) -> Unit = {},
) {
    private val _status = MutableStateFlow(RelayStatus(RelayState.CONNECTING))
    val status: StateFlow<RelayStatus> = _status.asStateFlow()

    private val serverClock = ServerClock(clock, wallSeconds)

    /** Runs until cancelled. */
    suspend fun run(gate: StateFlow<RelayGate>) = coroutineScope {
        val settler = Settler(this)
        while (isActive) {
            val g = gate.value
            if (!g.awake) {
                setState(RelayState.PAUSED)
                gate.first { it.awake }
                continue
            }
            if (!g.online) {
                setState(RelayState.OFFLINE)
                gate.first { !it.awake || it.online }
                backoff.reset() // A fresh network deserves a fresh start.
                continue
            }
            setState(RelayState.CONNECTING)
            when (val outcome = stream(gate, settler)) {
                Outcome.GateClosed -> Unit
                Outcome.Closed -> {
                    // The server ended a stream (ntfy does this now and then): reconnect after a short backoff.
                    setState(RelayState.CONNECTING)
                    withTimeoutOrNull(backoff.nextDelayMs()) { gate.first { it != g } }
                }
                is Outcome.Failed -> {
                    val wait = maxOf(backoff.nextDelayMs(), outcome.minDelayMs)
                    _status.update { it.copy(state = RelayState.OFFLINE, lastError = outcome.reason) }
                    log("Stream failed (${outcome.reason}); retry in ${wait / 1000}s")
                    // Retry early if the gate flips (network back, or screen off -> loop pauses).
                    withTimeoutOrNull(wait) { gate.first { it != g } }
                }
            }
        }
    }

    private sealed interface Outcome {
        data object GateClosed : Outcome

        data object Closed : Outcome

        data class Failed(val reason: String, val minDelayMs: Long = 0L) : Outcome
    }

    private suspend fun stream(gate: StateFlow<RelayGate>, settler: Settler): Outcome = coroutineScope {
        val request = Request.Builder()
            .url(NtfyProtocol.subscribeUrl(base, topic))
            .header("Accept", "application/x-ndjson")
            .build()
        val call = http.newCall(request)
        val startNetwork = gate.value.network
        fun interrupted(g: RelayGate) = !g.open || g.network != startNetwork
        // Closes the socket when the gate shuts, the default network changes, or this coroutine is cancelled;
        // the blocking read then throws.
        val watcher = launch {
            try {
                gate.first(::interrupted)
            } finally {
                call.cancel()
            }
        }
        val connectedAtMs = clock.nowMs()
        var opened = false
        try {
            withContext(io) {
                readStream(call) { event ->
                    if (event.event == NtfyProtocol.EVENT_OPEN && !opened) {
                        opened = true
                        setState(RelayState.LISTENING, clearError = true)
                        log("Listening")
                    }
                    if (opened && clock.nowMs() - connectedAtMs >= healthyAfterMs) backoff.reset()
                    handle(event, settler)
                }
            }
            if (opened && clock.nowMs() - connectedAtMs >= healthyAfterMs) backoff.reset()
            if (opened) Outcome.Closed else Outcome.Failed("closed before open")
        } catch (e: HttpStatus) {
            // 4xx (429 rate limit, 401/403 protected topic, ...) won't fix itself quickly: wait at least a minute.
            Outcome.Failed("HTTP ${e.code}", if (e.code in 400..499) rateLimitDelayMs else 0L)
        } catch (e: IOException) {
            if (interrupted(gate.value)) Outcome.GateClosed else Outcome.Failed(e.javaClass.simpleName.ifEmpty { "IOException" })
        } finally {
            watcher.cancel()
        }
    }

    private class HttpStatus(val code: Int) : IOException()

    private inline fun readStream(call: Call, onEvent: (NtfyEvent) -> Unit) {
        call.execute().use { response ->
            if (!response.isSuccessful) throw HttpStatus(response.code)
            val source = response.body?.source() ?: throw EOFException()
            while (!source.exhausted()) {
                // Bounded: a line without '\n' within the limit throws (protocol error -> reconnect).
                val line = source.readUtf8LineStrict(NtfyProtocol.MAX_LINE_BYTES)
                if (line.isBlank()) continue
                NtfyProtocol.parse(line)?.let(onEvent)
            }
        }
    }

    private fun handle(event: NtfyEvent, settler: Settler) {
        when (event.event) {
            NtfyProtocol.EVENT_OPEN, NtfyProtocol.EVENT_KEEPALIVE -> serverClock.update(event.time)
            NtfyProtocol.EVENT_MESSAGE -> {
                val nowSec = serverClock.nowSec()
                when (val v = MessagePolicy.evaluate(event, topic, nowSec, seen.watermarkSec, seen::contains)) {
                    is Verdict.Accept -> {
                        seen.add(v.id, v.timeSec, nowSec)
                        _status.update { it.copy(lastMessageAtMs = clock.nowMs()) }
                        log("Route accepted")
                        settler.offer(v.route, v.timeSec)
                    }
                    // Rejected ids are not remembered: junk must never push accepted ones out of the bounded set,
                    // and a replayed reject is simply rejected again.
                    is Verdict.Reject -> if (v.why != Rejection.DUPLICATE) log("Message ignored: ${v.why}")
                }
            }
            else -> Unit
        }
    }

    private fun setState(state: RelayState, clearError: Boolean = false) {
        _status.update { if (clearError) it.copy(state = state, lastError = null) else it.copy(state = state) }
    }

    /** Collapses a burst of accepted routes into the newest one. */
    private inner class Settler(private val scope: kotlinx.coroutines.CoroutineScope) {
        private var newest: Pair<RouteRequest, Long>? = null
        private var job: Job? = null

        @Synchronized
        fun offer(route: RouteRequest, timeSec: Long) {
            val current = newest
            if (current == null || timeSec >= current.second) newest = route to timeSec
            if (job?.isActive == true) return
            job = scope.launch {
                delay(settleMs)
                val pick = synchronized(this@Settler) { newest.also { newest = null } } ?: return@launch
                if (!limiter.tryStart(clock.nowMs())) {
                    log("Message ignored: ${Rejection.RATE_LIMITED}")
                    return@launch
                }
                onRoute(pick.first)
            }
        }
    }

    companion object {
        const val SETTLE_MS = 1_500L
        const val HEALTHY_AFTER_MS = 30_000L
        const val RATE_LIMIT_DELAY_MS = 60_000L
    }
}

/**
 * At most one started route per [minGapMs] and [maxPerWindow] per [windowMs] ([app.clahome.core.Clock] time).
 * Thread-safe.
 */
internal class StartLimiter(
    private val minGapMs: Long = 30_000L,
    private val maxPerWindow: Int = 5,
    private val windowMs: Long = 10 * 60_000L,
) {
    private val starts = ArrayDeque<Long>()

    @Synchronized
    fun tryStart(nowMs: Long): Boolean {
        while (starts.isNotEmpty() && nowMs - starts.first() >= windowMs) starts.removeFirst()
        val last = starts.lastOrNull()
        if (last != null && nowMs - last < minGapMs) return false
        if (starts.size >= maxPerWindow) return false
        starts.addLast(nowMs)
        return true
    }
}
