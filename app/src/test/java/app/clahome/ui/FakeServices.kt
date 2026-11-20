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
import app.clahome.core.RelayStatus
import app.clahome.core.SendToCarRelay
import app.clahome.core.SharedRoute
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.CallLogEntry
import app.clahome.core.CallSource
import app.clahome.core.CallState
import app.clahome.core.CarDataSource
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.ConnectivityProvider
import app.clahome.core.ConnectivityState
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
import app.clahome.core.NextTurn
import app.clahome.core.NextTurnSource
import app.clahome.core.OverlayQueue
import app.clahome.core.Samples
import app.clahome.core.SourceHealth
import app.clahome.core.SpotifyHandoff
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import app.clahome.core.StockStatus
import app.clahome.core.UiAction
import app.clahome.core.VisualizerMode
import app.clahome.core.VisualizerSource
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeHost
import app.clahome.core.WazeStrategy
import app.clahome.core.WeatherProvider
import app.clahome.core.WeatherState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.sin

/** A graph of fixed sample states for screenshot tests: no logcat, no binder, no network. */
internal class FakeServices(context: Context) : AppServices {
    val now = 100_000L
    override val env = AppEnvironment(
        context = context.applicationContext,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        clock = Clock { now },
    )
    override val overlays = OverlayQueue(env.scope, env.clock)
    override val homeVisible = MutableStateFlow(true)

    val car = MutableStateFlow(Samples.carParked)
    val drivingState = MutableStateFlow(DrivingState(speedKmh = 0, moving = false, night = false))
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
    override val inputRouter = object : InputRouter {
        override val actions = MutableSharedFlow<UiAction>()
        override val context = MutableStateFlow(InputContext())
    }
    override val calls = object : CallSource {
        override val state = call
        override val recent = recentCalls
        override val connectedPhone = MutableStateFlow<String?>("iPhone")
        override fun answer() = Unit
        override fun hangUp() = Unit
    }
    override val driving = object : DrivingStateProvider {
        override val state = drivingState
    }
    override val stockLauncher = object : StockLauncher {
        override fun changeMenu(menu: StockMenu) = Unit
        override fun ensureRunning() = Unit
    }
    override val stockEvents = object : StockEventSource {
        override val events = MutableSharedFlow<StockEvent>()
        override val status = MutableStateFlow(StockStatus())
        override fun onBroadcast(intent: Intent) = Unit
    }
    override val media = object : MediaRepository {
        override val state = mediaState
        override fun next() = Unit
        override fun previous() = Unit
        override fun playPause() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun openApp(packageName: String) = Unit
    }
    override val visualizer = object : VisualizerSource {
        override val levels = MutableStateFlow(FloatArray(VisualizerSource.BANDS) { i -> (0.55f + 0.35f * sin(i * 0.45f)) * (1f - i / 110f) })
        override val mode = MutableStateFlow(VisualizerMode.REAL)
        override fun start() = Unit
        override fun stop() = Unit
    }
    override val spotify = object : SpotifyHandoff {
        override val status = MutableStateFlow<HandoffStatus>(HandoffStatus.Transferred("8227L", now - 60_000))
        override val isSignedIn = MutableStateFlow(true)
        override val isConfigured = true
        override fun trigger(reason: HandoffReason) = Unit
        override fun signInIntent(context: Context) = Intent()
        override fun signOut() = Unit
    }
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
        override fun setPanelBounds(rectPx: Rect?) = Unit
        override fun openFullScreen() = Unit

        // Stands in for the embedded Waze surface.
        override fun createPanelView(context: Context): View = FrameLayout(context).apply {
            setBackgroundColor(0xFF2B3440.toInt())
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
    override val sendToCar = object : SendToCarRelay {
        override val status = relayStatus
        override val lastRoute = MutableStateFlow<SharedRoute?>(null)
        // Fake URL only: the real topic is a secret and must never appear in tests or screenshots.
        override fun publishUrl(): String? = "https://ntfy.sh/example-topic-for-screenshots"
    }
    override val navigator = NavigatorImpl()

    fun withCar(state: CarState) = apply { car.value = state }

    private fun sampleArt() = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).also { bmp ->
        val p = Paint().apply {
            shader = LinearGradient(0f, 0f, 600f, 600f, intArrayOf(0xFF6D28D9.toInt(), 0xFF1D4ED8.toInt(), 0xFF0F172A.toInt()), null, Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, 600f, 600f, p)
    }.asImageBitmap()
}
