package app.clahome.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import app.clahome.car.logcat.LogcatReader
import app.clahome.core.AppServices
import app.clahome.core.CallLogEntry
import app.clahome.core.CallSource
import app.clahome.core.CallState
import app.clahome.core.CarDataSource
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.DrivingStateProvider
import app.clahome.core.Gear
import app.clahome.core.InputEvent
import app.clahome.core.InputRouter
import app.clahome.core.InputSource
import app.clahome.core.SourceHealth
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.StockLauncher
import app.clahome.core.StockStatus
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.WeakHashMap

/**
 * Car area factory. One [CarLogPipeline] per graph backs the car data, input and call contracts.
 */
object CarModule {

    private val pipelines = WeakHashMap<AppServices, CarLogPipeline>()

    private fun pipeline(graph: AppServices): CarLogPipeline = synchronized(pipelines) {
        pipelines.getOrPut(graph) {
            CarLogPipeline(
                scope = graph.env.scope,
                dispatcher = graph.env.dispatchers.default,
                clock = graph.env.clock,
                source = LogcatReader(graph.env.dispatchers.io),
                // B7: the last climate the car reported, shown after a restart until it reports again.
                climateStore = DeviceClimateStore(graph.env.context),
                // The connected phone (stock BT), restored after our own restart while still trusted (PhoneStore).
                phoneStore = DevicePhoneStore(graph.env.context),
            )
        }
    }

    /**
     * The logcat source. A second source (the data bridge, REQUIREMENTS E5) plugs in here:
     * `FallbackCarDataSource(graph.env.scope, listOf(logcat, bridge))`.
     */
    fun carDataSource(graph: AppServices): CarDataSource = LogcatCarDataSource(pipeline(graph))

    fun inputSource(graph: AppServices): InputSource = LogcatInputSource(pipeline(graph))

    fun inputRouter(graph: AppServices): InputRouter = InputRouterImpl(graph)

    fun callSource(graph: AppServices): CallSource = LogcatCallSource(pipeline(graph), graph.env.context)

    fun drivingStateProvider(graph: AppServices): DrivingStateProvider = DrivingStateProviderImpl(graph)

    /**
     * The HomeActivity delegate ignores the KEYCODE_HOME the stock launcher injects while
     * [app.clahome.core.StockHooks.isInjectedHomeExpected] (G4). A deliberate Home (rail tap, knob star, knob Back)
     * inside that window is the driver's and is never undone.
     */
    fun stockLauncher(graph: AppServices): StockLauncher = StockLauncherImpl(
        scope = graph.env.scope,
        clock = graph.env.clock,
        health = { graph.carData.health },
        stockPid = { pipeline(graph).stockPid },
        actions = AndroidStockActions(graph.env.context),
        // Starting the stock Launcher covers whatever is in front: only over our own Home, and only when parked.
        mayInterrupt = { graph.homeVisible.value && !graph.driving.state.value.moving },
    )

    fun stockEventSource(graph: AppServices): StockEventSource =
        StockEventSourceImpl(graph.env.clock, DeviceAccStore(graph.env.context))

    /** Called once per process from AppGraph.start(), off the main thread. */
    fun start(graph: AppServices) {
        val pipeline = pipeline(graph)
        pipeline.start()
        (graph.inputRouter as? InputRouterImpl)?.start()

        val events = graph.stockEvents as? StockEventSourceImpl
        if (events != null) {
            // The ACC state saved earlier in this boot, then the one the log seed shows (which wins): after the stock
            // launcher force-stops us at ACC off, the restarted process must know it is in standby (H2).
            events.loadSaved()
            graph.env.scope.launch { pipeline.restoredAcc.collect { it?.let(events::onRestored) } }
            // ACC on/off is also in the log; only the stock launcher's uid is accepted there (LogOriginFilter).
            graph.env.scope.launch { pipeline.stockEvents.collect(events::onTrusted) }
            registerStockReceivers(graph.env.context, events)
        }

        (graph.stockLauncher as? StockLauncherImpl)?.let { watchStockLayers(graph, it) }
        CarOverlayProducer(graph).start(graph.env.scope)
    }

    /** Keeps the stock launcher's view of the screen in step with the car (360° view, ACC). */
    private fun watchStockLayers(graph: AppServices, stock: StockLauncherImpl) {
        val scope = graph.env.scope
        scope.launch {
            graph.stockEvents.events.collect {
                when (it) {
                    StockEvent.Wake -> stock.onWake()
                    StockEvent.Standby -> stock.onStandby()
                    is StockEvent.Zlink, is StockEvent.MediaRestore -> Unit
                }
            }
        }
        // A camera layer going away (back to Android) means the 360° view we opened is closed.
        scope.launch {
            graph.carData.state.map { it.reverseActive }.distinctUntilChanged().collect { covered ->
                if (!covered) stock.onCameraClosed()
            }
        }
        // Never leave a 360° view we opened up once the car is really driving (it hides the map).
        scope.launch {
            combine(graph.carData.state, graph.driving.state) { car, driving ->
                driving.speedKmh > CarRules.CAMERA_AUTO_CLOSE_KMH && car.gear != Gear.R
            }.collect { fast ->
                // Checked on every update (a few per second at most), so a view opened at speed closes too.
                if (fast && stock.cameraViewOpen) {
                    stock.onCameraClosed()
                    stock.close360()
                }
            }
        }
    }

    /**
     * Manifest receivers of a targetSdk >= 26 app miss these implicit broadcasts, so register at runtime too.
     * The MCU actions require [StockEvent.MCU_SENDER_PERMISSION] from the sender (I2): only the stock launcher (system
     * uid) can send them. ZLink is a normal app, so its status is accepted from anyone; its effects are rate limited
     * ([app.clahome.system.SystemControlsImpl]).
     */
    private fun registerStockReceivers(context: Context, events: StockEventSourceImpl) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = events.onBroadcast(intent)
        }
        val mcu = IntentFilter().apply {
            addAction(StockEvent.ACTION_WAKE)
            addAction(StockEvent.ACTION_STANDBY)
        }
        // Process-lifetime registrations on the application context: nothing to unregister.
        ContextCompat.registerReceiver(context, receiver, mcu, StockEvent.MCU_SENDER_PERMISSION, null, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(context, receiver, IntentFilter(StockEvent.ACTION_ZLINK), ContextCompat.RECEIVER_EXPORTED)
    }
}

private class LogcatCarDataSource(pipeline: CarLogPipeline) : CarDataSource {
    override val state: StateFlow<CarState> = pipeline.state
    override val health: StateFlow<SourceHealth> = pipeline.health
}

private class LogcatInputSource(pipeline: CarLogPipeline) : InputSource {
    override val events: SharedFlow<InputEvent> = pipeline.input
}

/**
 * Calls decoded from the BT module log. Answer/hang-up go to the stock BluetoothService
 * (see [StockBroadcasts.answerOrHangUp]); the wheel keys keep working through the stock launcher.
 */
private class LogcatCallSource(pipeline: CarLogPipeline, private val context: Context) : CallSource {
    override val state: StateFlow<CallState> = pipeline.callState
    override val recent: StateFlow<List<CallLogEntry>> = pipeline.recentCalls
    override val connectedPhone: StateFlow<String?> = pipeline.connectedPhone

    override fun answer() = StockBroadcasts.answerOrHangUp(context, answer = true)

    override fun hangUp() = StockBroadcasts.answerOrHangUp(context, answer = false)
}

/** The last ACC state, kept for the rest of this boot (device-protected storage, so it works before unlock). */
internal interface AccStore {
    /** The standby flag saved earlier in this boot, or null. */
    fun load(): Boolean?

    fun save(standby: Boolean)
}

internal class DeviceAccStore(context: Context) : AccStore {
    private val prefs by lazy {
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    override fun load(): Boolean? = runCatching {
        if (prefs.getString(KEY_BOOT_ID, null) == BootId.current && prefs.contains(KEY_STANDBY)) prefs.getBoolean(KEY_STANDBY, false) else null
    }.getOrNull()

    // commit(): the stock launcher force-stops us right after ACC off, an async write could be lost.
    override fun save(standby: Boolean) {
        runCatching { prefs.edit().putString(KEY_BOOT_ID, BootId.current).putBoolean(KEY_STANDBY, standby).commit() }
    }

    private companion object {
        const val PREFS = "car_acc"
        const val KEY_BOOT_ID = "boot_id"
        const val KEY_STANDBY = "standby"
    }
}

/**
 * MCU ACC on/off and ZLink status. [onBroadcast] input is UNTRUSTED for ZLink (any app can send it): only known
 * actions and bounded string extras are read. The MCU actions reach us only from senders holding
 * [StockEvent.MCU_SENDER_PERMISSION] (the stock launcher).
 *
 * ACC arrives twice (the broadcast and the stock launcher's log line): a repeat of the same ACC event
 * within [ACC_REPEAT_MS] updates nothing and isn't re-emitted.
 *
 * After a process start the standby flag is rebuilt, without emitting events, from [AccStore] (this boot) and then
 * from the log seed ([onRestored]); a live event always wins over both.
 */
internal class StockEventSourceImpl(
    private val clock: Clock = Clock { System.nanoTime() / 1_000_000L },
    private val store: AccStore? = null,
) : StockEventSource {
    private val _events = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<StockEvent> = _events.asSharedFlow()
    private val _status = MutableStateFlow(StockStatus())
    override val status: StateFlow<StockStatus> = _status.asStateFlow()

    private val lock = Any()
    private var lastAcc: StockEvent? = null
    private var lastAccAtMs = 0L
    private var liveAccSeen = false

    override fun onBroadcast(intent: Intent) {
        val event = try {
            when (intent.action) {
                StockEvent.ACTION_WAKE -> StockEvent.Wake
                StockEvent.ACTION_STANDBY -> StockEvent.Standby
                StockEvent.ACTION_ZLINK -> {
                    val status = intent.getStringExtra("status")?.take(MAX_EXTRA)?.takeIf { it.isSafeToken() } ?: return
                    StockEvent.Zlink(status, intent.getStringExtra("phoneMode")?.take(MAX_EXTRA)?.takeIf { it.isSafeToken() })
                }
                else -> return
            }
        } catch (_: RuntimeException) {
            return // Malformed extras (e.g. unparcelable) from a spoofing app.
        }
        onTrusted(event)
    }

    fun onTrusted(event: StockEvent) {
        if (event is StockEvent.Wake || event is StockEvent.Standby) {
            synchronized(lock) {
                val now = clock.nowMs()
                liveAccSeen = true
                if (event == lastAcc && now - lastAccAtMs < ACC_REPEAT_MS) return
                lastAcc = event
                lastAccAtMs = now
            }
            store?.save(event == StockEvent.Standby)
        }
        _status.update {
            when (event) {
                StockEvent.Wake -> it.copy(standby = false, restored = true)
                StockEvent.Standby -> it.copy(standby = true, restored = true)
                is StockEvent.Zlink -> it.copy(zlinkStatus = event.status, zlinkPhoneMode = event.phoneMode)
                is StockEvent.MediaRestore -> it
            }
        }
        _events.tryEmit(event)
    }

    /**
     * Applies the standby flag saved earlier in this boot, unless a live event already set it, and records it as
     * [app.clahome.core.StockStatus.standbyBeforeStart] either way. Off the main thread; called once per process,
     * before the log seed is applied (which saves over it).
     */
    fun loadSaved() {
        val saved = store?.load() ?: return
        synchronized(lock) {
            if (liveAccSeen) {
                _status.update { it.copy(standbyBeforeStart = saved) }
                return
            }
            _status.update { if (it.restored) it.copy(standbyBeforeStart = saved) else it.copy(standby = saved, standbyBeforeStart = saved) }
        }
    }

    /**
     * ACC rebuilt from replayed log lines ([RestoredAcc]): sets the flag (state only, no event) unless a live event
     * already did. The seed always marks the status [StockStatus.restored], even when it said nothing about ACC.
     */
    fun onRestored(acc: RestoredAcc) {
        synchronized(lock) {
            if (liveAccSeen && acc.fromSeed) {
                _status.update { it.copy(restored = true) }
                return
            }
            val standby = acc.standby
            _status.update { if (standby == null) it.copy(restored = true) else it.copy(standby = standby, restored = true) }
        }
        acc.standby?.let { store?.save(it) }
    }

    private fun String.isSafeToken() = isNotEmpty() && all { it.isLetterOrDigit() || it == '_' || it == '-' }

    companion object {
        private const val MAX_EXTRA = 64
        const val ACC_REPEAT_MS = 5_000L
    }
}
