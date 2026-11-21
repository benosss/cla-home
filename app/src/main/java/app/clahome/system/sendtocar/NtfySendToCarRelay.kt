package app.clahome.system.sendtocar

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import app.clahome.R
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import app.clahome.core.SendToCarRelay
import app.clahome.core.SharedRoute
import app.clahome.system.DeviceSignals
import app.clahome.system.waze.WazeHostImpl
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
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
 * The topic is not in the APK (C6, owner decision 2026-11-21). deploy/provision-ntfy.sh writes it into our
 * device-protected storage, and [topicSource] reads it at runtime, off the main thread: once at [start] and again
 * on every wake (screen on, MCU wake), so provisioning, rotating or removing it needs no reinstall, only an app
 * restart or a screen off/on. Without a valid topic the relay is [RelayState.DISABLED] with a non-secret
 * `lastError` saying how to set it up, and does nothing.
 *
 * The topic is a secret: it is never logged, put in diagnostics, status texts or exception text.
 */
internal class NtfySendToCarRelay(
    private val graph: AppServices,
    private val topicSource: TopicSource = NtfyTopicStore(graph.env.context),
) : SendToCarRelay {

    private val context: Context = graph.env.context
    private val started = AtomicBoolean(false)

    /** SECRET. The topic the relay runs with, or null while disabled. Written only by [applyTopic]. */
    @Volatile
    private var topic: String? = null

    /** The last [TopicLoad.kind] read, so the same result on every wake logs nothing new. */
    @Volatile
    private var lastLoadKind: String? = null

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            // ntfy sends a keepalive every ~45 s; silence for longer means the stream is dead.
            .readTimeout(KEEPALIVE_TIMEOUT_S, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Shared by every stream session, so a rotated topic keeps the replay protection. */
    private val seen: SeenIds by lazy {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        SeenIds(
            object : SeenIds.Persistence {
                override fun load(): String? = prefs.getString(KEY_SEEN, null)
                override fun save(value: String) {
                    prefs.edit().putString(KEY_SEEN, value).apply()
                }
            },
        )
    }

    // DISABLED (with no reason yet) until the first read; then mirrors the running stream's status.
    private val _status = MutableStateFlow(RelayStatus(RelayState.DISABLED))
    override val status: StateFlow<RelayStatus> = _status.asStateFlow()

    private val _lastRoute = MutableStateFlow<SharedRoute?>(null)
    override val lastRoute: StateFlow<SharedRoute?> = _lastRoute.asStateFlow()

    /** Cheap and main-thread safe: formats the cached topic, never reads the file. Null while disabled. */
    override fun publishUrl(): String? = topic?.let { NtfyProtocol.publishUrl(NtfyProtocol.DEFAULT_BASE, it) }

    /** A running stream for one topic. */
    private class Session(val topic: String, val job: Job)

    /** Called once from SystemModule.start (background). */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        val scope = graph.env.scope
        val awake = combine(DeviceSignals.screenOn(context), graph.stockEvents.status.map { !it.standby }) { on, notStandby ->
            on && notStandby
        }
        val gate = combine(awake, DeviceSignals.defaultNetwork(context)) { a, net ->
            RelayGate(awake = a, online = net != null, network = net ?: 0L)
        }.stateIn(scope, SharingStarted.Eagerly, RelayGate(awake = true, online = true))
        scope.launch(graph.env.dispatchers.io) {
            var session: Session? = null
            // The gate starts awake, so this reads the topic at once, then again on every wake.
            gate.map { it.awake }.distinctUntilChanged().filter { it }.collect {
                val load = readTopic()
                val next = (load as? TopicLoad.Valid)?.topic
                val current = session
                if (current != null && current.topic == next) return@collect // unchanged: keep the stream
                current?.job?.cancelAndJoin()
                session = null
                applyTopic(load)
                if (next != null) session = Session(next, launch { runStream(next, gate) })
            }
        }
    }

    /**
     * Reads the provisioned topic (blocking, off the main thread) and applies it to [publishUrl] and [status], without
     * starting a stream. The running relay does the same from [start], around its stream sessions.
     */
    @VisibleForTesting
    internal fun reloadTopic(): String? = applyTopic(readTopic())

    private fun readTopic(): TopicLoad = try {
        topicSource.load()
    } catch (e: RuntimeException) {
        Log.w(TAG, "Send to CLA topic read failed: ${e.javaClass.simpleName}")
        TopicLoad.Unreadable
    }

    /** Publishes [load]: the topic first, then the status (the UI re-reads [publishUrl] when the state changes). */
    private fun applyTopic(load: TopicLoad): String? {
        val next = (load as? TopicLoad.Valid)?.topic
        if (next == null) {
            topic = null
            _status.value = RelayStatus(RelayState.DISABLED, lastError = load.disabledReason)
        } else {
            topic = next
            _status.value = RelayStatus(RelayState.CONNECTING)
        }
        if (load.kind != lastLoadKind) {
            lastLoadKind = load.kind
            // Fixed words only (missing, invalid, unreadable): never the topic or the URL.
            Log.i(TAG, if (next == null) "Send to CLA disabled: topic ${load.kind}" else "Send to CLA topic loaded")
        }
        return next
    }

    /** One stream session for [topic], until cancelled (topic changed or removed). */
    private suspend fun runStream(topic: String, gate: StateFlow<RelayGate>) = coroutineScope {
        val engine = RelayEngine(
            http = http,
            base = NtfyProtocol.DEFAULT_BASE,
            topic = topic,
            clock = graph.env.clock,
            wallSeconds = { System.currentTimeMillis() / 1000 },
            seen = seen,
            io = graph.env.dispatchers.io,
            onRoute = ::navigate,
            log = { Log.i(TAG, it) },
        )
        launch { engine.status.collect { _status.value = it } }
        engine.run(gate)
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
