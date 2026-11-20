package app.clahome.car

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Broadcasts understood by the stock launcher. Always package-targeted, never implicit. */
internal object StockBroadcasts {
    private const val ACTION_ANALYTIC_CMD = "com.unibroad.voiceassistant.analyticCmd"
    private const val EXTRA_CMD = "analyticCmd"
    private const val EXTRA_ARG1 = "stringArg1"

    /** `VoiceAssistantConst.VALUE_CMD_OF_BLUETOOTH_ANWER_CALL`: arg1 "1" answers, anything else hangs up. */
    private const val CMD_ANSWER_OR_HANG_UP = 1015

    fun changeMenu(context: Context, menu: StockMenu) {
        context.sendBroadcast(
            Intent(StockMenu.ACTION)
                .setPackage(Packages.STOCK_LAUNCHER)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra(StockMenu.EXTRA_POS, menu.pos),
        )
    }

    /**
     * Answer / hang up through the stock BluetoothService's runtime receiver for voice-assistant commands
     * (`BluetoothService.assistantReceiver`, case 1015). Unprotected, so no permission is needed.
     */
    fun answerOrHangUp(context: Context, answer: Boolean) {
        context.sendBroadcast(
            Intent(ACTION_ANALYTIC_CMD)
                .setPackage(Packages.STOCK_LAUNCHER)
                .putExtra(EXTRA_CMD, CMD_ANSWER_OR_HANG_UP)
                .putExtra(EXTRA_ARG1, if (answer) "1" else "0"),
        )
    }
}

/**
 * Remote control of the stock launcher, and keeping its MainService (CAN/MCU link, BT, radio) alive.
 *
 * MainService is not exported and only the stock `Launcher` activity starts it (`Launcher.onCreate`);
 * `LauncherApplication.onCreate` doesn't, so a broadcast that merely wakes the process is not enough.
 * [ensureRunning] therefore starts that activity once, waits for CAN frames to appear in the log (which
 * proves MainService runs) and returns to our HOME. It only does so when the log has gone quiet, and at
 * most once per [MIN_RELAUNCH_INTERVAL_MS], because it briefly shows the stock screen.
 */
internal class StockLauncherImpl(private val graph: AppServices) : StockLauncher {

    private val context = graph.env.context
    private val mutex = Mutex()
    private var lastLaunchAtMs: Long? = null

    override fun changeMenu(menu: StockMenu) {
        StockBroadcasts.changeMenu(context, menu)
    }

    override fun ensureRunning() {
        graph.env.scope.launch {
            if (!mutex.tryLock()) return@launch // Already in progress.
            try {
                ensureRunningLocked()
            } finally {
                mutex.unlock()
            }
        }
    }

    private suspend fun ensureRunningLocked() {
        val clock = graph.env.clock
        if (logIsFresh()) return
        val last = lastLaunchAtMs
        if (last != null && clock.nowMs() - last < MIN_RELAUNCH_INTERVAL_MS) return

        val launchedAt = clock.nowMs()
        lastLaunchAtMs = launchedAt
        val launched = startActivity(
            Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName(Packages.STOCK_LAUNCHER, STOCK_LAUNCHER_ACTIVITY))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        if (!launched) return
        Log.i(TAG, "Started the stock launcher to bring up its MainService")
        val frame = withTimeoutOrNull(WAIT_FOR_SERVICE_MS) {
            graph.carData.health.first { (it.lastFrameAtMs ?: Long.MIN_VALUE) >= launchedAt }
        }
        if (frame == null) Log.w(TAG, "No CAN frames ${WAIT_FOR_SERVICE_MS}ms after starting the stock launcher")
        delay(SETTLE_MS)
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setPackage(Packages.SELF)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
    }

    private fun logIsFresh(): Boolean {
        val last = graph.carData.health.value.lastFrameAtMs ?: return false
        return graph.env.clock.nowMs() - last < FRESH_MS
    }

    private fun startActivity(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "Activity not found: ${intent.component ?: intent.`package`}")
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Not allowed to start ${intent.component ?: intent.`package`}")
        false
    }

    private companion object {
        const val TAG = "StockLauncher"
        const val STOCK_LAUNCHER_ACTIVITY = "com.touchus.benchilauncher.Launcher"
        const val FRESH_MS = 10_000L
        const val WAIT_FOR_SERVICE_MS = 6_000L
        const val SETTLE_MS = 400L
        const val MIN_RELAUNCH_INTERVAL_MS = 10 * 60_000L
    }
}
