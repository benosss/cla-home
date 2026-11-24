package app.clahome.ui.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.clahome.core.AppServices
import app.clahome.core.OverlayEvent
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.ProvideMotion
import app.clahome.ui.motion.animateToLeading
import app.clahome.ui.motion.motionLayer
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.theme.Ink
import app.clahome.ui.theme.LocalInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the overlay window outside Home shows, and where; pure so the rules are unit-tested. */
internal object OutsideOverlayRules {
    /**
     * While another app is in front (Waze or CarPlay full screen are normal driving states, A12/B11/B12) the safety
     * banner (G1.2) and the volume pill (B8) must still be seen. The call card is left to the stock BT call window,
     * which the stock launcher shows over other apps (a second call UI would duplicate it; DEVICE-VERIFY).
     */
    fun shown(event: OverlayEvent?, homeVisible: Boolean, standby: Boolean): OverlayEvent? = when {
        homeVisible || standby -> null
        event is OverlayEvent.SafetyAlert || event is OverlayEvent.VolumeFeedback -> event
        else -> null
    }

    /**
     * Window rect in screen px (x, y, width, height): exactly the element, so it never covers more (G3). The safety
     * pill is centred on the screen, as on our pages without the map: over full-screen Waze that is the top centre,
     * clear of Waze's own next-turn card (top left) and its ETA bar (bottom).
     */
    fun bounds(event: OverlayEvent): IntArray = when (event) {
        is OverlayEvent.VolumeFeedback ->
            intArrayOf(OverlayGeometry.VOLUME_X, OverlayGeometry.VOLUME_TOP, OverlayGeometry.VOLUME_W, OverlayGeometry.VOLUME_H)
        else -> intArrayOf(
            OverlayGeometry.bannerX(wazeOnScreen = false),
            OverlayGeometry.BANNER_TOP,
            OverlayGeometry.BANNER_W,
            OverlayGeometry.BANNER_H,
        )
    }
}

/**
 * Fades [content] in once per overlay [kind] with the alert timing (legible within 150 ms, docs/MOTION.md); updates
 * of the same overlay (a new volume level) stay in place. The window is exactly the element's size, so nothing
 * travels here: it would be clipped at the window's edge. The window is removed at once when the overlay ends.
 */
@Composable
private fun FadeInOnce(kind: String, content: @Composable (Modifier) -> Unit) {
    val motion = LocalMotion.current
    key(kind) {
        val alpha = rememberMotionAnimatable(if (motion.mode == MotionMode.NONE) 1f else 0f)
        LaunchedEffect(Unit) { alpha.animateToLeading(1f, motion.alertFade()) }
        content(Modifier.motionLayer(alpha = { alpha.value }))
    }
}

/**
 * A small system overlay window (TYPE_APPLICATION_OVERLAY; the platform-signed app holds SYSTEM_ALERT_WINDOW) that
 * draws the safety banner and the volume pill while HomeActivity is not in front, with the same composables as the
 * in-app overlay layer. Not focusable and not touchable: it never takes input from Waze or CarPlay underneath.
 * Owned by CarCoreService. Main thread for the window; [start] may be called from anywhere.
 * DEVICE-VERIFY: the z-order over the freeform Waze window and over ZLink.
 */
internal class OutsideOverlayWindow(private val context: Context, private val graph: AppServices) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val shown = MutableStateFlow<OverlayEvent?>(null)
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private var failed = false

    fun start(scope: CoroutineScope) {
        scope.launch {
            combine(graph.overlays.visible, graph.homeVisible, graph.stockEvents.status.map { it.standby }) { e, home, standby ->
                OutsideOverlayRules.shown(e, home, standby)
            }.distinctUntilChanged().collect { e -> withContext(graph.env.dispatchers.main) { update(e) } }
        }
    }

    /** Removes the window (service destroyed). Main thread. */
    fun stop() {
        remove()
    }

    private fun update(event: OverlayEvent?) {
        shown.value = event
        if (event == null || failed) {
            remove()
            return
        }
        val params = params(OutsideOverlayRules.bounds(event))
        val current = view
        try {
            if (current == null) add(params) else wm?.updateViewLayout(current, params)
        } catch (e: RuntimeException) {
            // BadTokenException / SecurityException (no SYSTEM_ALERT_WINDOW on this ROM): stay inside our activity.
            Log.w(TAG, "Overlay window unavailable: ${e.javaClass.simpleName}")
            failed = true
            remove()
        }
    }

    private fun add(params: WindowManager.LayoutParams) {
        val o = OverlayOwner()
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val event by shown.collectAsStateWithLifecycle()
                val nightFlow = remember { graph.driving.state.map { it.night } }
                val night by nightFlow.collectAsStateWithLifecycle(false)
                // Its own composition root, so it gets the same motion rules as HomeActivity's UI.
                val driving = graph.driving.state.collectAsStateWithLifecycle()
                ProvideMotion(driving, graph.env.dispatchers.io) {
                    CompositionLocalProvider(LocalInk provides if (night) Ink.Night else Ink.Day) {
                        Box(Modifier.fillMaxSize()) {
                            when (val e = event) {
                                is OverlayEvent.SafetyAlert -> FadeInOnce(OverlayEvent.SafetyAlert.KEY) { SafetyBannerBody(e, it) }
                                is OverlayEvent.VolumeFeedback -> FadeInOnce(OverlayEvent.VolumeFeedback.KEY) { VolumePillBody(e, it) }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
        o.resume()
        wm?.addView(v, params) ?: return
        view = v
        owner = o
    }

    private fun remove() {
        val v = view ?: return
        view = null
        runCatching { wm?.removeViewImmediate(v) }
        owner?.destroy()
        owner = null
    }

    private fun params(b: IntArray) = WindowManager.LayoutParams(
        b[2],
        b[3],
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = b[0]
        y = b[1]
        title = "CLA Home overlay"
    }

    /** Lifecycle and saved-state owner for a ComposeView that lives in a window outside any activity. */
    internal class OverlayOwner : SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this).also { it.performRestore(null) }

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry

        fun resume() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private companion object {
        const val TAG = "OutsideOverlay"
    }
}
