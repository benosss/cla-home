package app.clahome.system

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.StockHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.lang.reflect.Method

/** The decision behind [StockFrontGuard], pure so every exclusion is unit-tested. */
internal object StockFrontRules {
    /** The only component guarded: the stock launcher's own screen (its menu, "Air OFF" in its bottom bar). */
    val GUARDED = ComponentName(Packages.STOCK_LAUNCHER, "com.touchus.benchilauncher.Launcher")

    /** It must come to the front this soon after a climate change to count. */
    const val CLIMATE_WINDOW_MS = 2_000L

    /** A wheel or knob key this recent means the driver may have asked for a stock screen: leave it. */
    const val OWNER_INPUT_GRACE_MS = 5_000L

    /** At most one return per this interval, so the guard can never fight the stock launcher in a loop. */
    const val MIN_ACTION_INTERVAL_MS = 10_000L

    /** How often the front task is read during the window (one binder call). */
    const val POLL_MS = 200L

    enum class Decision {
        /** Something else is in front (or it can't be read). */
        NOT_GUARDED,
        OUTSIDE_WINDOW,

        /** Our Home wasn't in front when the climate changed (Waze or CarPlay full screen, a stock screen, ...). */
        HOME_WAS_NOT_IN_FRONT,

        /** One of our stock hooks (Car, Phone, Settings, the MainService watchdog) is running: that put it there. */
        STOCK_COMMAND,

        /** The driver used the wheel or knob just now. */
        OWNER_INPUT,
        RATE_LIMITED,
        RETURN_HOME,
    }

    /**
     * @param top the focused task's top activity (null = unreadable).
     * @param climateChangedAtMs when the climate last changed (null = not since start).
     * @param homeInFrontAtChange our Home was in front when it changed.
     * @param stockCommandInProgress our stock launcher expects its injected HOME, i.e. a stock command of ours runs.
     */
    fun decide(
        nowMs: Long,
        top: ComponentName?,
        climateChangedAtMs: Long?,
        homeInFrontAtChange: Boolean,
        stockCommandInProgress: Boolean,
        lastInputAtMs: Long?,
        lastActionAtMs: Long?,
    ): Decision = when {
        top != GUARDED -> Decision.NOT_GUARDED
        climateChangedAtMs == null || nowMs - climateChangedAtMs > CLIMATE_WINDOW_MS || nowMs < climateChangedAtMs -> Decision.OUTSIDE_WINDOW
        !homeInFrontAtChange -> Decision.HOME_WAS_NOT_IN_FRONT
        stockCommandInProgress -> Decision.STOCK_COMMAND
        lastInputAtMs != null && nowMs - lastInputAtMs < OWNER_INPUT_GRACE_MS -> Decision.OWNER_INPUT
        lastActionAtMs != null && nowMs - lastActionAtMs < MIN_ACTION_INTERVAL_MS -> Decision.RATE_LIMITED
        else -> Decision.RETURN_HOME
    }
}

/**
 * Keeps CLA Home in front when the stock launcher's screen pops up right after a climate change that nobody asked a
 * stock screen for (seen on the car: the climate switched on and off with the car's own buttons, then the stock menu
 * was in front of our HOME).
 *
 * In the decompiled stock launcher, a 0x03 climate frame (`CanboxParse.analyzeAirInfo` -> `MainService.onAirInfo`)
 * only updates its climate views and adds a 3-second bottom bar window (`ButtomView`, a TYPE_SYSTEM_ALERT window, no
 * activity); nothing on that path starts or fronts an activity, and there is no stock setting for it. So this guard
 * is deliberately narrow and changes nothing in the stock app:
 * - only the stock `Launcher` activity ([StockFrontRules.GUARDED]), only within [StockFrontRules.CLIMATE_WINDOW_MS]
 *   of a climate change, and only if our Home was in front when the climate changed;
 * - never while one of our stock hooks is running (the stock launcher expects its injected HOME then: Car, Phone,
 *   Settings and Bluetooth hooks, the MainService watchdog), never right after a wheel or knob key;
 * - at most once per [StockFrontRules.MIN_ACTION_INTERVAL_MS]; it brings our HOME back with the page unchanged.
 * Every time it sees the stock launcher in that window it logs what it decided (Log.i, fixed strings).
 */
internal class StockFrontGuard(
    private val graph: AppServices,
    private val topActivity: () -> ComponentName? = FocusedTask::topActivity,
    private val returnHome: (Context) -> Unit = ::bringHomeBack,
) {
    @Volatile private var lastInputAtMs: Long? = null

    @Volatile private var lastActionAtMs: Long? = null

    fun start(scope: CoroutineScope) {
        scope.launch(graph.env.dispatchers.default) {
            graph.input.events.collect { lastInputAtMs = graph.env.clock.nowMs() }
        }
        scope.launch(graph.env.dispatchers.default) {
            graph.carData.state.map { it.climate }.filterNotNull().distinctUntilChanged()
                .drop(1) // the first report after start is not a change
                .collectLatest {
                    val changedAt = graph.env.clock.nowMs()
                    // Only if we were in front: then the stock screen in front can only be a pop-up over us.
                    if (graph.homeVisible.value) watch(changedAt)
                }
        }
    }

    /** Reads the front task until the window closes; decides once, the first time the stock launcher is seen. */
    private suspend fun watch(changedAt: Long) {
        while (graph.env.clock.nowMs() - changedAt <= StockFrontRules.CLIMATE_WINDOW_MS) {
            val top = topActivity()
            if (top == StockFrontRules.GUARDED) {
                act(changedAt)
                return
            }
            delay(StockFrontRules.POLL_MS)
        }
    }

    private fun act(changedAt: Long) {
        val now = graph.env.clock.nowMs()
        val decision = StockFrontRules.decide(
            nowMs = now,
            top = StockFrontRules.GUARDED,
            climateChangedAtMs = changedAt,
            homeInFrontAtChange = true,
            stockCommandInProgress = (graph.stockLauncher as? StockHooks)?.isInjectedHomeExpected() == true,
            lastInputAtMs = lastInputAtMs,
            lastActionAtMs = lastActionAtMs,
        )
        when (decision) {
            StockFrontRules.Decision.RETURN_HOME -> {
                Log.i(TAG, "Stock launcher came to the front right after a climate change, unasked; back to Home")
                lastActionAtMs = now
                returnHome(graph.env.context)
            }
            StockFrontRules.Decision.STOCK_COMMAND -> Log.i(TAG, "Stock launcher in front after a climate change: our stock command runs; left alone")
            StockFrontRules.Decision.OWNER_INPUT -> Log.i(TAG, "Stock launcher in front after a climate change: a wheel or knob key just now; left alone")
            StockFrontRules.Decision.RATE_LIMITED -> Log.i(TAG, "Stock launcher in front after a climate change again: already returned once; left alone")
            else -> Unit
        }
    }

    private companion object {
        const val TAG = "StockFrontGuard"

        /** Our HOME back in front without changing the page it was on (G4), see HomeActivityDelegateImpl. */
        fun bringHomeBack(context: Context) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .setPackage(Packages.SELF)
                        .putExtra(HomeActivityDelegateImpl.EXTRA_KEEP_PAGE, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                )
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't bring Home back: ${e.javaClass.simpleName}")
            }
        }
    }
}

/**
 * The focused task's top activity through AOSP 9's hidden `IActivityManager.getFocusedStackInfo()` (needs
 * MANAGE_ACTIVITY_STACKS, which the app holds for the Waze panel). Null when the ROM won't say. The app is a
 * platform-signed system app on one fixed Android 9 ROM, so hidden-API restrictions don't apply; any failure reads
 * as "unknown" and the guard does nothing.
 */
@SuppressLint("PrivateApi")
internal object FocusedTask {
    private val activityManager: Any? by lazy {
        runCatching { Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null) }.getOrNull()
    }

    private val getFocusedStackInfo: Method? by lazy {
        runCatching { Class.forName("android.app.IActivityManager").getMethod("getFocusedStackInfo") }.getOrNull()
    }

    private val topActivityField by lazy {
        runCatching { Class.forName("android.app.ActivityManager\$StackInfo").getField("topActivity") }.getOrNull()
    }

    fun topActivity(): ComponentName? {
        val am = activityManager ?: return null
        val method = getFocusedStackInfo ?: return null
        val field = topActivityField ?: return null
        return try {
            field.get(method.invoke(am) ?: return null) as? ComponentName
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: RuntimeException) {
            null // SecurityException without the permission, or a ROM change.
        }
    }
}
