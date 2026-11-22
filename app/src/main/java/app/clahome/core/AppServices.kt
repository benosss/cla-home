package app.clahome.core

import app.clahome.media.picks.MusicPicks
import kotlinx.coroutines.flow.StateFlow

/**
 * Everything the app shares, built lazily by `app.clahome.AppGraph` through the per-area factory objects
 * (`CarModule`, `MediaModule`, `SystemModule`, `UiModule`).
 *
 * Module factories receive this interface, so any implementation can depend on any other contract
 * without touching integrator code. Instances are created on first access: a constructor must not
 * read another contract that (directly or indirectly) reads it back, or lazy init will recurse.
 * Constructors must also be cheap and side-effect free; start work in `<Area>Module.start` or lazily
 * when a flow gains subscribers.
 */
interface AppServices {
    val env: AppEnvironment

    // core (integrator)
    val overlays: OverlayQueue

    /** True while HomeActivity is started (visible). Pause animation, the visualiser and polling when false. */
    val homeVisible: StateFlow<Boolean>

    // car/
    val carData: CarDataSource
    val input: InputSource
    val inputRouter: InputRouter
    val calls: CallSource
    val driving: DrivingStateProvider
    val stockLauncher: StockLauncher
    val stockEvents: StockEventSource

    // media/
    val media: MediaRepository
    val visualizer: VisualizerSource
    val spotify: SpotifyHandoff

    /**
     * The Home music card's lists (Up next, Recent, Playlists) and play-on-the-car (media/picks). AppGraph overrides it
     * with the media/picks implementation; null (the default, for fakes) shows the card without its chips.
     */
    val musicPicks: MusicPicks? get() = null

    // system/
    val connectivity: ConnectivityProvider
    val weather: WeatherProvider
    val waze: WazeHost
    val nextTurn: NextTurnSource
    val sendToCar: SendToCarRelay

    /** Stock screens in front of our HOME, screen off, CarPlay. Defaults to inert for fakes; AppGraph overrides. */
    val systemControls: SystemControls get() = SystemControls.None

    /** SIM data used this month (H9). Defaults to unavailable for fakes; AppGraph overrides. */
    val dataUsage: DataUsageProvider get() = DataUsageProvider.Unavailable

    /** CarPlay on demand: ZLink unhidden on a tap, hidden again at standby/boot (B12). Inert for fakes; AppGraph overrides. */
    val carPlay: CarPlay get() = CarPlay.None

    // ui/
    val navigator: Navigator
}
