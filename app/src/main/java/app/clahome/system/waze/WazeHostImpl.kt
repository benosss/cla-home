package app.clahome.system.waze

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.View
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeHost
import app.clahome.core.WazeStrategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.lang.ref.WeakReference

/**
 * Hosts the real Waze in the Home panel. Strategies, in fallback order (docs/SPEC.md section 6):
 * 1. [WazeStrategy.ACTIVITY_VIEW]: hidden `android.app.ActivityView` (AOSP 9) by reflection. Our app owns
 *    the virtual display; ACTIVITY_EMBEDDING lets us launch Waze (no `allowEmbedded`) there, and the view
 *    forwards touches with INJECT_EVENTS. The platform-signed priv-app is exempt from hidden-API checks.
 * 2. [WazeStrategy.FREEFORM]: Waze in a freeform window over the panel rect (needs
 *    `enable_freeform_support`, set at deploy time).
 * 3. [WazeStrategy.TILE]: a tile that opens Waze full screen.
 * The preferred strategy is persisted and selectable at runtime; failures fall down the list and are
 * logged in [diagnostics]. Main thread only (it is driven by views).
 *
 * ActivityView needs `android.software.activities_on_secondary_displays`: without it AOSP 9 silently ignores the
 * launch display and Waze would open full screen over Home, so the strategy is skipped (deploy/install.sh
 * checks the feature and can add it with --multidisplay).
 */
internal class WazeHostImpl(private val graph: AppServices) : WazeHost {

    private val context = graph.env.context
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private val preferred: WazeStrategy
        get() = prefs.getString(KEY_PREFERRED, null)?.let { s -> WazeStrategy.entries.firstOrNull { it.name == s } }
            ?: WazeStrategy.ACTIVITY_VIEW

    private val failed = HashSet<WazeStrategy>()
    private val _strategy = MutableStateFlow(WazeStrategy.ACTIVITY_VIEW)
    override val strategy: StateFlow<WazeStrategy> = _strategy.asStateFlow()
    private val _diagnostics = MutableStateFlow(WazeDiagnostics())
    override val diagnostics: StateFlow<WazeDiagnostics> = _diagnostics.asStateFlow()

    private var panel: WeakReference<WazePanelView>? = null
    private var bounds: Rect? = null
    private var lastBounds: Rect? = null
    private var freeformShownFor: Rect? = null
    private val reported = HashSet<String>()

    val wazeInstalled: Boolean
        get() = try {
            context.packageManager.getPackageInfo(Packages.WAZE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    /** Off the main thread at start-up: loads the preferences and the boot-constant feature flags. */
    fun warmUp() {
        _diagnostics.update { it.copy(preferred = preferred) }
        multiDisplay
        freeform
    }

    override fun setPreferredStrategy(strategy: WazeStrategy) {
        prefs.edit().putString(KEY_PREFERRED, strategy.name).apply()
        failed.clear()
        log("Preferred strategy set to $strategy")
        choose()
    }

    /**
     * Returns at once: picking the strategy reads preferences and asks the package manager (binder calls), so it
     * runs on the next main-loop turn, never inside Home's first composition (J1).
     */
    override fun createPanelView(context: Context): View {
        val view = WazePanelView(context, this)
        panel = WeakReference(view)
        view.post { if (panel?.get() === view) choose() }
        return view
    }

    override fun setNightMode(night: Boolean) {
        panel?.get()?.setNight(night)
    }

    override fun setPanelBounds(rectPx: Rect?) {
        if (rectPx == bounds) return
        bounds = rectPx?.let(::Rect)
        if (rectPx != null && !rectPx.isEmpty) lastBounds = Rect(rectPx)
        if (_strategy.value == WazeStrategy.FREEFORM) syncFreeform()
    }

    /**
     * Starts a Waze intent (the Send-to-CLA `waze://…&navigate=yes`) so it lands where Waze is shown: inside the
     * ActivityView's display, in the freeform window over the panel, or full screen for the tile strategy.
     * Main thread. Returns false if Waze could not be started at all.
     */
    fun navigate(intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!wazeInstalled) {
            log("Navigate: Waze is not installed")
            return false
        }
        when (_strategy.value) {
            WazeStrategy.ACTIVITY_VIEW -> if (panel?.get()?.startInEmbedded(intent) == true) return true
            WazeStrategy.FREEFORM -> {
                val rect = bounds ?: lastBounds
                if (rect != null) {
                    val options = ActivityOptions.makeBasic().setLaunchBounds(rect)
                    if (Hidden.setLaunchWindowingMode(options, WINDOWING_MODE_FREEFORM) && start(intent, options)) {
                        if (bounds != null) freeformShownFor = Rect(rect)
                        return true
                    }
                }
            }
            WazeStrategy.TILE -> Unit
        }
        // Panel not up (Home not created yet) or the embedded start failed: plain launch on the main display.
        return start(intent, null)
    }

    /**
     * Full screen (B11) without tearing the panel down first: releasing the ActivityView destroys its display and the
     * Waze activity on it, asynchronously, racing this start. Android 9 moves the existing Waze task to the requested
     * display instead ("reparentToDisplay"), keeping its state; the panel stays alive and takes Waze back when Home
     * shows again (WazePanelView). DEVICE-VERIFY both directions on the unit.
     */
    override fun openFullScreen() {
        val intent = launchIntent() ?: return log("Waze is not installed")
        freeformShownFor = null
        val options = ActivityOptions.makeBasic()
        // Out of the virtual display / freeform stack, onto the main display, full screen.
        options.launchDisplayId = Display.DEFAULT_DISPLAY
        Hidden.setLaunchWindowingMode(options, WINDOWING_MODE_FULLSCREEN)
        start(intent, options)
    }

    internal fun homeVisible(): Boolean = graph.homeVisible.value

    /** Our HOME back in front (Waze landed full screen instead of in the panel). */
    internal fun showOurHome() {
        start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(Packages.SELF)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), null)
    }

    // Called by the panel view.

    internal fun launchIntent(): Intent? =
        context.packageManager.getLaunchIntentForPackage(Packages.WAZE)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    internal fun onStrategyWorked(s: WazeStrategy) {
        _diagnostics.update { it.copy(active = s, lastError = null) }
        log("$s is working")
    }

    internal fun onStrategyFailed(s: WazeStrategy, why: String) {
        failed += s
        _diagnostics.update { it.copy(active = null, lastError = "$s: $why") }
        log("$s failed: $why")
        choose()
    }

    private fun choose() {
        val order = listOf(preferred) + FALLBACK.filter { it != preferred }
        val next = order.firstOrNull { it !in failed && isAvailable(it) } ?: WazeStrategy.TILE
        _strategy.value = next
        _diagnostics.update { it.copy(preferred = preferred) }
        panel?.get()?.show(next)
        if (next == WazeStrategy.TILE) onStrategyWorked(WazeStrategy.TILE)
        if (next == WazeStrategy.FREEFORM) syncFreeform()
    }

    private fun isAvailable(s: WazeStrategy): Boolean {
        val why = when {
            s == WazeStrategy.TILE -> null
            !wazeInstalled -> "Waze is not installed"
            s == WazeStrategy.ACTIVITY_VIEW && Hidden.activityViewClass == null -> "ActivityView class missing"
            s == WazeStrategy.ACTIVITY_VIEW && !multiDisplaySupported() ->
                "no multi-display support (feature $FEATURE_MULTI_DISPLAY; deploy/install.sh --multidisplay)"
            s == WazeStrategy.FREEFORM && !freeformSupported() -> "freeform windows disabled (deploy/install.sh --freeform)"
            else -> null
        }
        if (why != null && reported.add("$s:$why")) log("$s unavailable: $why")
        return why == null
    }

    // Both only change with a reboot: asked once (warmUp does it off the main thread).
    private val multiDisplay: Boolean by lazy { context.packageManager.hasSystemFeature(FEATURE_MULTI_DISPLAY) }
    private val freeform: Boolean by lazy {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) ||
            Settings.Global.getInt(context.contentResolver, "enable_freeform_support", 0) != 0
    }

    private fun multiDisplaySupported(): Boolean = multiDisplay

    private fun freeformSupported(): Boolean = freeform

    /**
     * Freeform: our Home went in front of the Waze window (e.g. a tap on Home's left side focuses its task).
     * Called when the transparent panel itself is tapped or shown again; re-launches Waze over the panel.
     */
    internal fun reassertFreeform() {
        if (_strategy.value != WazeStrategy.FREEFORM) return
        freeformShownFor = null
        syncFreeform()
    }

    /** Freeform: (re)launch Waze into the panel rect, or bring our Home above it when the panel is hidden. */
    private fun syncFreeform() {
        val rect = bounds
        if (rect == null) {
            if (freeformShownFor != null) {
                freeformShownFor = null
                // Our fullscreen Home moves above the freeform stack, hiding Waze until the panel is back.
                start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(Packages.SELF)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), null)
            }
            return
        }
        if (rect == freeformShownFor) return
        val intent = launchIntent() ?: return onStrategyFailed(WazeStrategy.FREEFORM, "not installed")
        val options = ActivityOptions.makeBasic().setLaunchBounds(rect)
        if (!Hidden.setLaunchWindowingMode(options, WINDOWING_MODE_FREEFORM)) {
            return onStrategyFailed(WazeStrategy.FREEFORM, "setLaunchWindowingMode unavailable")
        }
        if (start(intent, options)) {
            freeformShownFor = Rect(rect)
            onStrategyWorked(WazeStrategy.FREEFORM)
        } else {
            onStrategyFailed(WazeStrategy.FREEFORM, "launch refused")
        }
    }

    private fun start(intent: Intent, options: ActivityOptions?): Boolean = try {
        context.startActivity(intent, options?.toBundle())
        true
    } catch (e: ActivityNotFoundException) {
        log("Launch failed: not found")
        false
    } catch (e: SecurityException) {
        log("Launch failed: ${e.javaClass.simpleName}")
        false
    }

    internal fun log(message: String) {
        Log.i(TAG, message)
        _diagnostics.update { it.copy(log = (it.log + message).takeLast(MAX_LOG)) }
    }

    private companion object {
        const val TAG = "WazeHost"
        const val PREFS = "waze_host"
        const val KEY_PREFERRED = "preferred"
        const val MAX_LOG = 20
        const val WINDOWING_MODE_FULLSCREEN = 1
        const val WINDOWING_MODE_FREEFORM = 5

        /** PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS (API 26). */
        const val FEATURE_MULTI_DISPLAY = "android.software.activities_on_secondary_displays"
        val FALLBACK = listOf(WazeStrategy.ACTIVITY_VIEW, WazeStrategy.FREEFORM, WazeStrategy.TILE)
    }
}
