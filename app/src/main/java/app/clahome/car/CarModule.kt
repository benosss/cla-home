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
import app.clahome.core.DrivingStateProvider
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
            )
        }
    }

    fun carDataSource(graph: AppServices): CarDataSource = LogcatCarDataSource(pipeline(graph))

    fun inputSource(graph: AppServices): InputSource = LogcatInputSource(pipeline(graph))

    fun inputRouter(graph: AppServices): InputRouter = InputRouterImpl(graph)

    fun callSource(graph: AppServices): CallSource = LogcatCallSource(pipeline(graph), graph.env.context)

    fun drivingStateProvider(graph: AppServices): DrivingStateProvider = DrivingStateProviderImpl(graph)

    fun stockLauncher(graph: AppServices): StockLauncher = StockLauncherImpl(graph)

    fun stockEventSource(graph: AppServices): StockEventSource = StockEventSourceImpl()

    /** Called once per process from AppGraph.start(), off the main thread. */
    fun start(graph: AppServices) {
        val pipeline = pipeline(graph)
        pipeline.start()
        (graph.inputRouter as? InputRouterImpl)?.start()

        val events = graph.stockEvents as? StockEventSourceImpl
        if (events != null) {
            // ACC on/off is also in the log, which (unlike broadcasts) other apps can't spoof cheaply.
            graph.env.scope.launch { pipeline.stockEvents.collect(events::onTrusted) }
            registerStockReceiver(graph.env.context, events)
        }

        CarOverlayProducer(graph).start(graph.env.scope)
    }

    /**
     * Manifest receivers of a targetSdk >= 26 app miss these implicit broadcasts, so register at runtime too.
     * Exported because the senders are other apps; the input is untrusted and parsed by [StockEventSourceImpl].
     */
    private fun registerStockReceiver(context: Context, events: StockEventSourceImpl) {
        val filter = IntentFilter().apply {
            addAction(StockEvent.ACTION_WAKE)
            addAction(StockEvent.ACTION_STANDBY)
            addAction(StockEvent.ACTION_ZLINK)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = events.onBroadcast(intent)
        }
        // Process-lifetime registration on the application context: nothing to unregister.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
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

/**
 * MCU ACC on/off and ZLink status. [onBroadcast] input is UNTRUSTED (exported receiver): only known actions
 * and bounded string extras are read, and the effects are benign (pause/resume, status text).
 */
internal class StockEventSourceImpl : StockEventSource {
    private val _events = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<StockEvent> = _events.asSharedFlow()
    private val _status = MutableStateFlow(StockStatus())
    override val status: StateFlow<StockStatus> = _status.asStateFlow()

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
        _status.update {
            when (event) {
                StockEvent.Wake -> it.copy(standby = false)
                StockEvent.Standby -> it.copy(standby = true)
                is StockEvent.Zlink -> it.copy(zlinkStatus = event.status, zlinkPhoneMode = event.phoneMode)
            }
        }
        _events.tryEmit(event)
    }

    private fun String.isSafeToken() = all { it.isLetterOrDigit() || it == '_' || it == '-' }

    private companion object {
        const val MAX_EXTRA = 64
    }
}
