@file:Suppress("UNUSED_PARAMETER") // Stub factories ignore the graph; remove with the stubs.

package app.clahome.system

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import app.clahome.core.AppServices
import app.clahome.core.ConnectivityProvider
import app.clahome.core.ConnectivityState
import app.clahome.core.HomeActivityDelegate
import app.clahome.core.NextTurn
import app.clahome.core.NextTurnSource
import app.clahome.core.Page
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeHost
import app.clahome.core.WazeStrategy
import app.clahome.core.WeatherProvider
import app.clahome.core.WeatherState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * System area factory (owner: system builder). Replace the stub internals with real implementations;
 * keep the function signatures, they are what AppGraph and HomeActivity call.
 */
object SystemModule {

    fun connectivityProvider(graph: AppServices): ConnectivityProvider = StubConnectivityProvider()

    fun weatherProvider(graph: AppServices): WeatherProvider = StubWeatherProvider()

    fun wazeHost(graph: AppServices): WazeHost = StubWazeHost()

    fun nextTurnSource(graph: AppServices): NextTurnSource = StubNextTurnSource()

    /** A new delegate per HomeActivity instance. */
    fun homeActivityDelegate(graph: AppServices): HomeActivityDelegate = StubHomeActivityDelegate(graph)

    /** Called once per process from AppGraph.start(), off the main thread. Start long-lived work here. */
    fun start(graph: AppServices) {}
}

private class StubConnectivityProvider : ConnectivityProvider {
    override val state: StateFlow<ConnectivityState> = MutableStateFlow(ConnectivityState())
}

private class StubWeatherProvider : WeatherProvider {
    override val state: StateFlow<WeatherState?> = MutableStateFlow(null)
    override fun refresh() {}
}

private class StubWazeHost : WazeHost {
    override val strategy: StateFlow<WazeStrategy> = MutableStateFlow(WazeStrategy.TILE)
    override val diagnostics: StateFlow<WazeDiagnostics> =
        MutableStateFlow(WazeDiagnostics(preferred = WazeStrategy.TILE, active = WazeStrategy.TILE))
    override fun setPreferredStrategy(strategy: WazeStrategy) {}
    override fun createPanelView(context: Context): View = FrameLayout(context)
    override fun setPanelBounds(rectPx: Rect?) {}
    override fun openFullScreen() {}
}

private class StubNextTurnSource : NextTurnSource {
    override val nextTurn: StateFlow<NextTurn?> = MutableStateFlow(null)
}

private class StubHomeActivityDelegate(private val graph: AppServices) : HomeActivityDelegate {
    override fun onNewIntent(activity: ComponentActivity, intent: Intent) {
        if (intent.hasCategory(Intent.CATEGORY_HOME)) graph.navigator.navigate(Page.HOME)
    }
}
