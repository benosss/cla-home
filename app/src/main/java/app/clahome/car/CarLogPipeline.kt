package app.clahome.car

import app.clahome.car.decode.CallTracker
import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CanUpdate
import app.clahome.car.decode.CarStateReducer
import app.clahome.car.decode.StockLogEvent
import app.clahome.car.decode.StockLogParser
import app.clahome.car.logcat.LineSource
import app.clahome.car.logcat.LogLine
import app.clahome.car.logcat.LogOriginFilter
import app.clahome.car.logcat.ReaderItem
import app.clahome.core.CallLogEntry
import app.clahome.core.CallState
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.Clock
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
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
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val climateStore: ClimateStore? = null,
    private val phoneStore: PhoneStore? = null,
    private val bootId: () -> String = { BootId.current },
) {
    private val reducer = CarStateReducer()
    private val calls = CallTracker(wallClock)
    private val lock = Mutex()
    private val rate = RateMeter()
    private val unknownTypesLogged = HashSet<Int>()
    private val origin = LogOriginFilter()
    private val failuresLogged = HashSet<String>()

    /** ACC as the seed last showed it (true = standby); null = the seed said nothing about ACC. */
    private var seedStandby: Boolean? = null
    private var seedDone = false
    private var liveSeen = false
    private var staleCallKeysLogged = false

    /** The climate saved before this process started; read once, on the pipeline's dispatcher. */
    private var savedClimate: SavedClimate? = null
    private var savedClimateLoaded = false
    private var savedClimateShownLogged = false

    /** The last climate written to [climateStore], so only a change is written. */
    private var persistedClimate: Climate? = null

    /** [phoneStore] was read (once, before the first line); [persistedPhone] mirrors what it holds. */
    private var phoneRestored = false
    private var persistedPhone: SavedPhone? = null
    private var phoneConfirmations = 0

    private val _state = MutableStateFlow(CarState())
    val state: StateFlow<CarState> = _state.asStateFlow()

    private val _health = MutableStateFlow(SourceHealth(source = SOURCE_NAME))
    val health: StateFlow<SourceHealth> = _health.asStateFlow()

    private val _input = MutableSharedFlow<InputEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val input: SharedFlow<InputEvent> = _input.asSharedFlow()

    private val _stockEvents = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** ACC on/off as seen in the log (`onWakeUp` / `onEnterStandbyMode`) and the stock media restore, live lines only. */
    val stockEvents: SharedFlow<StockEvent> = _stockEvents.asSharedFlow()

    private val _restoredAcc = MutableStateFlow<RestoredAcc?>(null)

    /**
     * The ACC state rebuilt from the start-up seed, published once the seed is complete (REQUIREMENTS H2: after the
     * stock launcher force-stops us at ACC off, the restarted process must know it is in standby). Later, replayed
     * (non-live) ACC lines from a logcat restart update it too. Never an action: consumers set state, emit nothing.
     */
    val restoredAcc: StateFlow<RestoredAcc?> = _restoredAcc.asStateFlow()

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
                    ReaderItem.SeedDone -> onSeedDone()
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

    /** The seed is complete: publish the ACC state it showed. Public for tests. */
    suspend fun onSeedDone() = lock.withLock {
        if (seedDone) return@withLock
        seedDone = true
        restorePhoneOnce(clock.nowMs())
        _restoredAcc.value = RestoredAcc(standby = seedStandby, fromSeed = true)
        // The seed had its chance to show the climate; if it didn't, the saved one shows now.
        val now = published()
        if (now != _state.value) _state.value = now
    }

    /** Stale detection and the call safety net. Public for tests. */
    suspend fun checkHealth(nowMs: Long) = lock.withLock {
        if (calls.expire(nowMs)) publishCalls()
        val last = _health.value.lastFrameAtMs
        if (last != null && nowMs - last > STALE_MS && _health.value.status == SourceHealth.Status.OK) {
            _health.update { it.copy(status = SourceHealth.Status.STALE, framesPerSecond = 0f) }
            if (reducer.setStale(true)) _state.value = published()
        }
    }

    /**
     * Processes one raw logcat line. Public for fixture tests. A malformed line is dropped on its own: it can never
     * end the collector (and with it every car value, key and call) for good.
     */
    suspend fun process(raw: String, live: Boolean, nowMs: Long) = lock.withLock {
        try {
            processLocked(raw, live, nowMs)
        } catch (e: RuntimeException) {
            val kind = e.javaClass.simpleName
            if (failuresLogged.size < MAX_FAILURES_LOGGED && failuresLogged.add(kind)) CarLog.w(TAG, "Dropped a log line: $kind")
        }
    }

    private fun processLocked(raw: String, live: Boolean, nowMs: Long) {
        restorePhoneOnce(nowMs)
        val line = LogLine.parse(raw) ?: return
        if (line.tag !in STOCK_TAGS) return
        // Any app can log with these tags; only the stock launcher's uid counts (I2). Rejections are diagnostics.
        if (!origin.accept(line)) return
        val handled = when (line.tag) {
            TAG_CANBOX -> handleFrame(line.message, live, nowMs)
            TAG_LISTEN, TAG_MAIN_SERVICE -> handleDecoded(line.message, live, nowMs)
            TAG_ENTERACC -> {
                // The stock recoverMedia (boot / wake): an action trigger, so live lines only. Not car data.
                val type = StockLogParser.musicType(line.message)
                if (type != null && live) _stockEvents.tryEmit(StockEvent.MediaRestore(type))
                false
            }
            TAG_BT -> {
                if (calls.apply(line.message, nowMs, live)) publishCalls()
                persistPhone(nowMs)
                false
            }
            else -> false
        }
        if (live && line.pid > 0 && line.tag != TAG_BT && _stockPid.value != line.pid) _stockPid.value = line.pid
        if (handled && live) {
            liveSeen = true
            touchHealth(nowMs)
        }
    }

    /**
     * Publishes the reducer's state after a line changed it ([changed]). Replayed lines are old: until the first live
     * line they show as the last known values, not as live (E6), and they never mark the source healthy (H1: the
     * stock-launcher watchdog relies on that to see a dead MainService right after our own restart).
     */
    private fun publishState(changed: Boolean, live: Boolean) {
        val staleChanged = !live && !liveSeen && reducer.setStale(true)
        if (changed) persistClimate()
        if (changed || staleChanged) _state.value = published(live)
    }

    /**
     * The reducer's state, with the climate saved before this process started while the car hasn't reported one yet
     * (B7: the CAN box sends 0x03 only on a change, so a restart while parked would otherwise show "—" until the panel
     * is used). Only once the seed is done or a live line arrived, so a climate replayed from the log seed wins over
     * the saved one, and the climate card never pops for the switch between them.
     */
    private fun published(live: Boolean = false): CarState {
        val s = reducer.current
        if (s.climate != null || !(seedDone || liveSeen || live)) return s
        val saved = loadSavedClimate() ?: return s
        if (!savedClimateShownLogged) {
            savedClimateShownLogged = true
            val ageMin = ((wallClock() - saved.savedAtMs) / 60_000L).coerceAtLeast(0L)
            CarLog.i(TAG, "Showing the saved climate state until the car reports one (saved $ageMin min ago)")
        }
        return s.copy(climate = saved.climate)
    }

    private fun loadSavedClimate(): SavedClimate? {
        if (!savedClimateLoaded) {
            savedClimateLoaded = true
            savedClimate = climateStore?.load()
            persistedClimate = savedClimate?.climate
        }
        return savedClimate
    }

    /** Saves the car's climate whenever it reports a different one (replayed or live: both are the car's report). */
    private fun persistClimate() {
        val store = climateStore ?: return
        val climate = reducer.current.climate ?: return
        loadSavedClimate()
        if (climate == persistedClimate) return
        persistedClimate = climate
        store.save(SavedClimate(climate, wallClock()))
    }

    private fun handleFrame(message: String, live: Boolean, nowMs: Long): Boolean {
        val start = message.indexOf("canboxParse:[")
        if (start < 0) return false
        val end = message.indexOf(']', start)
        if (end < 0) return false
        val hex = message.substring(start + 13, end)
        val update = CanFrameDecoder.decode(hex) ?: return true
        if (update is CanUpdate.Unknown) logUnknown(update)
        if (!live && !seedDone && update is CanUpdate.Base) seedStandby = !update.accOn
        publishState(reducer.applyRaw(update, nowMs), live)
        return true
    }

    private fun handleDecoded(message: String, live: Boolean, nowMs: Long): Boolean {
        val event = StockLogParser.parse(message) ?: return false
        when (event) {
            is StockLogEvent.Key -> if (live) {
                noteCallKey(event.key, nowMs)
                _input.tryEmit(InputEvent(event.key, event.state, nowMs, event.raw))
            }
            StockLogEvent.Wake, StockLogEvent.Standby -> {
                val standby = event == StockLogEvent.Standby
                // ACC off: the driver usually leaves with the phone. Never restore a phone from before it.
                if (standby) clearSavedPhone()
                when {
                    live -> {
                        if (standby) reducer.onStandby(nowMs) else reducer.onWake(nowMs)
                        _stockEvents.tryEmit(if (standby) StockEvent.Standby else StockEvent.Wake)
                    }
                    // The seed: the last ACC indicator wins, published when the seed is done.
                    !seedDone -> seedStandby = standby
                    // A logcat restart replayed it: state only (it may be seconds old).
                    else -> _restoredAcc.value = RestoredAcc(standby = standby, fromSeed = false)
                }
            }
            else -> {
                if (!live && !seedDone && event is StockLogEvent.BaseInfo) {
                    when (event.fields["iAccOpen"]) {
                        "true" -> seedStandby = false
                        "false" -> seedStandby = true
                    }
                }
                publishState(reducer.applyLog(event, nowMs), live)
            }
        }
        return true
    }

    /** Frames whose meaning on this car isn't verified: once per type, so they can be checked on the car. */
    private fun logUnknown(update: CanUpdate.Unknown) {
        if (unknownTypesLogged.size >= MAX_UNKNOWN_TYPES_LOGGED || !unknownTypesLogged.add(update.type)) return
        val note = if (update.type == 0x37) " (stock decodes it as sport/ESP panel info; unverified on this car)" else ""
        CarLog.i(TAG, String.format(java.util.Locale.ROOT, "Unknown CAN frame 0x%02x [%s]%s", update.type, update.hex.take(64), note))
    }

    /**
     * The wheel's Answer/Hang-up mean next/previous track only without a call (F1), so a call whose end line was
     * missed would silently disable them. Logged once, for the car stage (no call captures exist yet).
     */
    private fun noteCallKey(key: InputKey, nowMs: Long) {
        if (key != InputKey.PICK_UP && key != InputKey.HANG_UP) return
        if (!calls.state.isActive || nowMs - calls.lastBtLineAtMs <= BT_QUIET_MS || staleCallKeysLogged) return
        staleCallKeysLogged = true
        CarLog.w(TAG, "Wheel call key during a call with no BT log line for ${BT_QUIET_MS / 1000} s (call state may be stale)")
    }

    /**
     * Shows the phone saved before this process started if [PhoneStore.isTrusted] (same boot, confirmed live recently;
     * the record is gone after any disconnect or standby). Runs before the first line, so the seed can still clear it.
     */
    private fun restorePhoneOnce(nowMs: Long) {
        if (phoneRestored) return
        phoneRestored = true
        val store = phoneStore ?: return
        val saved = store.load() ?: return
        if (!PhoneStore.isTrusted(saved, bootId(), nowMs)) {
            store.clear()
            CarLog.i(TAG, "Saved phone connection not restored (other boot or too old)")
            return
        }
        persistedPhone = saved
        calls.restore(saved.name)
        publishCalls()
        CarLog.i(TAG, "Restored the phone connection from before the restart (confirmed ${(nowMs - saved.confirmedAtMs) / 60_000L} min ago)")
    }

    /**
     * Keeps [phoneStore] in step with the BT tracker: cleared as soon as no phone is connected (only a disconnect line
     * does that), written when a live line confirmed the connection (new name, or the time once per [PhoneStore.REFRESH_MS]).
     */
    private fun persistPhone(nowMs: Long) {
        val store = phoneStore ?: return
        val name = calls.connectedPhone
        if (name == null) {
            clearSavedPhone()
            return
        }
        val confirmations = calls.liveConfirmations
        if (confirmations == phoneConfirmations) return
        phoneConfirmations = confirmations
        val last = persistedPhone
        if (last != null && last.name == name && nowMs - last.confirmedAtMs in 0 until PhoneStore.REFRESH_MS) return
        val saved = SavedPhone(name, bootId(), nowMs)
        persistedPhone = saved
        store.save(saved)
    }

    private fun clearSavedPhone() {
        val store = phoneStore ?: return
        if (persistedPhone == null) return
        persistedPhone = null
        store.clear()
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
                    if (origin.degraded) "uid unchecked" else null,
                    origin.rejected.takeIf { n -> n > 0 }?.let { n -> "$n foreign lines dropped" },
                ).joinToString(" · "),
            )
        }
        if (reducer.setStale(false)) _state.value = published()
    }

    companion object {
        const val SOURCE_NAME = "logcat"
        private const val TAG = "CarLogPipeline"
        const val TAG_CANBOX = "driverlog_canbox"
        const val TAG_LISTEN = "listenlogread"
        const val TAG_MAIN_SERVICE = "com.touchus.benchilauncher.MainService"
        const val TAG_BT = "com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2"

        /** The stock MainService's ACC lines (`enterAcc`, `wakeUpFromAcc`, `recoverMedia`'s `musicType`). */
        const val TAG_ENTERACC = "ENTERACC"
        private val STOCK_TAGS = setOf(TAG_CANBOX, TAG_LISTEN, TAG_MAIN_SERVICE, TAG_BT, TAG_ENTERACC)
        private const val WATCHDOG_MS = 5_000L
        const val STALE_MS = 15_000L
        private const val MAX_UNKNOWN_TYPES_LOGGED = 16
        private const val MAX_FAILURES_LOGGED = 8
        private const val BT_QUIET_MS = 60_000L
    }
}

/**
 * ACC rebuilt from replayed log lines. [standby] null = nothing in the seed said (no stock lines, or no ACC
 * indicator). [fromSeed] = from the start-up seed (published once), else from a logcat restart's replayed gap.
 */
data class RestoredAcc(val standby: Boolean?, val fromSeed: Boolean)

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
