package app.clahome.system.sendtocar

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.widget.Toast
import app.clahome.BuildConfig
import app.clahome.R
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import app.clahome.core.SendToCarRelay
import app.clahome.core.SharedRoute
import app.clahome.system.DeviceSignals
import app.clahome.system.waze.WazeHostImpl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Send to CLA" (docs/REQUIREMENTS.md C6, docs/SEND-TO-CAR.md): the iPhone Shortcut POSTs a Waze link,
 * coordinates or an address to `https://ntfy.sh/<secret topic>`; this relay holds one streaming subscription
 * over the SIM's data and starts Waze navigation in the Home panel.
 *
 * The topic comes from BuildConfig.NTFY_TOPIC (read at build time from ~/.config/cla-home/ntfy_topic). It is a
 * secret: it is never logged, put in diagnostics or exception text. Without a valid topic the relay is
 * [RelayState.DISABLED] and does nothing.
 */
internal class NtfySendToCarRelay(
    private val graph: AppServices,
    private val topic: String = BuildConfig.NTFY_TOPIC,
) : SendToCarRelay {

    private val context: Context = graph.env.context
    private val enabled = NtfyProtocol.isValidTopic(topic)
    private val started = AtomicBoolean(false)

    private val engine: RelayEngine? by lazy {
        if (!enabled) return@lazy null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        RelayEngine(
            http = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                // ntfy sends a keepalive every ~45 s; silence for longer means the stream is dead.
                .readTimeout(KEEPALIVE_TIMEOUT_S, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build(),
            base = NtfyProtocol.DEFAULT_BASE,
            topic = topic,
            clock = graph.env.clock,
            wallSeconds = { System.currentTimeMillis() / 1000 },
            seen = SeenIds(
                object : SeenIds.Persistence {
                    override fun load(): String? = prefs.getString(KEY_SEEN, null)
                    override fun save(value: String) {
                        prefs.edit().putString(KEY_SEEN, value).apply()
                    }
                },
            ),
            io = graph.env.dispatchers.io,
            onRoute = ::navigate,
            log = { Log.i(TAG, it) },
        )
    }

    // Mirrors the engine's status once started, so reading it (e.g. from the first composition) builds nothing.
    private val _status = MutableStateFlow(RelayStatus(if (enabled) RelayState.CONNECTING else RelayState.DISABLED))
    override val status: StateFlow<RelayStatus> = _status.asStateFlow()

    private val _lastRoute = MutableStateFlow<SharedRoute?>(null)
    override val lastRoute: StateFlow<SharedRoute?> = _lastRoute.asStateFlow()

    override fun publishUrl(): String? = if (enabled) NtfyProtocol.publishUrl(NtfyProtocol.DEFAULT_BASE, topic) else null

    /** Called once from SystemModule.start (background). */
    fun start() {
        val engine = engine ?: run {
            Log.i(TAG, "Send to CLA disabled: no topic configured")
            return
        }
        if (!started.compareAndSet(false, true)) return
        val scope = graph.env.scope
        val awake = combine(DeviceSignals.screenOn(context), graph.stockEvents.status.map { !it.standby }) { on, notStandby ->
            on && notStandby
        }
        val gate = combine(awake, DeviceSignals.defaultNetwork(context)) { a, net ->
            RelayGate(awake = a, online = net != null, network = net ?: 0L)
        }.stateIn(scope, SharingStarted.Eagerly, RelayGate(awake = true, online = true))
        scope.launch { engine.status.collect { _status.value = it } }
        scope.launch(graph.env.dispatchers.io) { engine.run(gate) }
    }

    /** Starts Waze navigation, in the embedded panel when it is up. Main thread. */
    private suspend fun navigate(route: RouteRequest) = withContext(graph.env.dispatchers.main) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(route.wazeUri()))
            .setPackage(Packages.WAZE) // Only Waze, never a chooser or another handler.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = (graph.waze as? WazeHostImpl)?.navigate(intent) ?: startPlain(intent)
        if (!started) {
            Log.w(TAG, "Could not start Waze for a shared route")
            return@withContext
        }
        _lastRoute.value = SharedRoute(route.label, graph.env.clock.nowMs())
        // With Home in front, the UI shows its own "Route from iPhone" banner from [lastRoute]; one feedback only.
        if (!graph.homeVisible.value) showFeedback()
    }

    private fun startPlain(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /**
     * "Route from iPhone" while our Home is not in front (e.g. Waze full screen or another app), over the
     * music column (bottom, left of the Waze panel) so it never covers the map. With Home in front the UI's
     * banner (driven by [lastRoute]) shows instead.
     */
    private fun showFeedback() {
        Toast.makeText(context, R.string.system_route_from_iphone, Toast.LENGTH_SHORT).apply {
            setGravity(Gravity.BOTTOM or Gravity.START, TOAST_X_PX, TOAST_Y_PX)
        }.show()
    }

    private companion object {
        const val TAG = "SendToCla"
        const val PREFS = "send_to_car"
        const val KEY_SEEN = "seen"
        const val KEEPALIVE_TIMEOUT_S = 100L

        /** Left edge of the music card (rail 24+112, gap 24, info column 400, gap 24) plus padding. */
        const val TOAST_X_PX = 620
        const val TOAST_Y_PX = 56
    }
}
