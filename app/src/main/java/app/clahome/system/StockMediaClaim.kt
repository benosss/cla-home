package app.clahome.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.browse.MediaBrowser
import android.media.session.MediaSessionManager
import android.service.media.MediaBrowserService
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.Packages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Which music apps CLA Home claims from the stock launcher, and the message that does it. Pure, so it is unit-tested.
 *
 * The stock launcher remembers the last app that took the music audio focus (its `unibroadAudioFocusReceiver` saves
 * `pkgName` as `packageName` with `musicType` 5) and at each wake its `recoverMedia` reopens that app full screen with
 * `startAppByPkg`, in front of us (car test 2026-11-23). The receiver is registered without a permission. Sending it
 * the same `com.unibroad.AudioFocus` message with our package makes it remember CLA Home instead; at the next wake
 * `startAppByPkg(app.clahome)` finds no launcher entry (we are HOME, not in the app drawer) and opens nothing, while
 * [WakeRecovery] resumes the music in the background. The message runs the same branch the music app's own one did
 * (`btMusicConnect` or `setConnectedMusicVoice`, `openRelay(false)`), so the audio route stays the same.
 */
internal object MediaClaimRules {
    const val ACTION = "com.unibroad.AudioFocus"
    const val EXTRA_PKG = "pkgName"
    const val EXTRA_DURATION = "durationHint"
    const val EXTRA_STATUS = "status"

    /** After the app's own focus message (sent as it starts playing), and once its playback has settled. */
    const val CLAIM_DELAY_MS = 1_500L

    /**
     * Not ours to claim: the stock apps (radio, its BT music), CarPlay (the phone's choice), navigation voices (the
     * stock launcher routes those differently) and ourselves.
     */
    private val NEVER = setOf(Packages.SELF, Packages.STOCK_LAUNCHER, Packages.ZLINK, Packages.BT_AUDIO, Packages.WAZE, Packages.GOOGLE_MAPS)

    fun claimable(pkg: String?): Boolean = !pkg.isNullOrBlank() && pkg !in NEVER && !pkg.startsWith("com.touchus.") &&
        !pkg.startsWith("com.unibroad.")

    /** During a call the stock receiver mutes the music on any focus message, so none is sent then. */
    fun shouldSend(pkg: String?, stillPlaying: String?, callActive: Boolean): Boolean =
        claimable(pkg) && pkg == stillPlaying && !callActive

    /**
     * The phone's Bluetooth music (car test 2026-11-24): the module decodes it but the stock launcher keeps it muted
     * (`setTypeMute(200)`) unless its BluetoothService holds the music focus, which it gives up to any app that plays
     * on the unit (Spotify, our claim) and takes back only from its own BT music screen or from ZLink's
     * `zlink.btsound.request` (registered without a permission). So when the phone starts playing, CLA Home sends
     * that request: the stock takes the focus for Bluetooth (pausing the unit's own player) and unmutes it.
     */
    const val ACTION_BT_SOUND = "zlink.btsound.request"

    fun wantsBtSound(pkg: String?, stillPlaying: String?, callActive: Boolean): Boolean =
        pkg == Packages.BT_AUDIO && stillPlaying == Packages.BT_AUDIO && !callActive

    fun btSoundMessage(): Intent = Intent(ACTION_BT_SOUND).setPackage(Packages.STOCK_LAUNCHER)

    /** The phone's audio reaches the unit's player a moment after the module reports play. */
    const val BT_SOUND_DELAY_MS = 500L

    fun message(): Intent = Intent(ACTION)
        .setPackage(Packages.STOCK_LAUNCHER)
        .putExtra(EXTRA_PKG, Packages.SELF)
        .putExtra(EXTRA_DURATION, AudioManager.AUDIOFOCUS_GAIN)
        .putExtra(EXTRA_STATUS, 0)
}

/**
 * Claims the music from the stock launcher each time a music app starts playing ([MediaClaimRules]), and remembers
 * that app so the wake can start it again in the background ([MediaAppStarter]); asks it for the phone's Bluetooth
 * sound when the phone starts playing ([MediaClaimRules.ACTION_BT_SOUND]). Started once by [CarCoreService].
 * DEVICE-VERIFY: the stock launcher's log shows `pkgName:app.clahome`, and no app opens at the next wake.
 */
internal class StockMediaClaim(private val graph: AppServices) {
    private val context: Context get() = graph.env.context

    fun start(scope: CoroutineScope) {
        scope.launch(graph.env.dispatchers.default) {
            graph.media.state
                .map { s -> s?.takeIf { it.isPlaying }?.appPackage }
                .distinctUntilChanged()
                .collectLatest { pkg ->
                    if (pkg == Packages.BT_AUDIO) {
                        delay(MediaClaimRules.BT_SOUND_DELAY_MS)
                        val still = graph.media.state.value?.takeIf { it.isPlaying }?.appPackage
                        if (!MediaClaimRules.wantsBtSound(pkg, still, graph.calls.state.value.isActive)) return@collectLatest
                        runCatching { context.sendBroadcast(MediaClaimRules.btSoundMessage()) }
                            .onSuccess { Log.i(TAG, "Asked the stock launcher for the phone's Bluetooth sound") }
                            .onFailure { Log.w(TAG, "Bluetooth sound request not sent: ${it.javaClass.simpleName}") }
                        return@collectLatest
                    }
                    if (!MediaClaimRules.claimable(pkg)) return@collectLatest
                    delay(MediaClaimRules.CLAIM_DELAY_MS)
                    val still = graph.media.state.value?.takeIf { it.isPlaying }?.appPackage
                    if (!MediaClaimRules.shouldSend(pkg, still, graph.calls.state.value.isActive)) return@collectLatest
                    MediaAppStarter.remember(context, pkg!!)
                    runCatching { context.sendBroadcast(MediaClaimRules.message()) }
                        .onSuccess { Log.i(TAG, "Claimed the music from the stock launcher (was $pkg)") }
                        .onFailure { Log.w(TAG, "Music claim not sent: ${it.javaClass.simpleName}") }
                }
        }
    }

    private companion object {
        const val TAG = "MediaClaim"
    }
}

/**
 * Starts the last music app's process in the background, without any UI, so the play key can reach it after a wake.
 * The stock launcher force-stops every app at ACC off; a force-stopped app gets no broadcasts (the media key
 * included) until something starts it explicitly, which the stock `recoverMedia` used to do by opening it full
 * screen. Binding its MediaBrowserService is an explicit start: the process comes up and Android clears the stopped
 * state even if the app refuses the connection. The binding is dropped after [HOLD_MS].
 */
internal object MediaAppStarter {
    private const val PREFS = "media_claim"
    private const val KEY_PACKAGE = "package"

    /** How long the background binding is kept: by then playback, if it started, keeps the app running. */
    private const val HOLD_MS = 30_000L

    /** After the bind, time for the app to come up and register its media session before the play key. */
    const val START_GRACE_MS = 2_000L

    fun remember(context: Context, pkg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PACKAGE, pkg).apply()
    }

    fun lastClaimed(context: Context): String? = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PACKAGE, null)

    private fun sessionActive(context: Context, pkg: String): Boolean = try {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        msm?.getActiveSessions(null)?.any { it.packageName == pkg } == true
    } catch (e: SecurityException) {
        false
    }

    /**
     * Starts [pkg] in the background if it has no media session; returns true if it had to (the caller then waits
     * [START_GRACE_MS] before pressing play). Call off the main thread; the bind itself runs on [main].
     */
    suspend fun ensureRunning(graph: AppServices, pkg: String): Boolean {
        val context = graph.env.context
        if (sessionActive(context, pkg)) return false
        val service = runCatching {
            context.packageManager.queryIntentServices(Intent(MediaBrowserService.SERVICE_INTERFACE).setPackage(pkg), 0)
                .firstOrNull()?.serviceInfo
        }.getOrNull() ?: return false
        withContext(graph.env.dispatchers.main) {
            val browser = MediaBrowser(context, ComponentName(service.packageName, service.name), object : MediaBrowser.ConnectionCallback() {}, null)
            if (runCatching { browser.connect() }.isFailure) return@withContext
            graph.env.scope.launch(graph.env.dispatchers.main) {
                delay(HOLD_MS)
                runCatching { browser.disconnect() }
            }
        }
        Log.i("MediaClaim", "Started $pkg in the background to resume its music")
        return true
    }
}
