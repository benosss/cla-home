package app.clahome

import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.clahome.car.CarModule
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.CallState
import app.clahome.core.CallSource
import app.clahome.core.CarPlay
import app.clahome.core.CarDataSource
import app.clahome.core.ConnectivityProvider
import app.clahome.core.DataUsageProvider
import app.clahome.core.SendToCarRelay
import app.clahome.core.DrivingStateProvider
import app.clahome.core.InputRouter
import app.clahome.core.InputSource
import app.clahome.core.MediaRepository
import app.clahome.core.Navigator
import app.clahome.core.NextTurnSource
import app.clahome.core.OverlayEvent
import app.clahome.core.OverlayQueue
import app.clahome.core.SpotifyHandoff
import app.clahome.core.StockEventSource
import app.clahome.core.StockLauncher
import app.clahome.core.SystemControls
import app.clahome.core.UiAction
import app.clahome.core.VisualizerSource
import app.clahome.core.WazeHost
import app.clahome.core.WeatherProvider
import app.clahome.media.MediaModule
import app.clahome.media.picks.MusicPicks
import app.clahome.system.SystemModule
import app.clahome.system.carplay.CarPlayModule
import app.clahome.ui.UiModule
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manual DI. Integrator-owned: builders change only their own `<Area>Module` file.
 * Every service is created lazily through its area's factory object.
 */
class AppGraph(context: Context) : AppServices {

    override val env: AppEnvironment = AppEnvironment(
        context = context.applicationContext,
        scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
                Log.e(TAG, "Uncaught error in app scope", e)
            },
        ),
    )

    // core
    override val overlays: OverlayQueue by lazy { OverlayQueue(env.scope, env.clock) }

    private val homeVisibleState = MutableStateFlow(false)
    override val homeVisible: StateFlow<Boolean> = homeVisibleState.asStateFlow()

    /** Added to HomeActivity's lifecycle: visible between onStart and onStop. */
    val homeVisibilityObserver: LifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            homeVisibleState.value = true
        }

        override fun onStop(owner: LifecycleOwner) {
            homeVisibleState.value = false
        }
    }

    // car/
    override val carData: CarDataSource by lazy { CarModule.carDataSource(this) }
    override val input: InputSource by lazy { CarModule.inputSource(this) }
    override val inputRouter: InputRouter by lazy { CarModule.inputRouter(this) }
    override val calls: CallSource by lazy { CarModule.callSource(this) }
    override val driving: DrivingStateProvider by lazy { CarModule.drivingStateProvider(this) }
    override val stockLauncher: StockLauncher by lazy { CarModule.stockLauncher(this) }
    override val stockEvents: StockEventSource by lazy { CarModule.stockEventSource(this) }

    // media/
    override val media: MediaRepository by lazy { MediaModule.mediaRepository(this) }
    override val visualizer: VisualizerSource by lazy { MediaModule.visualizerSource(this) }
    override val spotify: SpotifyHandoff by lazy { MediaModule.spotifyHandoff(this) }
    override val musicPicks: MusicPicks by lazy { MediaModule.musicPicks(this) }

    // system/
    override val connectivity: ConnectivityProvider by lazy { SystemModule.connectivityProvider(this) }
    override val weather: WeatherProvider by lazy { SystemModule.weatherProvider(this) }
    override val waze: WazeHost by lazy { SystemModule.wazeHost(this) }
    override val nextTurn: NextTurnSource by lazy { SystemModule.nextTurnSource(this) }
    override val sendToCar: SendToCarRelay by lazy { SystemModule.sendToCarRelay(this) }
    override val systemControls: SystemControls by lazy { SystemModule.systemControls(this) }
    override val dataUsage: DataUsageProvider by lazy { SystemModule.dataUsageProvider(this) }
    override val carPlay: CarPlay by lazy { CarPlayModule.carPlay(this) }

    // ui/
    override val navigator: Navigator by lazy { UiModule.navigator(this) }

    private val started = AtomicBoolean(false)

    /**
     * Starts the always-on wiring. Idempotent; called by HomeActivity and CarCoreService, whichever
     * comes first. Not called by tests that only build the graph.
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        val scope = env.scope

        // Overlays are hidden while the reverse camera or the original car screen covers Android.
        scope.launch {
            carData.state
                .map { it.reverseActive || it.originalScreenActive }
                .distinctUntilChanged()
                .collect { overlays.setSuppressed(it) }
        }

        scope.launch {
            calls.state.collect { call ->
                if (call is CallState.Idle) {
                    overlays.resolve(OverlayEvent.Call.KEY)
                } else {
                    overlays.post(OverlayEvent.Call(call))
                }
            }
        }

        // Track keys must work even when Home isn't in front (e.g. Waze full screen).
        scope.launch {
            inputRouter.actions.collect { action ->
                when (action) {
                    UiAction.NextTrack -> media.next()
                    UiAction.PrevTrack -> media.previous()
                    UiAction.PlayPause -> media.playPause()
                    else -> Unit // Navigation actions are handled by the UI while it is visible.
                }
            }
        }

        // Off the main thread: module start hooks may construct services.
        scope.launch {
            CarModule.start(this@AppGraph)
            MediaModule.start(this@AppGraph)
            SystemModule.start(this@AppGraph)
            CarPlayModule.start(this@AppGraph)
        }
    }

    private companion object {
        const val TAG = "AppGraph"
    }
}
