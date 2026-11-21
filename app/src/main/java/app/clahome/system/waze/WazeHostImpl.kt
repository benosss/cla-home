package app.clahome.system.waze

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.util.DisplayMetrics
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
internal class WazeHostImpl(
    private val graph: AppServices,
    private val events: WazeEventLog = WazeEventLog(),
) : WazeHost {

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

    /** Off the main thread at start-up: loads the preferences, the boot-constant feature flags and Waze's entry. */
    fun warmUp() {
        _diagnostics.update { it.copy(preferred = preferred) }
        multiDisplay
        freeform
        entryInfo()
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
            WazeStrategy.ACTIVITY_VIEW -> {
                val p = panel?.get()
                // Full screen: the route goes to the Waze the driver sees, not into the hidden panel.
                if (p != null && p.fullScreen) return start(intent, mainDisplayOptions())
                if (p?.startInEmbedded(intent) == true) return true
            }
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
     * Full screen (B11) without tearing the panel down: the embedded panel resizes its display to the screen and then
     * moves the Waze task to the main display, so the move doesn't change Waze's size ([WazeWindowMachine]); Home
     * puts it back the same way. Other strategies, or no embedded Waze yet: a plain launch on the main display.
     */
    override fun openFullScreen() {
        if (_strategy.value == WazeStrategy.ACTIVITY_VIEW && panel?.get()?.expand() == true) return
        moveToMain()
    }

    /**
     * The panel's search button: Waze full screen, where its own "Where to?" has room. Waze has no documented link that
     * opens its search screen empty (`waze://?q=` needs a query and starts a search for it), so this is full screen.
     */
    override fun openSearch() {
        log("Search: opening Waze full screen")
        openFullScreen()
    }

    /**
     * Waze onto the main display, full screen. Android 9 moves an existing task to the requested display
     * ("reparentToDisplay") instead of relaunching it, so its state is kept.
     */
    internal fun moveToMain() {
        val intent = launchIntent() ?: return log("Waze is not installed")
        freeformShownFor = null
        start(intent, mainDisplayOptions())
    }

    /** Out of the virtual display / freeform stack, onto the main display, full screen. */
    private fun mainDisplayOptions(): ActivityOptions = ActivityOptions.makeBasic().apply {
        launchDisplayId = Display.DEFAULT_DISPLAY
        Hidden.setLaunchWindowingMode(this, WINDOWING_MODE_FULLSCREEN)
    }

    /** The main display's real size in pixels (1920x720 on the unit). */
    internal fun screenSize(): Pair<Int, Int> = screenMetrics().let { it.widthPixels to it.heightPixels }

    /** The main display's density: what ActivityView gives its own display. */
    internal fun densityDpi(): Int = screenMetrics().densityDpi

    private fun screenMetrics(): DisplayMetrics {
        val dm = DisplayMetrics()
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION") // API 28 has no WindowMetrics
        if (display != null) display.getRealMetrics(dm) else dm.setTo(context.resources.displayMetrics)
        return dm
    }

    internal fun homeVisible(): Boolean = graph.homeVisible.value

    /** Our HOME back in front (Waze landed full screen instead of in the panel). */
    internal fun showOurHome() {
        start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(Packages.SELF)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), null)
    }

    // Called by the panel view.

    /**
     * The intent every start of Waze into the panel (and onto the main display) uses: Waze's MainActivity directly when
     * [WazeEntry] allows it, which skips the splash that moves Waze to the main display on a cold start, else the
     * launcher activity. The same one every time, so an existing Waze task is brought back, never stacked on. Null if
     * Waze isn't installed.
     */
    internal fun launchIntent(): Intent? {
        return when (WazeEntry.choose(entryInfo(), directRefused)) {
            WazeEntry.Kind.DIRECT -> Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName(Packages.WAZE, WazeEntry.MAIN_ACTIVITY))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            WazeEntry.Kind.LAUNCHER ->
                context.packageManager.getLaunchIntentForPackage(Packages.WAZE)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /** Logs which entry the panel's starts use, once per change ("Waze entry: MainActivity, no splash"). */
    internal fun noteEntry() {
        val described = WazeEntry.describe(entryInfo(), directRefused)
        if (described == entryLogged) return
        entryLogged = described
        log("Waze entry: $described")
    }

    internal fun isDirectEntry(intent: Intent): Boolean =
        intent.component?.packageName == Packages.WAZE && intent.component?.className == WazeEntry.MAIN_ACTIVITY

    /** Starting MainActivity directly failed (e.g. Permission Denial): the launcher activity from now on. */
    internal fun directEntryRefused(detail: String?) {
        if (directRefused) return
        directRefused = true
        warn("Waze MainActivity refused (${detail ?: "start failed"}); using the launcher activity")
    }

    @Volatile private var directRefused = false
    private var entryLogged: String? = null

    @Volatile private var entryCache: WazeEntry.Info? = null

    /** What the package manager says about Waze's MainActivity (read once it exists; a binder call). */
    private fun entryInfo(): WazeEntry.Info? {
        entryCache?.let { return it }
        val pm = context.packageManager
        val component = ComponentName(Packages.WAZE, WazeEntry.MAIN_ACTIVITY)
        val info = try {
            val a = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            val setting = pm.getComponentEnabledSetting(component)
            val disabled = setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                (setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && !a.enabled)
            WazeEntry.Info(exported = a.exported, enabled = !disabled, launchMode = a.launchMode)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        entryCache = info
        return info
    }

    internal fun onStrategyWorked(s: WazeStrategy) {
        val before = _diagnostics.value.active
        // The tile "works" as the last fallback: keep the reason the better strategies failed for the dump.
        _diagnostics.update { it.copy(active = s, lastError = if (s == WazeStrategy.TILE) it.lastError else null) }
        if (before != s) log("$s is working")
    }

    internal fun onStrategyFailed(s: WazeStrategy, why: String) {
        failed += s
        _diagnostics.update { it.copy(active = null, lastError = "$s: $why") }
        warn("$s failed: $why")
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
        warn("Launch failed: not found")
        false
    } catch (e: SecurityException) {
        warn("Launch failed: ${e.javaClass.simpleName}")
        false
    }

    /**
     * An event for logcat (Log.i: release builds strip Log.d) and the last [WazeEventLog.CAPACITY] in the diagnostics.
     * Fixed texts only: no route, place or account data.
     */
    internal fun log(message: String) {
        Log.i(TAG, message)
        record(message)
    }

    /** Like [log], for something that went wrong (Log.w). */
    internal fun warn(message: String) {
        Log.w(TAG, message)
        record(message)
    }

    @Synchronized
    private fun record(message: String) {
        val list = events.add(message)
        _diagnostics.update { it.copy(log = list) }
    }

    private companion object {
        const val TAG = "WazeHost"
        const val PREFS = "waze_host"
        const val KEY_PREFERRED = "preferred"
        const val WINDOWING_MODE_FULLSCREEN = 1
        const val WINDOWING_MODE_FREEFORM = 5

        /** PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS (API 26). */
        const val FEATURE_MULTI_DISPLAY = "android.software.activities_on_secondary_displays"
        val FALLBACK = listOf(WazeStrategy.ACTIVITY_VIEW, WazeStrategy.FREEFORM, WazeStrategy.TILE)
    }
}
