package app.clahome.system

import app.clahome.core.AppServices
import app.clahome.core.ConnectivityProvider
import app.clahome.core.HomeActivityDelegate
import app.clahome.core.NextTurnSource
import app.clahome.core.RelayStatus
import app.clahome.core.SendToCarRelay
import app.clahome.core.SharedRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import app.clahome.core.WazeHost
import app.clahome.core.WeatherProvider
import app.clahome.system.waze.WazeHostImpl

/** System area factory: connectivity, weather, the Waze host, next turn, the HomeActivity delegate. */
object SystemModule {

    fun connectivityProvider(graph: AppServices): ConnectivityProvider = ConnectivityProviderImpl(graph)

    fun weatherProvider(graph: AppServices): WeatherProvider = WeatherProviderImpl(graph)

    fun wazeHost(graph: AppServices): WazeHost = WazeHostImpl(graph)

    fun nextTurnSource(graph: AppServices): NextTurnSource = WazeNextTurnSource(graph)

    /** Waze "Send to CLA" relay (REQUIREMENTS C6). Placeholder until system/ implements it. */
    fun sendToCarRelay(graph: AppServices): SendToCarRelay = DisabledSendToCarRelay

    /** A new delegate per HomeActivity instance. */
    fun homeActivityDelegate(graph: AppServices): HomeActivityDelegate = HomeActivityDelegateImpl(graph)

    /** Called once per process from AppGraph.start(), off the main thread. */
    fun start(graph: AppServices) {
        (graph.weather as? WeatherProviderImpl)?.start()
        // Loads the Waze host's preferences here, off the main thread, before Home's first composition needs them.
        (graph.waze as? WazeHostImpl)?.warmUp()
        // Keeps the pipeline and the handoff triggers alive when Home is not in front.
        CarCoreService.start(graph.env.context)
    }
}

/** Relay placeholder: always DISABLED. Replaced by the real ntfy.sh implementation in system/. */
internal object DisabledSendToCarRelay : SendToCarRelay {
    override val status: StateFlow<RelayStatus> = MutableStateFlow(RelayStatus())
    override val lastRoute: StateFlow<SharedRoute?> = MutableStateFlow(null)
    override fun publishUrl(): String? = null
}
