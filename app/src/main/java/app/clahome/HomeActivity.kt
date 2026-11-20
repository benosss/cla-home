package app.clahome

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.clahome.core.HomeActivityDelegate
import app.clahome.core.StockHooks
import app.clahome.system.SystemModule
import app.clahome.ui.UiModule

/**
 * The HOME screen. Integrator-owned and intentionally thin: the UI comes from [UiModule.Root] and
 * everything else is delegated to the [HomeActivityDelegate] provided by [SystemModule].
 */
class HomeActivity : ComponentActivity() {

    private lateinit var delegate: HomeActivityDelegate

    private var safeMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (CrashGuard.isTripped(this)) {
            // This build kept crashing: the stock launcher is HOME until a different APK is installed.
            safeMode = true
            CrashGuard.handOverToStock(this)
            finish()
            return
        }
        val graph = appGraph
        graph.start()

        delegate = SystemModule.homeActivityDelegate(graph)
        lifecycle.addObserver(graph.homeVisibilityObserver)
        lifecycle.addObserver(delegate)
        delegate.onActivityCreated(this, savedInstanceState)

        setContent { UiModule.Root(graph) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (safeMode) return
        setIntent(intent)
        delegate.onNewIntent(this, intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (safeMode) return
        delegate.onWindowFocusChanged(this, hasFocus)
    }

    /**
     * After `main_close_screen` (rail long-press on Home, Settings "Screen off") the stock OS never switches the
     * backlight on again, so the first touch wakes it and is consumed (REQUIREMENTS B14). Car keys, incoming
     * calls, safety alerts and ACC on wake it from the car area.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (safeMode) return super.dispatchTouchEvent(ev)
        val hooks = appGraph.stockLauncher as? StockHooks
        if (hooks != null && hooks.screenOff.value) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) hooks.wakeScreen()
            return true // The whole gesture that woke the screen goes nowhere.
        }
        return super.dispatchTouchEvent(ev)
    }

    // Activity.dispatchKeyEvent is public framework API; lint flags it only because androidx.core's
    // ComponentActivity re-declares it with @RestrictTo.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (!safeMode && delegate.dispatchKeyEvent(this, event)) || super.dispatchKeyEvent(event)
}
