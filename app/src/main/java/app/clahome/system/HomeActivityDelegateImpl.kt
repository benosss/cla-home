package app.clahome.system

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.clahome.core.AppServices
import app.clahome.core.HomeActivityDelegate
import app.clahome.core.Page
import app.clahome.core.SourceHealth
import app.clahome.core.StockHooks

/**
 * Window setup and key handling for HomeActivity.
 *
 * The stock launcher re-injects knob keys as KeyEvents (DPAD 19-23, BACK 4) with
 * `Instrumentation.sendKeyDownUpSync`; we read the same keys from its log, so those duplicates are
 * swallowed while the log source is healthy. Injected events carry no FLAG_VIRTUAL_HARD_KEY, unlike the
 * navigation bar's BACK, which still works (as page back). BACK never finishes the HOME activity.
 */
internal class HomeActivityDelegateImpl(private val graph: AppServices) : HomeActivityDelegate {

    override fun onActivityCreated(activity: ComponentActivity, savedInstanceState: Bundle?) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        hideSystemBars(activity)
    }

    override fun onWindowFocusChanged(activity: ComponentActivity, hasFocus: Boolean) {
        if (hasFocus) hideSystemBars(activity)
    }

    /**
     * A HOME re-press goes to the Home page, except the KEYCODE_HOME the stock launcher injects itself when it
     * opens one of its screens or starts its MainService: then the page stays where it was (REQUIREMENTS G4).
     * [EXTRA_KEEP_PAGE] (our own StockFrontGuard bringing HOME back over a stock pop-up) also keeps the page. Any
     * app could send that extra; all it can do is leave the page as it is.
     */
    override fun onNewIntent(activity: ComponentActivity, intent: Intent) {
        if (!intent.hasCategory(Intent.CATEGORY_HOME)) return
        if ((graph.stockLauncher as? StockHooks)?.isInjectedHomeExpected() == true) return
        if (keepsPage(intent)) return
        graph.navigator.navigate(Page.HOME)
    }

    /** A malformed extras bundle (untrusted sender) reads as "no". */
    private fun keepsPage(intent: Intent): Boolean = try {
        intent.getBooleanExtra(EXTRA_KEEP_PAGE, false)
    } catch (e: RuntimeException) {
        false
    }

    override fun dispatchKeyEvent(activity: ComponentActivity, event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code !in DUPLICATED_KEYS) return false
        val fromNavBar = event.flags and KeyEvent.FLAG_VIRTUAL_HARD_KEY != 0
        if (code == KeyEvent.KEYCODE_BACK && (fromNavBar || !logHealthy())) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) graph.navigator.back()
            return true
        }
        // Injected duplicate of a key the input router already handled from the log.
        return logHealthy()
    }

    private fun logHealthy() = graph.carData.health.value.status == SourceHealth.Status.OK

    private fun hideSystemBars(activity: ComponentActivity) {
        WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        /** Boolean extra on a HOME intent: come to the front without switching to the Home page. */
        const val EXTRA_KEEP_PAGE = "app.clahome.extra.KEEP_PAGE"

        private val DUPLICATED_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_BACK,
        )
    }
}
