package app.clahome.car

import app.clahome.car.decode.CallTracker
import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CanUpdate
import app.clahome.car.decode.CarStateReducer
import app.clahome.car.decode.StockLogEvent
import app.clahome.car.decode.StockLogParser
import app.clahome.car.logcat.LineSource
import app.clahome.car.logcat.LogLine
import app.clahome.car.logcat.ReaderItem
import app.clahome.core.CallLogEntry
import app.clahome.core.CallState
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.InputEvent
import app.clahome.core.SourceHealth
import app.clahome.core.StockEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The logcat car data source: one reader feeding the CAN decoder, the decoded-line parser, the key events
 * and the BT call tracker. Everything downstream (car state, input, calls) is a view of this pipeline.
 * A second source (the "data bridge") would be another [LineSource] or a separate CarDataSource
 * (see [FallbackCarDataSource]).
 *
 * Nothing here logs line content: the BT lines carry phone numbers and phonebook names.
 */
class CarLogPipeline(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val clock: Clock,
    private val source: LineSource,
    wallClock: () -> Long = System::currentTimeMillis,
) {
    private val reducer = CarStateReducer()
    private val calls = CallTracker(wallClock)
    private val lock = Mutex()
    private val rate = RateMeter()
    private val unknownTypesLogged = HashSet<Int>()

    private val _state = MutableStateFlow(CarState())
    val state: StateFlow<CarState> = _state.asStateFlow()

    private val _health = MutableStateFlow(SourceHealth(source = SOURCE_NAME))
    val health: StateFlow<SourceHealth> = _health.asStateFlow()

    private val _input = MutableSharedFlow<InputEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val input: SharedFlow<InputEvent> = _input.asSharedFlow()

    private val _stockEvents = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** ACC on/off as seen in the log (`onWakeUp` / `onEnterStandbyMode`), live lines only. */
    val stockEvents: SharedFlow<StockEvent> = _stockEvents.asSharedFlow()

    private val _callState = MutableStateFlow<CallState>(CallState.Idle)
    val callState: StateFlow<CallState> = _callState.asStateFlow()

    private val _recentCalls = MutableStateFlow<List<CallLogEntry>>(emptyList())
    val recentCalls: StateFlow<List<CallLogEntry>> = _recentCalls.asStateFlow()

    private val _connectedPhone = MutableStateFlow<String?>(null)
    val connectedPhone: StateFlow<String?> = _connectedPhone.asStateFlow()

    private val _stockPid = MutableStateFlow<Int?>(null)

    /**
     * Process id of the stock launcher, from its live log lines; null until one is seen. A new value means
     * its process restarted (its `launcherHandler` is null again until the stock Launcher activity runs).
     */
    val stockPid: StateFlow<Int?> = _stockPid.asStateFlow()

    private val started = AtomicBoolean(false)
    private var lastHealthAtMs = Long.MIN_VALUE / 2

    fun start() {
        if (!started.compareAndSet(false, true)) return
        _health.update { it.copy(status = SourceHealth.Status.STARTING) }
        scope.launch(dispatcher) {
            source.items().collect { item ->
                when (item) {
                    is ReaderItem.Line -> process(item.text, item.live, clock.nowMs())
                    is ReaderItem.Restarting -> {
                        CarLog.w(TAG, "Log reader restarting (#${item.attempt}): ${item.reason}")
                        _health.update {
                            it.copy(status = SourceHealth.Status.ERROR, restarts = it.restarts + 1, detail = item.reason)
                        }
                    }
                }
            }
        }
        // Cheap watchdog: marks the source stale and drops a call that never got its end line.
        scope.launch(dispatcher) {
            while (isActive) {
                delay(WATCHDOG_MS)
                checkHealth(clock.nowMs())
            }
        }
    }

    /** Stale detection and the call safety net. Public for tests. */
    suspend fun checkHealth(nowMs: Long) = lock.withLock {
        if (calls.expire(nowMs)) publishCalls()
        val last = _health.value.lastFrameAtMs
        if (last != null && nowMs - last > STALE_MS && _health.value.status == SourceHealth.Status.OK) {
            _health.update { it.copy(status = SourceHealth.Status.STALE, framesPerSecond = 0f) }
            if (reducer.setStale(true)) _state.value = reducer.current
        }
    }

    /** Processes one raw logcat line. Public for fixture tests. */
    suspend fun process(raw: String, live: Boolean, nowMs: Long) = lock.withLock {
        val line = LogLine.parse(raw) ?: return@withLock
        val handled = when (line.tag) {
            TAG_CANBOX -> handleFrame(line.message, nowMs)
            TAG_LISTEN, TAG_MAIN_SERVICE -> handleDecoded(line.message, live, nowMs)
            TAG_BT -> {
                if (calls.apply(line.message, nowMs, live)) publishCalls()
                false
            }
            else -> false
        }
        if (live && line.pid > 0 && line.tag != TAG_BT && _stockPid.value != line.pid) _stockPid.value = line.pid
        if (handled) touchHealth(nowMs)
    }

    private fun handleFrame(message: String, nowMs: Long): Boolean {
        val start = message.indexOf("canboxParse:[")
        if (start < 0) return false
        val end = message.indexOf(']', start)
        if (end < 0) return false
        val hex = message.substring(start + 13, end)
        val update = CanFrameDecoder.decode(hex) ?: return true
        if (update is CanUpdate.Unknown) logUnknown(update)
        if (reducer.applyRaw(update, nowMs)) _state.value = reducer.current
        return true
    }

    private fun handleDecoded(message: String, live: Boolean, nowMs: Long): Boolean {
        val event = StockLogParser.parse(message) ?: return false
        when (event) {
            is StockLogEvent.Key -> if (live) _input.tryEmit(InputEvent(event.key, event.state, nowMs, event.raw))
            StockLogEvent.Wake -> if (live) {
                reducer.onWake(nowMs)
                _stockEvents.tryEmit(StockEvent.Wake)
            }
            StockLogEvent.Standby -> if (live) {
                reducer.onStandby(nowMs)
                _stockEvents.tryEmit(StockEvent.Standby)
            }
            else -> if (reducer.applyLog(event, nowMs)) _state.value = reducer.current
        }
        return true
    }

    /** Frames whose meaning on this car isn't verified: once per type, so they can be checked on the car. */
    private fun logUnknown(update: CanUpdate.Unknown) {
        if (unknownTypesLogged.size >= MAX_UNKNOWN_TYPES_LOGGED || !unknownTypesLogged.add(update.type)) return
        val note = if (update.type == 0x37) " (stock decodes it as sport/ESP panel info; unverified on this car)" else ""
        CarLog.i(TAG, String.format(java.util.Locale.ROOT, "Unknown CAN frame 0x%02x [%s]%s", update.type, update.hex.take(64), note))
    }

    private fun publishCalls() {
        _callState.value = calls.state
        _recentCalls.value = calls.recent
        _connectedPhone.value = calls.connectedPhone
    }

    // Health is diagnostics only: update it at most once a second.
    private fun touchHealth(nowMs: Long) {
        rate.record(nowMs)
        if (nowMs - lastHealthAtMs < 1_000L && _health.value.status == SourceHealth.Status.OK) return
        lastHealthAtMs = nowMs
        val fps = rate.perSecond(nowMs)
        _health.update {
            it.copy(
                status = SourceHealth.Status.OK,
                lastFrameAtMs = nowMs,
                framesPerSecond = fps,
                detail = listOfNotNull(
                    _state.value.canboxVersion?.let { v -> "CAN box $v" },
                    String.format(java.util.Locale.ROOT, "%.1f frames/s", fps),
                ).joinToString(" · "),
            )
        }
        if (reducer.setStale(false)) _state.value = reducer.current
    }

    companion object {
        const val SOURCE_NAME = "logcat"
        private const val TAG = "CarLogPipeline"
        const val TAG_CANBOX = "driverlog_canbox"
        const val TAG_LISTEN = "listenlogread"
        const val TAG_MAIN_SERVICE = "com.touchus.benchilauncher.MainService"
        const val TAG_BT = "com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2"
        private const val WATCHDOG_MS = 5_000L
        const val STALE_MS = 15_000L
        private const val MAX_UNKNOWN_TYPES_LOGGED = 16
    }
}

/** Messages per second over a sliding window of whole seconds. Fixed memory; not thread-safe. */
internal class RateMeter(private val windowSeconds: Int = 10) {
    private val counts = IntArray(windowSeconds)
    private val seconds = LongArray(windowSeconds) { Long.MIN_VALUE }
    private var firstSecond = Long.MIN_VALUE

    fun record(nowMs: Long) {
        val second = Math.floorDiv(nowMs, 1_000L)
        if (firstSecond == Long.MIN_VALUE) firstSecond = second
        val slot = Math.floorMod(second, windowSeconds.toLong()).toInt()
        if (seconds[slot] != second) {
            seconds[slot] = second
            counts[slot] = 0
        }
        counts[slot]++
    }

    /** Average over the window (or since the first message, if that is shorter). */
    fun perSecond(nowMs: Long): Float {
        if (firstSecond == Long.MIN_VALUE) return 0f
        val now = Math.floorDiv(nowMs, 1_000L)
        var total = 0
        for (i in 0 until windowSeconds) if (now - seconds[i] in 0 until windowSeconds) total += counts[i]
        val span = (now - firstSecond + 1).coerceIn(1L, windowSeconds.toLong())
        return total.toFloat() / span
    }
}
