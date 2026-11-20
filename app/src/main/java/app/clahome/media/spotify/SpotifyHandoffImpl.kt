package app.clahome.media.spotify

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.os.Build
import android.os.UserManager
import android.service.media.MediaBrowserService
import android.util.Log
import app.clahome.BuildConfig
import app.clahome.core.AppServices
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.Packages
import app.clahome.core.SpotifyHandoff
import app.clahome.media.SpotifyAuthActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Spotify handoff: Web API + PKCE, tokens in [KeystoreTokenStore]. [trigger] is cheap and safe to call
 * repeatedly: runs are serialised, BOOT runs once per process, automatic triggers are rate limited and a
 * 429 backs off until Retry-After. Status texts never contain tokens or the client id.
 */
internal class SpotifyHandoffImpl(private val graph: AppServices) : SpotifyHandoff {

    private val context = graph.env.context
    private val clientId = BuildConfig.SPOTIFY_CLIENT_ID
    override val isConfigured: Boolean = clientId.isNotEmpty()

    private val _status = MutableStateFlow<HandoffStatus>(if (isConfigured) HandoffStatus.Idle else HandoffStatus.NotConfigured)
    override val status: StateFlow<HandoffStatus> = _status.asStateFlow()

    private val _signedIn = MutableStateFlow(false)
    override val isSignedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val store: TokenStore by lazy { KeystoreTokenStore(context) }
    val api: OkHttpSpotifyApi by lazy { OkHttpSpotifyApi(clientId, store, graph.env.dispatchers.io) }
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private val running = Mutex()
    private var bootDone = false
    private var lastAutoRunAtMs: Long? = null

    /** Reads the stored sign-in state (Keystore work) off the main thread, once the user is unlocked. */
    fun start() {
        if (!isConfigured) return
        graph.env.scope.launch(graph.env.dispatchers.io) { refreshSignedIn() }
    }

    private fun refreshSignedIn() {
        val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        if (!unlocked) return
        val signedIn = try {
            store.load() != null
        } catch (e: Exception) {
            // Keystore trouble (e.g. a reset key): treat as signed out rather than crash.
            Log.w(TAG, "Token store unreadable: ${e.javaClass.simpleName}")
            false
        }
        _signedIn.value = signedIn
        if (!signedIn && _status.value == HandoffStatus.Idle) _status.value = HandoffStatus.SignedOut
    }

    override fun trigger(reason: HandoffReason) {
        if (!isConfigured) return
        graph.env.scope.launch(graph.env.dispatchers.io) {
            if (!_signedIn.value) refreshSignedIn()
            if (!_signedIn.value) return@launch
            if (!running.tryLock()) return@launch
            try {
                if (!shouldRun(reason)) return@launch
                runHandoff(reason)
            } finally {
                running.unlock()
            }
        }
    }

    private fun shouldRun(reason: HandoffReason): Boolean {
        val now = graph.env.clock.nowMs()
        val s = _status.value
        if (s is HandoffStatus.BackingOff && now < s.untilMs) return false
        if (reason == HandoffReason.BOOT) {
            if (bootDone) return false
            bootDone = true
        }
        if (reason != HandoffReason.MANUAL) {
            val last = lastAutoRunAtMs
            if (last != null && now - last < MIN_AUTO_INTERVAL_MS) return false
            lastAutoRunAtMs = now
        }
        return true
    }

    private suspend fun runHandoff(reason: HandoffReason) {
        _status.value = HandoffStatus.InProgress(reason)
        val matcher = DeviceMatcher(
            model = Build.MODEL.orEmpty(),
            nameHint = prefs.getString(KEY_DEVICE_HINT, null),
            rememberedId = prefs.getString(KEY_DEVICE_ID, null),
        )
        val engine = HandoffEngine(api, graph.env.clock::nowMs, ::delay)
        val result = engine.run(
            matcher = matcher,
            ensureAppRunning = ::ensureSpotifyRunning,
            onTransferred = { device -> prefs.edit().putString(KEY_DEVICE_ID, device.id).apply() },
        )
        if (result == HandoffStatus.SignedOut) _signedIn.value = false
        Log.i(TAG, "Handoff ($reason): ${result.javaClass.simpleName}")
        _status.value = result
    }

    /**
     * Spotify appears as a Connect device only while its process runs. Binding its MediaBrowserService starts
     * the process in the background without showing any UI; the connection is dropped after a while.
     */
    private suspend fun ensureSpotifyRunning() {
        val service = context.packageManager
            .queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(Packages.SPOTIFY), 0)
            .firstOrNull()?.serviceInfo ?: return
        withContext(graph.env.dispatchers.main) {
            val browser = MediaBrowser(
                context,
                ComponentName(service.packageName, service.name),
                object : MediaBrowser.ConnectionCallback() {},
                null,
            )
            runCatching { browser.connect() }
            graph.env.scope.launch(graph.env.dispatchers.main) {
                delay(BROWSER_HOLD_MS)
                runCatching { browser.disconnect() }
            }
        }
        delay(APP_START_GRACE_MS)
    }

    override fun signInIntent(context: Context): Intent = Intent(context, SpotifyAuthActivity::class.java)

    override fun signOut() {
        graph.env.scope.launch(graph.env.dispatchers.io) {
            runCatching { store.clear() }
            prefs.edit().remove(KEY_DEVICE_ID).apply()
            _signedIn.value = false
            _status.value = if (isConfigured) HandoffStatus.SignedOut else HandoffStatus.NotConfigured
        }
    }

    /** Called by SpotifyAuthActivity with the code from the clahome://callback redirect. */
    suspend fun completeSignIn(code: String, verifier: String): Boolean {
        val ok = api.exchangeCode(code, verifier) is ApiResult.Ok
        if (ok) {
            _signedIn.value = true
            _status.value = HandoffStatus.Idle
        }
        return ok
    }

    /** Forget the remembered Connect device (e.g. after the unit was renamed). */
    fun forgetDevice() {
        prefs.edit().remove(KEY_DEVICE_ID).apply()
    }

    private companion object {
        const val TAG = "SpotifyHandoff"
        const val PREFS = "spotify_handoff"
        const val KEY_DEVICE_HINT = "device_name_hint"
        const val KEY_DEVICE_ID = "device_id"
        const val MIN_AUTO_INTERVAL_MS = 60_000L
        const val BROWSER_HOLD_MS = 30_000L
        const val APP_START_GRACE_MS = 3_000L
    }
}
