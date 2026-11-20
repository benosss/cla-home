@file:Suppress("UNUSED_PARAMETER") // Stub factories ignore the graph; remove with the stubs.

package app.clahome.car

import android.content.Intent
import app.clahome.core.AppServices
import app.clahome.core.CallLogEntry
import app.clahome.core.CallSource
import app.clahome.core.CallState
import app.clahome.core.CarDataSource
import app.clahome.core.CarState
import app.clahome.core.DrivingState
import app.clahome.core.DrivingStateProvider
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputRouter
import app.clahome.core.InputSource
import app.clahome.core.SourceHealth
import app.clahome.core.SpeedSource
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import app.clahome.core.StockStatus
import app.clahome.core.UiAction
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * Car area factory (owner: car builder). Replace the stub internals with real implementations;
 * keep the function signatures, they are what AppGraph calls.
 */
object CarModule {

    fun carDataSource(graph: AppServices): CarDataSource = StubCarDataSource()

    fun inputSource(graph: AppServices): InputSource = StubInputSource()

    fun inputRouter(graph: AppServices): InputRouter = StubInputRouter(graph)

    fun callSource(graph: AppServices): CallSource = StubCallSource()

    fun drivingStateProvider(graph: AppServices): DrivingStateProvider = StubDrivingStateProvider(graph)

    fun stockLauncher(graph: AppServices): StockLauncher = StubStockLauncher()

    fun stockEventSource(graph: AppServices): StockEventSource = StubStockEventSource()

    /** Called once per process from AppGraph.start(), off the main thread. Start long-lived work here. */
    fun start(graph: AppServices) {}
}

private class StubCarDataSource : CarDataSource {
    override val state: StateFlow<CarState> = MutableStateFlow(CarState())
    override val health: StateFlow<SourceHealth> = MutableStateFlow(SourceHealth(source = "stub"))
}

private class StubInputSource : InputSource {
    override val events: SharedFlow<InputEvent> = MutableSharedFlow()
}

private class StubInputRouter(graph: AppServices) : InputRouter {
    override val actions: SharedFlow<UiAction> = MutableSharedFlow()
    override val context: StateFlow<InputContext> =
        combine(graph.navigator.page, graph.calls.state, graph.homeVisible) { page, call, visible ->
            InputContext(page = page, callActive = call.isActive, homeVisible = visible)
        }.stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), InputContext())
}

private class StubCallSource : CallSource {
    override val state: StateFlow<CallState> = MutableStateFlow(CallState.Idle)
    override val recent: StateFlow<List<CallLogEntry>> = MutableStateFlow(emptyList())
    override val connectedPhone: StateFlow<String?> = MutableStateFlow(null)
    override fun answer() {}
    override fun hangUp() {}
}

private class StubDrivingStateProvider(graph: AppServices) : DrivingStateProvider {
    override val state: StateFlow<DrivingState> = graph.carData.state
        .map { car ->
            val speed = car.speedKmh ?: 0
            DrivingState(
                speedKmh = speed,
                moving = speed > DrivingState.MOVING_THRESHOLD_KMH,
                night = car.lights.low,
                speedSource = if (car.speedKmh != null) SpeedSource.CAN else SpeedSource.NONE,
            )
        }
        .stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), DrivingState())
}

private class StubStockLauncher : StockLauncher {
    override fun changeMenu(menu: StockMenu) {}
    override fun ensureRunning() {}
}

private class StubStockEventSource : StockEventSource {
    private val _events = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8)
    override val events: SharedFlow<StockEvent> = _events.asSharedFlow()
    private val _status = MutableStateFlow(StockStatus())
    override val status: StateFlow<StockStatus> = _status.asStateFlow()

    override fun onBroadcast(intent: Intent) {
        val event = when (intent.action) {
            StockEvent.ACTION_WAKE -> StockEvent.Wake
            StockEvent.ACTION_STANDBY -> StockEvent.Standby
            StockEvent.ACTION_ZLINK -> {
                val status = intent.getStringExtra("status")?.take(64) ?: return
                StockEvent.Zlink(status, intent.getStringExtra("phoneMode")?.take(64))
            }
            else -> return
        }
        _status.update {
            when (event) {
                StockEvent.Wake -> it.copy(standby = false)
                StockEvent.Standby -> it.copy(standby = true)
                is StockEvent.Zlink -> it.copy(zlinkStatus = event.status, zlinkPhoneMode = event.phoneMode)
            }
        }
        _events.tryEmit(event)
    }
}
