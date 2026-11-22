package app.clahome.media.spotify

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.service.media.MediaBrowserService
import android.util.Log
import app.clahome.BuildConfig
import app.clahome.core.AppServices
import app.clahome.core.ConnectDevice
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.Packages
import app.clahome.core.SpotifyHandoff
import app.clahome.media.SpotifyAuthActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Spotify handoff (REQUIREMENTS D4): Web API + PKCE, tokens in [EncryptedTokenStore], the decision in
 * [HandoffEngine], timing in [HandoffScheduler]. [trigger] is cheap and safe to call repeatedly: runs are
 * serialised, BOOT runs once per process, automatic triggers are rate limited, retryable failures retry a
 * couple of times on their own and a 429 waits for Retry-After. Status texts never contain tokens or the client
 * id, and nothing here logs either.
 *
 * Triggers: [app.clahome.system.CarCoreService] fires BOOT/NETWORK_UP (first validated network), IPHONE_USB
 * (Apple vendor 0x05AC) and IPHONE_BLUETOOTH; [HandoffTriggers] adds CAR_WAKE and SCREEN_ON.
 */
internal class SpotifyHandoffImpl(private val graph: AppServices) : SpotifyHandoff {

    private val context = graph.env.context
    private val clientId = BuildConfig.SPOTIFY_CLIENT_ID
    override val isConfigured: Boolean = clientId.isNotEmpty()

    private val _status = MutableStateFlow<HandoffStatus>(if (isConfigured) HandoffStatus.Idle else HandoffStatus.NotConfigured)
    override val status: StateFlow<HandoffStatus> = _status.asStateFlow()

    private val _signedIn = MutableStateFlow(false)
    override val isSignedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val store: TokenStore by lazy { EncryptedTokenStore.create(context) }
    val api: OkHttpSpotifyApi by lazy { OkHttpSpotifyApi(clientId, store, graph.env.dispatchers.io) }
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private val scheduler = HandoffScheduler()
    private val running = Mutex()

    @Volatile
    private var retryJob: Job? = null

    @Volatile
    private var confirmJob: Job? = null

    /** Reads the stored sign-in state (Keystore work) off the main thread and starts the extra triggers. */
    fun start() {
        if (!isConfigured) return
        graph.env.scope.launch(graph.env.dispatchers.io) { refreshSignedIn() }
        HandoffTriggers(graph, ::trigger).start()
    }

    private fun refreshSignedIn() {
        val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        if (!unlocked) return
        val signedIn = try {
            store.load() != null
        } catch (e: TokenStoreUnavailable) {
            // The Keystore isn't ready yet: keep what we had, ask again on the next trigger.
            Log.w(TAG, "Token store not ready")
            return
        } catch (e: RuntimeException) {
            Log.w(TAG, "Token store unreadable: ${e.javaClass.simpleName}")
            false
        }
        _signedIn.value = signedIn
        if (!signedIn && _status.value == HandoffStatus.Idle) _status.value = HandoffStatus.SignedOut
    }

    override fun trigger(reason: HandoffReason) = launchRun(reason, isRetry = false)

    private fun launchRun(reason: HandoffReason, isRetry: Boolean) {
        if (!isConfigured) return
        graph.env.scope.launch(graph.env.dispatchers.io) {
            if (reason != HandoffReason.MANUAL && inStandby()) return@launch
            if (!_signedIn.value) refreshSignedIn()
            if (!_signedIn.value) return@launch
            if (!running.tryLock()) return@launch
            try {
                val admitted = synchronized(scheduler) { scheduler.admit(reason, isRetry, graph.env.clock.nowMs()) }
                if (!admitted) return@launch
                if (!isRetry) retryJob?.cancel()
                val outcome = runHandoff(reason)
                val retryIn = synchronized(scheduler) { scheduler.onResult(outcome, graph.env.clock.nowMs()) }
                if (retryIn != null) {
                    retryJob = graph.env.scope.launch {
                        delay(retryIn)
                        launchRun(reason, isRetry = true)
                    }
                }
            } finally {
                running.unlock()
            }
        }
    }

    /**
     * True in MCU standby (ignition off). The stock launcher force-stops us at ACC off and Android restarts our HOME
     * at once: that fresh process sees the network come up (BOOT) while the owner walks away with the iPhone, and
     * must not pull its playback to a car whose amplifier is already off. So automatic triggers first wait briefly
     * for the standby flag to be rebuilt ([app.clahome.core.StockStatus.restored]), then skip while in standby.
     */
    private suspend fun inStandby(): Boolean {
        val status = graph.stockEvents.status
        if (!status.value.restored) withTimeoutOrNull(STANDBY_RESTORE_WAIT_MS) { status.first { it.restored } }
        return status.value.standby
    }

    private suspend fun runHandoff(reason: HandoffReason): HandoffOutcome {
        _status.value = HandoffStatus.InProgress(reason)
        val outcome = try {
            HandoffEngine(api, graph.env.clock::nowMs, ::delay).run(matcher(), ::ensureSpotifyRunning)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never leave the status stuck on "working", and never retry blindly after a bug.
            Log.w(TAG, "Handoff failed: ${e.javaClass.simpleName}")
            HandoffOutcome(HandoffStatus.Failed("Unexpected error", graph.env.clock.nowMs()))
        }
        val status = outcome.status
        if (status == HandoffStatus.SignedOut) _signedIn.value = false
        outcome.match?.let(::learnDevice)
        Log.i(TAG, "Handoff ($reason): ${status.javaClass.simpleName}")
        _status.value = status
        return outcome
    }

    /** The Connect-device rules the handoff uses (pinned, remembered, name). Reads preferences: call off the main thread. */
    fun unitMatcher(): DeviceMatcher = matcher()

    /** Starts Spotify on the unit in the background so it registers with Connect. True if it had to be started. */
    suspend fun startSpotifyForConnect(): Boolean = ensureSpotifyRunning()

    /** Remembers the device a "play on the car" call reached, under the same rules as a handoff. */
    fun rememberUnitDevice(match: DeviceMatch) = learnDevice(match)

    private fun matcher() = DeviceMatcher(
        localNames = localDeviceNames(),
        nameHint = prefs.getString(KEY_DEVICE_HINT, null),
        pinnedId = prefs.getString(KEY_PINNED_ID, null),
        rememberedId = prefs.getString(KEY_DEVICE_ID, null),
    )

    /**
     * The names Spotify on this unit may use for its Connect device: the system device name (what Spotify
     * shows on recent versions), the model (older versions) and the Android Bluetooth name.
     */
    @SuppressLint("MissingPermission") // BLUETOOTH is declared; on API 28 it covers getName().
    private fun localDeviceNames(): List<String> {
        val names = LinkedHashSet<String>()
        runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()?.let(names::add)
        names.add(Build.MODEL.orEmpty())
        runCatching {
            @Suppress("DEPRECATION")
            BluetoothAdapter.getDefaultAdapter()?.name
        }.getOrNull()?.let(names::add)
        return names.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /**
     * Remembers the car's Connect device id so later runs match it exactly. A strong match (name, hint) is
     * remembered at once; a weak one (the device that appeared after starting Spotify) only once the car's own
     * Spotify session actually starts playing, so a wrong guess is never learned.
     */
    private fun learnDevice(match: DeviceMatch) {
        val id = match.device.id ?: return
        when (match.kind) {
            MatchKind.PINNED, MatchKind.REMEMBERED -> Unit
            MatchKind.NAME, MatchKind.HINT -> prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            MatchKind.APPEARED, MatchKind.ANDROID_NAME -> {
                confirmJob?.cancel()
                confirmJob = graph.env.scope.launch {
                    val confirmed = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                        graph.media.state.first { it?.appPackage == Packages.SPOTIFY && it.isPlaying }
                    }
                    if (confirmed != null) prefs.edit().putString(KEY_DEVICE_ID, id).apply()
                }
            }
        }
    }

    /**
     * Spotify appears as a Connect device only while its process runs. If its media session isn't up, binding its
     * MediaBrowserService starts the process in the background without showing any UI; the connection is dropped
     * after a while (by then playback, if transferred, keeps Spotify in the foreground). Returns true if Spotify
     * had to be started. DEVICE-VERIFY: whether a background start registers the unit with Connect.
     */
    private suspend fun ensureSpotifyRunning(): Boolean {
        if (spotifySessionActive()) return false
        val service = context.packageManager
            .queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(Packages.SPOTIFY), 0)
            .firstOrNull()?.serviceInfo ?: return false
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
        return true
    }

    private fun spotifySessionActive(): Boolean = try {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        msm?.getActiveSessions(null)?.any { it.packageName == Packages.SPOTIFY } == true
    } catch (e: SecurityException) {
        false
    }

    override fun signInIntent(context: Context): Intent = Intent(context, SpotifyAuthActivity::class.java)

    override fun signOut() {
        retryJob?.cancel()
        graph.env.scope.launch(graph.env.dispatchers.io) {
            runCatching { store.clear() }
            prefs.edit().remove(KEY_DEVICE_ID).apply()
            _signedIn.value = false
            _status.value = if (isConfigured) HandoffStatus.SignedOut else HandoffStatus.NotConfigured
        }
        // The Spotify web session (cookies, storage) goes too, so the next sign-in starts clean.
        graph.env.scope.launch(graph.env.dispatchers.main) { SignInWebData.clear() }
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

    override suspend fun connectDevices(): List<ConnectDevice> = withContext(graph.env.dispatchers.io) {
        if (!isConfigured || !_signedIn.value) return@withContext emptyList()
        val devices = (api.devices() as? ApiResult.Ok)?.value ?: return@withContext emptyList()
        val m = matcher()
        devices.mapNotNull { d ->
            val id = d.id ?: return@mapNotNull null
            ConnectDevice(id, d.name, d.type, d.isActive, isThisUnit = m.isThisUnit(d), isPinned = id == m.pinnedId)
        }
    }

    override fun pinDevice(deviceId: String?) {
        graph.env.scope.launch(graph.env.dispatchers.io) {
            prefs.edit().apply {
                if (deviceId.isNullOrBlank()) remove(KEY_PINNED_ID) else putString(KEY_PINNED_ID, deviceId)
                remove(KEY_DEVICE_ID) // re-learn under the new rule
            }.apply()
        }
    }

    private companion object {
        /** How long an automatic trigger waits for the standby flag after a process start. */
        const val STANDBY_RESTORE_WAIT_MS = 5_000L
        const val TAG = "SpotifyHandoff"
        const val PREFS = "spotify_handoff"
        const val KEY_DEVICE_HINT = "device_name_hint"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_PINNED_ID = "pinned_device_id"
        const val BROWSER_HOLD_MS = 30_000L
        const val APP_START_GRACE_MS = 3_000L
        const val CONFIRM_TIMEOUT_MS = 20_000L
    }
}
