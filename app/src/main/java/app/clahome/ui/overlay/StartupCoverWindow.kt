package app.clahome.ui.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.clahome.core.AppServices
import app.clahome.core.StartupCoverState
import app.clahome.ui.theme.Ink
import app.clahome.ui.theme.LocalInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The switch-on cover's window: full screen, TYPE_APPLICATION_OVERLAY (the platform-signed app holds
 * SYSTEM_ALERT_WINDOW), so it sits over every app (the stock launcher, the music app it reopens, Waze full screen)
 * from the wake until Home is ready underneath. Touchable, so a tap skips it and nothing reaches the apps below; not
 * focusable, so the car keys still go to the app in front. The stock call window and the camera come first: the
 * cover goes for a call or reverse ([app.clahome.system.StartupCover]). Owned by CarCoreService; main thread for the
 * window, [start] from anywhere. DEVICE-VERIFY: the z-order over ZLink and over the stock launcher's own windows.
 */
internal class StartupCoverWindow(
    private val context: Context,
    private val graph: AppServices,
    private val state: StateFlow<StartupCoverState?>,
    private val onSkip: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private var owner: OutsideOverlayWindow.OverlayOwner? = null
    private var failed = false

    fun start(scope: CoroutineScope) {
        scope.launch {
            state.map { it != null }.distinctUntilChanged().collect { up ->
                withContext(graph.env.dispatchers.main) { if (up) add() else remove() }
            }
        }
    }

    /** Removes the window (service destroyed). Main thread. */
    fun stop() {
        remove()
    }

    private fun add() {
        if (view != null || failed) return
        val o = OutsideOverlayWindow.OverlayOwner()
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val cover by state.collectAsStateWithLifecycle()
                val nightFlow = remember { graph.driving.state.map { it.night } }
                val night by nightFlow.collectAsStateWithLifecycle(false)
                val car by graph.carData.state.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalInk provides if (night) Ink.Night else Ink.Day) {
                    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { onSkip() }) }) {
                        cover?.let {
                            StartupCover(
                                state = it,
                                nowMs = graph.env.clock::nowMs,
                                wallMs = System.currentTimeMillis(),
                                is24h = DateFormat.is24HourFormat(context),
                                outsideTempC = car.outsideTempC,
                            )
                        }
                    }
                }
            }
        }
        o.resume()
        try {
            wm?.addView(v, params()) ?: return
        } catch (e: RuntimeException) {
            // BadTokenException / SecurityException: no overlay on this ROM; Home still recovers, just uncovered.
            Log.w(TAG, "Cover window unavailable: ${e.javaClass.simpleName}")
            failed = true
            o.destroy()
            return
        }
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

    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "CLA Home start-up cover"
    }

    private companion object {
        const val TAG = "StartupCover"
    }
}
