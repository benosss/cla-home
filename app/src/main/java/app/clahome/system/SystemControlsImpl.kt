package app.clahome.system

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.QuickToggles
import app.clahome.core.StockEvent
import app.clahome.core.StockHooks
import app.clahome.core.StockMenu
import app.clahome.core.SystemControls
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Pure rules behind [SystemControlsImpl], unit-tested. */
internal object ControlRules {
    /** Stock menu commands that open a page inside the stock `Launcher` activity (VOICE_WAKEUP_MENU path). */
    val UI_MENUS = setOf(StockMenu.SETTINGS, StockMenu.PHONE, StockMenu.BT_MUSIC, StockMenu.INSTRUMENT)

    /** MainService injects HOME, waits 200 ms, then opens the page; bring the stock Launcher up after that. */
    const val BRING_TO_FRONT_DELAY_MS = 650L

    /** ZLink coming up within this window after a phone connects, without a tap, is treated as an auto-launch. */
    const val ZLINK_CONNECT_GUARD_MS = 60_000L

    /** A tap on the CarPlay tile allows ZLink to come up for this long. */
    const val ZLINK_TAP_GRACE_MS = 20_000L

    /**
     * ZLink's status broadcast can be sent by any app (it is a normal app, so the sender can't be checked): at most
     * one "back to Home" per this interval, so a spoofed CONNECTED/ENTER pair can't keep pulling Home over CarPlay
     * or full-screen Waze.
     */
    const val ZLINK_SEND_BACK_MIN_INTERVAL_MS = 5 * 60_000L

    fun isZlinkShown(status: String) = status == "MAIN_PAGE_SHOW" || status == "ENTER"

    /** True if ZLink just showed itself without the user asking (B12: CarPlay opens only when tapped). */
    fun isUnrequestedZlink(nowMs: Long, connectedAtMs: Long?, lastTapAtMs: Long?): Boolean {
        val connected = connectedAtMs ?: return false
        if (nowMs - connected > ZLINK_CONNECT_GUARD_MS) return false
        val tap = lastTapAtMs
        return tap == null || nowMs - tap > ZLINK_TAP_GRACE_MS
    }

    /** True if an unrequested ZLink may be sent back now (rate limit, see [ZLINK_SEND_BACK_MIN_INTERVAL_MS]). */
    fun maySendBack(nowMs: Long, lastSentBackAtMs: Long?): Boolean =
        lastSentBackAtMs == null || nowMs - lastSentBackAtMs >= ZLINK_SEND_BACK_MIN_INTERVAL_MS
}

/**
 * [SystemControls]: stock screens in front of our HOME (B13, B15 and the phone / BT pages), screen off (B14),
 * CarPlay (B12) and the Home quick controls (Wi-Fi, mobile data, phone Bluetooth). Fire-and-forget from any thread.
 */
internal class SystemControlsImpl(private val graph: AppServices) : SystemControls {

    private val context: Context = graph.env.context
    private val started = AtomicBoolean(false)

    @Volatile private var lastCarPlayTapAtMs: Long? = null

    @Volatile private var zlinkConnectedAtMs: Long? = null

    @Volatile private var zlinkSentBackAtMs: Long? = null
    private var wakeJob: Job? = null

    /** Wi-Fi, mobile data and the phone's Bluetooth for the Home quick-controls panel. */
    override val quickToggles: QuickToggles by lazy { QuickTogglesImpl(graph) }

    /** Called once from SystemModule.start. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        graph.env.scope.launch {
            graph.stockEvents.events.collect { e ->
                if (e !is StockEvent.Zlink) return@collect
                val now = graph.env.clock.nowMs()
                when {
                    e.status == "CONNECTED" -> zlinkConnectedAtMs = now
                    e.status == "DISCONNECT" -> zlinkConnectedAtMs = null
                    ControlRules.isZlinkShown(e.status) &&
                        ControlRules.isUnrequestedZlink(now, zlinkConnectedAtMs, lastCarPlayTapAtMs) &&
                        // A CarPlay the driver started from its tile may take longer than the tap grace to connect.
                        !graph.carPlay.isUserSession() -> {
                        zlinkConnectedAtMs = null // Only the first auto-launch after a connect is sent back.
                        if (ControlRules.maySendBack(now, zlinkSentBackAtMs)) {
                            Log.i(TAG, "CarPlay came up on its own after the phone connected; back to Home")
                            zlinkSentBackAtMs = now
                            bringOurHomeToFront()
                        }
                    }
                }
            }
        }
    }

    override fun openStockScreen(menu: StockMenu) {
        graph.stockLauncher.changeMenu(menu)
        // The car area's stock launcher (it implements StockHooks) already primes the stock Launcher, guards
        // the injected HOME and brings the stock screen to the front: doing it here too would do it twice.
        if (menu !in ControlRules.UI_MENUS || graph.stockLauncher is StockHooks) return
        graph.env.scope.launch {
            delay(ControlRules.BRING_TO_FRONT_DELAY_MS)
            withContext(graph.env.dispatchers.main) {
                start(
                    Intent(Intent.ACTION_MAIN)
                        .setComponent(ComponentName(Packages.STOCK_LAUNCHER, STOCK_LAUNCHER_ACTIVITY))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                )
            }
        }
    }

    override fun screenOff() {
        graph.stockLauncher.closeScreen()
        // The car area's stock launcher tracks the screen-off itself and wakes it on any car key, a touch
        // (HomeActivity), an incoming call, a safety alert and ACC on (StockHooks). Without it, a safety net:
        // the next wheel or knob input turns the backlight back on.
        if (graph.stockLauncher is StockHooks) return
        synchronized(this) {
            wakeJob?.cancel()
            wakeJob = graph.env.scope.launch {
                graph.input.events.first()
                graph.stockLauncher.changeMenu(StockMenu.OPEN_SCREEN)
            }
        }
    }

    override fun isCarPlayAvailable(): Boolean = carPlayIntent() != null

    override fun openCarPlay(): Boolean {
        val intent = carPlayIntent() ?: return false
        lastCarPlayTapAtMs = graph.env.clock.nowMs()
        return start(intent)
    }

    /** Same flags the stock launcher uses for ZLink (NEW_TASK | RESET_TASK_IF_NEEDED). Null while hidden. */
    private fun carPlayIntent(): Intent? =
        context.packageManager.getLaunchIntentForPackage(Packages.ZLINK)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    private fun bringOurHomeToFront() {
        start(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setPackage(Packages.SELF)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
    }

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        Log.w(TAG, "Activity not found: ${intent.component?.flattenToShortString() ?: intent.`package`}")
        false
    } catch (_: SecurityException) {
        Log.w(TAG, "Not allowed to start ${intent.component?.flattenToShortString() ?: intent.`package`}")
        false
    }

    private companion object {
        const val TAG = "SystemControls"
        const val STOCK_LAUNCHER_ACTIVITY = "com.touchus.benchilauncher.Launcher"
    }
}
