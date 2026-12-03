package app.clahome.ui.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.clahome.core.AppServices
import app.clahome.core.CallState
import app.clahome.core.Packages
import app.clahome.system.waze.Hidden
import app.clahome.ui.motion.ProvideMotion
import app.clahome.ui.rememberTicker
import app.clahome.ui.theme.Ink
import app.clahome.ui.theme.LocalInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The window that holds [CallBarBody], over the stock call window ([CallBarGeometry]). TYPE_APPLICATION_OVERLAY sits
 * above the stock TYPE_PHONE window on Android 9 (and above our own activity and Waze), so it covers it everywhere:
 * on our pages and over Waze or CarPlay full screen. Touchable (Answer, Decline, Hang up) but never focusable, so it
 * takes no keys from what is underneath. Owned by CarCoreService. Main thread for the window; [start] from anywhere.
 */
internal class CallBarWindow(private val context: Context, private val graph: AppServices) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val call = MutableStateFlow<CallState>(CallState.Idle)
    private val stockInFront = MutableStateFlow(false)
    private var view: ComposeView? = null
    private var owner: OutsideOverlayWindow.OverlayOwner? = null
    private var failed = false

    fun start(scope: CoroutineScope) {
        // Only while a call is on: is the stock launcher in front (its phone screen has its own call controls)?
        scope.launch(graph.env.dispatchers.io) {
            graph.calls.state.map { it !is CallState.Idle }.distinctUntilChanged().collectLatest { inCall ->
                if (!inCall) {
                    stockInFront.value = false
                    return@collectLatest
                }
                while (true) {
                    stockInFront.value = Hidden.focusedTopPackage() == Packages.STOCK_LAUNCHER
                    delay(STOCK_CHECK_MS)
                }
            }
        }
        scope.launch {
            combine(
                graph.calls.state,
                graph.carData.state.map { it.reverseActive }.distinctUntilChanged(),
                graph.stockEvents.status.map { it.standby }.distinctUntilChanged(),
                stockInFront,
            ) { c, reverse, standby, stock -> if (CallBarRules.shown(c, reverse, standby, stock)) c else CallState.Idle }
                .distinctUntilChanged()
                .collect { c -> withContext(graph.env.dispatchers.main) { update(c) } }
        }
    }

    /** Removes the window (service destroyed). Main thread. */
    fun stop() {
        remove()
    }

    private fun update(c: CallState) {
        call.value = c
        if (c is CallState.Idle || failed) {
            remove()
            return
        }
        if (view != null) return
        try {
            add()
            CallBarState.shown.value = true
        } catch (e: RuntimeException) {
            // BadTokenException / SecurityException: the stock window stays, and Home keeps its own call card.
            Log.w(TAG, "Call bar window unavailable: ${e.javaClass.simpleName}")
            failed = true
            remove()
        }
    }

    private fun add() {
        val o = OutsideOverlayWindow.OverlayOwner()
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val c by call.collectAsStateWithLifecycle()
                val focused by CallBarState.focus.collectAsStateWithLifecycle()
                val nightFlow = remember { graph.driving.state.map { it.night } }
                val night by nightFlow.collectAsStateWithLifecycle(false)
                val driving = graph.driving.state.collectAsStateWithLifecycle()
                val now = rememberTicker(graph.env.clock::nowMs, 500L, active = c is CallState.Active)
                ProvideMotion(driving, graph.env.dispatchers.io) {
                    CompositionLocalProvider(LocalInk provides if (night) Ink.Night else Ink.Day) {
                        Box(Modifier.fillMaxSize()) {
                            CallBarBody(c, now, focused, onAnswer = graph.calls::answer, onHangUp = graph.calls::hangUp)
                        }
                    }
                }
            }
        }
        o.resume()
        val w = wm ?: return
        w.addView(v, params())
        view = v
        owner = o
    }

    private fun remove() {
        CallBarState.shown.value = false
        val v = view ?: return
        view = null
        runCatching { wm?.removeViewImmediate(v) }
        owner?.destroy()
        owner = null
    }

    private fun params() = WindowManager.LayoutParams(
        CallBarGeometry.W,
        CallBarGeometry.H,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = CallBarGeometry.X
        y = CallBarGeometry.Y
        title = "CLA Home call bar"
    }

    private companion object {
        const val TAG = "CallBar"
        const val STOCK_CHECK_MS = 1_000L
    }
}
