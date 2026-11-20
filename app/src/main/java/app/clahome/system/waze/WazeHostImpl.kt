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
    private var freeformShownFor: Rect? = null

    val wazeInstalled: Boolean
        get() = try {
            context.packageManager.getPackageInfo(Packages.WAZE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    fun warmUp() {
        _diagnostics.update { it.copy(preferred = preferred) }
    }

    override fun setPreferredStrategy(strategy: WazeStrategy) {
        prefs.edit().putString(KEY_PREFERRED, strategy.name).apply()
        failed.clear()
        log("Preferred strategy set to $strategy")
        choose()
    }

    override fun createPanelView(context: Context): View {
        val view = WazePanelView(context, this)
        panel = WeakReference(view)
        choose()
        return view
    }

    override fun setPanelBounds(rectPx: Rect?) {
        if (rectPx == bounds) return
        bounds = rectPx?.let(::Rect)
        if (_strategy.value == WazeStrategy.FREEFORM) syncFreeform()
    }

    override fun openFullScreen() {
        val intent = launchIntent() ?: return log("Waze is not installed")
        panel?.get()?.releaseEmbedded()
        freeformShownFor = null
        val options = ActivityOptions.makeBasic()
        // Out of the virtual display / freeform stack, onto the main display, full screen.
        options.launchDisplayId = Display.DEFAULT_DISPLAY
        Hidden.setLaunchWindowingMode(options, WINDOWING_MODE_FULLSCREEN)
        start(intent, options)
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

    private fun isAvailable(s: WazeStrategy): Boolean = when {
        s == WazeStrategy.TILE -> true
        !wazeInstalled -> false
        s == WazeStrategy.ACTIVITY_VIEW -> Hidden.activityViewClass != null
        else -> freeformSupported()
    }

    private fun freeformSupported(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) ||
            Settings.Global.getInt(context.contentResolver, "enable_freeform_support", 0) != 0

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
        val FALLBACK = listOf(WazeStrategy.ACTIVITY_VIEW, WazeStrategy.FREEFORM, WazeStrategy.TILE)
    }
}
