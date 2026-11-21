package app.clahome.system

import app.clahome.core.AppServices
import app.clahome.core.ConnectivityProvider
import app.clahome.core.DataUsageProvider
import app.clahome.core.HomeActivityDelegate
import app.clahome.core.NextTurnSource
import app.clahome.core.SendToCarRelay
import app.clahome.core.SystemControls
import app.clahome.core.WazeHost
import app.clahome.core.WeatherProvider
import app.clahome.system.sendtocar.NtfySendToCarRelay
import app.clahome.system.waze.WazeHostImpl

/**
 * System area factory: connectivity, weather, the Waze host, next turn, the Send-to-CLA relay, system controls,
 * SIM data usage and the HomeActivity delegate.
 */
object SystemModule {

    fun connectivityProvider(graph: AppServices): ConnectivityProvider = ConnectivityProviderImpl(graph)

    fun weatherProvider(graph: AppServices): WeatherProvider = WeatherProviderImpl(graph)

    fun wazeHost(graph: AppServices): WazeHost = WazeHostImpl(graph)

    fun nextTurnSource(graph: AppServices): NextTurnSource = WazeNextTurnSource(graph)

    /**
     * Waze "Send to CLA" over ntfy.sh (REQUIREMENTS C6). DISABLED until deploy/provision-ntfy.sh has put a valid topic
     * into the app's device-protected storage (read at runtime, never in the APK).
     */
    fun sendToCarRelay(graph: AppServices): SendToCarRelay = NtfySendToCarRelay(graph)

    /** Stock screens in front of our HOME, screen off, CarPlay (B12, B13, B14, B15). */
    fun systemControls(graph: AppServices): SystemControls = SystemControlsImpl(graph)

    /** SIM data used this month (H9). */
    fun dataUsageProvider(graph: AppServices): DataUsageProvider = DataUsageProviderImpl(graph)

    /** A new delegate per HomeActivity instance. */
    fun homeActivityDelegate(graph: AppServices): HomeActivityDelegate = HomeActivityDelegateImpl(graph)

    /** Called once per process from AppGraph.start(), off the main thread. */
    fun start(graph: AppServices) {
        (graph.weather as? WeatherProviderImpl)?.start()
        // Loads the Waze host's preferences here, off the main thread, before Home's first composition needs them.
        (graph.waze as? WazeHostImpl)?.warmUp()
        (graph.systemControls as? SystemControlsImpl)?.start()
        (graph.sendToCar as? NtfySendToCarRelay)?.start()
        // Keeps the pipeline and the handoff triggers alive when Home is not in front.
        CarCoreService.start(graph.env.context)
    }
}
