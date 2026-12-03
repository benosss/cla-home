package app.clahome.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.asImageBitmap
import app.clahome.core.RelayState
import kotlinx.coroutines.flow.StateFlow
import app.clahome.core.QuickToggles
import app.clahome.core.QuickToggleState
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleAction
import app.clahome.core.QuickControlsState
import app.clahome.core.RelayStatus
import app.clahome.core.SendToCarRelay
import app.clahome.core.SharedRoute
import app.clahome.core.AppDispatchers
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.CallLogEntry
import app.clahome.core.CallSource
import app.clahome.core.CallState
import app.clahome.core.CarPlay
import app.clahome.core.CarPlayState
import app.clahome.core.CarDataSource
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.ConnectivityProvider
import app.clahome.core.ConnectDevice
import app.clahome.core.ConnectivityState
import app.clahome.core.DataUsage
import app.clahome.core.DataUsageProvider
import app.clahome.core.DrivingState
import app.clahome.core.DrivingStateProvider
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputRouter
import app.clahome.core.InputSource
import app.clahome.core.MediaRepository
import app.clahome.core.MediaState
import app.clahome.core.QueueItem
import app.clahome.core.NextTurn
import app.clahome.core.NextTurnSource
import app.clahome.core.OverlayQueue
import app.clahome.core.Samples
import app.clahome.core.SourceHealth
import app.clahome.core.SpotifyAccount
import app.clahome.core.SpotifyHandoff
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import app.clahome.core.StockStatus
import app.clahome.core.SystemControls
import app.clahome.core.UiAction
import app.clahome.core.VisualizerMode
import app.clahome.core.VisualizerSource
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeHost
import app.clahome.core.WazeStrategy
import app.clahome.core.WeatherProvider
import app.clahome.core.WeatherState
import app.clahome.media.picks.MusicPicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.sin

/** A graph of fixed sample states for screenshot tests: no logcat, no binder, no network. */
internal class FakeServices(context: Context) : AppServices {
    val now = 100_000L
    // IO runs inline so screenshots don't race background loads (e.g. the Apps list).
    override val env = AppEnvironment(
        context = context.applicationContext,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        clock = Clock { now },
        dispatchers = AppDispatchers(main = Dispatchers.Main.immediate, default = Dispatchers.Unconfined, io = Dispatchers.Unconfined),
    )

    /** Every stock-launcher command the UI sent, in order. */
    val stockCommands = mutableListOf<StockMenu>()

    /** Every panel rect the UI reported to the Waze host (null = panel not on screen). */
    val wazeBounds = mutableListOf<Rect?>()

    /** The Waze panel view handed to the UI, and its colour (tests make it loud to spot leaks). */
    var wazeView: View? = null
    var wazeColor: Int = 0xFF2B3440.toInt()
    var wazeFullScreen = 0
    var answered = 0
    var hungUp = 0
    val mediaCommands = mutableListOf<String>()
    override val overlays = OverlayQueue(env.scope, env.clock)
    override val homeVisible = MutableStateFlow(true)

    val car = MutableStateFlow(Samples.carParked)
    val drivingState = MutableStateFlow(DrivingState(speedKmh = 0, moving = false, night = false, speedSource = app.clahome.core.SpeedSource.CAN))
    val mediaState = MutableStateFlow<MediaState?>(Samples.media.copy(art = sampleArt(), positionUpdatedAtMs = now))
    val call = MutableStateFlow<CallState>(CallState.Idle)
    val recentCalls = MutableStateFlow(
        listOf(
            CallLogEntry("Alex Morgan", "+44 7700 900123", CallLogEntry.Direction.INCOMING, 1795190000000L),
            CallLogEntry(null, "+44 20 7946 0958", CallLogEntry.Direction.MISSED, 1795180000000L),
            CallLogEntry("Mum", "+44 7700 900456", CallLogEntry.Direction.OUTGOING, 1795170000000L),
        ),
    )
    val turn = MutableStateFlow<NextTurn?>(null)

    override val carData = object : CarDataSource {
        override val state = car
        override val health = MutableStateFlow(SourceHealth("logcat", SourceHealth.Status.OK, lastFrameAtMs = now - 1_000, detail = "CAN box sample"))
    }
    override val input = object : InputSource {
        override val events = MutableSharedFlow<InputEvent>()
    }
    val uiActions = MutableSharedFlow<UiAction>(extraBufferCapacity = 16)
    override val inputRouter = object : InputRouter {
        override val actions = uiActions
        override val context = MutableStateFlow(InputContext())
    }
    override val calls = object : CallSource {
        override val state = call
        override val recent = recentCalls
        override val connectedPhone = MutableStateFlow<String?>("iPhone")
        override fun answer() {
            answered++
        }
        override fun hangUp() {
            hungUp++
        }
    }
    override val driving = object : DrivingStateProvider {
        override val state = drivingState
    }
    override val stockLauncher = object : StockLauncher {
        override fun changeMenu(menu: StockMenu) {
            stockCommands += menu
        }
        override fun ensureRunning() = Unit
    }
    override val stockEvents = object : StockEventSource {
        override val events = MutableSharedFlow<StockEvent>()
        override val status = MutableStateFlow(StockStatus())
        override fun onBroadcast(intent: Intent) = Unit
    }
    override val media = object : MediaRepository {
        override val state = mediaState
        override fun next() {
            mediaCommands += "next"
        }
        override fun previous() {
            mediaCommands += "previous"
        }
        override fun playPause() {
            mediaCommands += "playPause"
        }
        override fun seekTo(positionMs: Long) {
            mediaCommands += "seek:$positionMs"
        }
        override fun openApp(packageName: String) {
            mediaCommands += "open:$packageName"
        }
        override fun skipToQueueItem(item: QueueItem) {
            mediaCommands += "skipTo:${item.id}"
        }
    }
    // A plausible spectrum: strong lows, a mid bump, falling highs (the screenshot shows real-looking bars).
    val levelsState = MutableStateFlow(FloatArray(VisualizerSource.BANDS) { i -> sampleLevel(i) })
    override val visualizer = object : VisualizerSource {
        override val levels = levelsState
        override val mode = MutableStateFlow(VisualizerMode.REAL)
        override fun start() = Unit
        override fun stop() = Unit
    }
    /** The account's Spotify Connect devices for the picker; [pinnedDevices] records every pin (null = automatic). */
    var connectDevices = listOf(
        ConnectDevice("dev-car", "CLA 180", "Automobile", isActive = false, isThisUnit = true, isPinned = false),
        ConnectDevice("dev-phone", "iPhone", "Smartphone", isActive = true, isThisUnit = false, isPinned = false),
        ConnectDevice("dev-mac", "MacBook Air", "Computer", isActive = false, isThisUnit = false, isPinned = false),
    )
    val pinnedDevices = mutableListOf<String?>()
    /** The music card's lists (round 3), with the spec's fictional data. */
    val picks = FakeMusicPicks()
    override val musicPicks: MusicPicks get() = picks

    override val spotify = object : SpotifyHandoff {
        override val status = MutableStateFlow<HandoffStatus>(HandoffStatus.Transferred("8227L", now - 60_000))
        override val isSignedIn = MutableStateFlow(true)
        override val isConfigured = true
        override fun trigger(reason: HandoffReason) = Unit
        override fun signInIntent(context: Context) = Intent()
        override fun signOut() = Unit
        override suspend fun connectDevices(): List<ConnectDevice> = this@FakeServices.connectDevices
        override fun pinDevice(deviceId: String?) {
            pinnedDevices += deviceId
        }
        override val accounts = MutableStateFlow<List<SpotifyAccount>>(emptyList())
        override fun linkPhone(accountId: String, phone: String) {
            linkedPhones += accountId to phone
        }
    }
    val linkedPhones = mutableListOf<Pair<String, String>>()
    override val connectivity = object : ConnectivityProvider {
        override val state = MutableStateFlow(Samples.connectivity)
    }
    override val weather = object : WeatherProvider {
        override val state = MutableStateFlow<WeatherState?>(Samples.weather)
        override fun refresh() = Unit
    }
    override val waze = object : WazeHost {
        override val strategy = MutableStateFlow(WazeStrategy.ACTIVITY_VIEW)
        override val diagnostics = MutableStateFlow(WazeDiagnostics(active = WazeStrategy.ACTIVITY_VIEW, log = listOf("ACTIVITY_VIEW is working")))
        override fun setPreferredStrategy(strategy: WazeStrategy) = Unit
        override fun setPanelBounds(rectPx: Rect?) {
            wazeBounds += rectPx?.let(::Rect)
        }
        override fun openFullScreen() {
            wazeFullScreen++
        }

        // Stands in for the embedded Waze surface.
        override fun createPanelView(context: Context): View = FrameLayout(context).also { wazeView = it }.apply {
            setBackgroundColor(wazeColor)
            addView(
                TextView(context).apply {
                    text = "Waze (embedded)"
                    setTextColor(0x99FFFFFF.toInt())
                    textSize = 22f
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        }
    }
    override val nextTurn = object : NextTurnSource {
        override val nextTurn = turn
    }
    val relayStatus = MutableStateFlow(RelayStatus(RelayState.LISTENING))
    val lastRoute = MutableStateFlow<SharedRoute?>(null)

    /** Fake URL only: the real topic is a secret and must never appear in tests or screenshots. */
    var publishUrl: String? = FAKE_PUBLISH_URL
    override val sendToCar = object : SendToCarRelay {
        override val status = relayStatus
        override val lastRoute = this@FakeServices.lastRoute
        override fun publishUrl(): String? = this@FakeServices.publishUrl
    }
    /** CarPlay (ZLink) as SystemControls sees it; [carPlayOpened] counts taps that reached it. */
    var carPlayAvailable = true
    var carPlayOpened = 0
    /**
     * The Home car card's toggles (and the quick-controls panel): Wi-Fi off, mobile data on, the phone connected.
     * [toggled] records each tap; a tap does not change [quickControls] by itself.
     */
    val quickControls = MutableStateFlow(
        QuickControlsState(
            wifi = QuickToggleState(QuickToggleKind.WIFI, on = false, detail = "Off"),
            mobileData = QuickToggleState(QuickToggleKind.MOBILE_DATA, on = true, detail = "On"),
            phoneBluetooth = QuickToggleState(
                QuickToggleKind.PHONE_BLUETOOTH,
                on = true,
                detail = "iPhone connected",
                action = QuickToggleAction.OPEN_STOCK_SCREEN,
            ),
        ),
    )
    val toggled = mutableListOf<QuickToggleKind>()
    override val systemControls = object : SystemControls {
        override val quickToggles: QuickToggles = object : QuickToggles {
            override val state: StateFlow<QuickControlsState> = quickControls
            override fun toggle(kind: QuickToggleKind) {
                toggled += kind
            }
        }
        override fun openStockScreen(menu: StockMenu) {
            stockCommands += menu
        }
        override fun screenOff() {
            stockCommands += StockMenu.CLOSE_SCREEN
        }
        override fun isCarPlayAvailable() = carPlayAvailable
        override fun openCarPlay(): Boolean {
            if (carPlayAvailable) carPlayOpened++
            return carPlayAvailable
        }
    }

    /** CarPlay on demand (B12): the tile's state, and the taps that reached it. */
    val carPlayState = MutableStateFlow(CarPlayState())
    var carPlayTaps = 0
    override val carPlay = object : CarPlay {
        override val state = carPlayState
        override fun open() {
            carPlayTaps++
        }
    }

    /** SIM data this month (H9): 8.4 of 10 GB, so the screenshot shows the amber warning level. */
    val dataUsageState = MutableStateFlow<DataUsage?>(
        DataUsage(usedBytes = 8_400_000_000L, periodStartWallMs = 1_793_577_600_000L, limitBytes = 10_000_000_000L, updatedAtWallMs = 1_795_200_000_000L),
    )
    val dataLimits = mutableListOf<Long?>()
    override val dataUsage = object : DataUsageProvider {
        override val state = dataUsageState
        override fun refresh() = Unit
        override fun setMonthlyLimit(bytes: Long?) {
            dataLimits += bytes
            dataUsageState.value = dataUsageState.value?.copy(limitBytes = bytes)
        }
    }
    override val navigator = NavigatorImpl()

    fun withCar(state: CarState) = apply { car.value = state }

    companion object {
        const val FAKE_PUBLISH_URL = "https://ntfy.sh/example-topic-for-screenshots"

        fun sampleLevel(i: Int): Float {
            val x = i / (VisualizerSource.BANDS - 1f)
            val lows = 0.85f * kotlin.math.exp(-x * 4f)
            val mids = 0.45f * kotlin.math.exp(-((x - 0.45f) * (x - 0.45f)) / 0.02f)
            val ripple = 0.12f * (0.5f + 0.5f * sin(i * 1.7f))
            return (0.18f + lows + mids + ripple).coerceIn(0f, 1f)
        }
    }

    private fun sampleArt() = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).also { bmp ->
        val p = Paint().apply {
            shader = LinearGradient(0f, 0f, 600f, 600f, intArrayOf(0xFF6D28D9.toInt(), 0xFF1D4ED8.toInt(), 0xFF0F172A.toInt()), null, Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, 600f, 600f, p)
    }.asImageBitmap()
}
