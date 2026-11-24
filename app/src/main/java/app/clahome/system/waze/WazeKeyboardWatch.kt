package app.clahome.system.waze

import android.content.Context
import android.util.Log
import android.view.Display
import android.view.inputmethod.InputMethodManager
import app.clahome.core.AppServices
import app.clahome.core.Packages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** When Waze's keyboard in our panel sends Waze full screen. Pure, so it is unit-tested. */
internal object WazeKeyboardRules {
    /**
     * Car test 2026-11-24: tapping Waze's own "Where to?" inside the panel opened the keyboard across the whole screen,
     * over Home, with Waze's search squeezed into the panel. Our search button already opens Waze full screen for its
     * search (REQUIREMENTS G3); the keyboard coming up for Waze in the panel now does the same. Only with our Home in
     * front, Waze the focused app and Waze in the panel (not already full screen).
     */
    fun goFullScreen(homeVisible: Boolean, focused: String?, wazeDisplays: Set<Int>?, imeHeightPx: Int?): Boolean =
        homeVisible && focused == Packages.WAZE && (imeHeightPx ?: 0) > 0 &&
            wazeDisplays != null && wazeDisplays.isNotEmpty() && Display.DEFAULT_DISPLAY !in wazeDisplays
}

/**
 * Watches for the keyboard while Waze sits in our panel ([WazeKeyboardRules]). Android 9 has no listener for another
 * app's keyboard, so this asks the input method service for the keyboard's visible height
 * (`InputMethodManager.getInputMethodWindowVisibleHeight`, hidden; the platform-signed app may call it) a few times a
 * second while our Home is in front, and reads the stacks only when a keyboard is up. Started once by CarCoreService.
 * DEVICE-VERIFY: Waze keeps its search open across the switch to full screen.
 */
internal class WazeKeyboardWatch(private val graph: AppServices) {
    private val context: Context get() = graph.env.context
    private val imm by lazy { context.getSystemService(InputMethodManager::class.java) }
    private val heightMethod by lazy {
        runCatching { InputMethodManager::class.java.getMethod("getInputMethodWindowVisibleHeight") }.getOrNull()
    }

    private fun imeHeightPx(): Int? = runCatching { heightMethod?.invoke(imm) as? Int }.getOrNull()

    fun start(scope: CoroutineScope) {
        if (heightMethod == null) {
            Log.w(TAG, "Keyboard height unreadable on this ROM: Waze's keyboard stays in the panel")
            return
        }
        scope.launch(graph.env.dispatchers.default) {
            while (isActive) {
                delay(CHECK_EVERY_MS)
                if (!graph.homeVisible.value) continue
                val ime = imeHeightPx() ?: continue
                if (ime <= 0) continue
                val focused = Hidden.focusedTopPackage()
                if (!WazeKeyboardRules.goFullScreen(true, focused, Hidden.displaysWithPackage(Packages.WAZE), ime)) continue
                Log.i(TAG, "Waze's keyboard came up in the panel (${ime}px): Waze full screen for its search")
                withContext(graph.env.dispatchers.main) { graph.waze.openSearch() }
                delay(AFTER_SWITCH_MS)
            }
        }
    }

    private companion object {
        const val TAG = "WazeKeyboard"
        const val CHECK_EVERY_MS = 400L

        /** The switch to full screen takes a moment; don't ask again meanwhile. */
        const val AFTER_SWITCH_MS = 3_000L
    }
}
