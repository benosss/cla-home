package app.clahome.car

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import app.clahome.core.CameraView
import app.clahome.core.Clock
import app.clahome.core.Packages
import app.clahome.core.SourceHealth
import app.clahome.core.StockHooks
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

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

/** How the stock launcher handles each `changeMenu` command (decompiled `ChangeMenuReceiver` / `MainService`). */
internal val StockMenu.injectsHome: Boolean
    get() = when (this) {
        // Handled through MainService message 1036: inject KEYCODE_HOME, then Launcher.goToIcon 200 ms later.
        StockMenu.ORIGINAL, StockMenu.RADIO, StockMenu.PHONE, StockMenu.BT_MUSIC,
        StockMenu.INSTRUMENT, StockMenu.SETTINGS -> true
        // Sent straight to the MCU from the receiver.
        StockMenu.OPEN_360, StockMenu.CAMERA_LEFT, StockMenu.CAMERA_RIGHT, StockMenu.CAMERA_REAR,
        StockMenu.CAMERA_FRONT, StockMenu.CLOSE_360, StockMenu.CLOSE_SCREEN, StockMenu.OPEN_SCREEN -> false
    }

/**
 * The command switches a fragment or dialog inside the stock Launcher activity, so that must be in front
 * (`main_instrument` opens the stock meter page, `name_main_meter`, the same way).
 */
internal val StockMenu.showsStockScreen: Boolean
    get() = this == StockMenu.PHONE || this == StockMenu.BT_MUSIC || this == StockMenu.SETTINGS || this == StockMenu.INSTRUMENT

internal val StockMenu.opensCamera: Boolean
    get() = CameraView.entries.any { it.menu == this }

/** One step of carrying out a stock command. */
internal sealed interface StockStep {
    /** Start (or bring to front) the stock `Launcher` activity. */
    data object ShowStockLauncher : StockStep

    /** Bring our HOME activity back to the front. */
    data object ShowOurHome : StockStep

    data class Broadcast(val menu: StockMenu) : StockStep

    data class Wait(val ms: Long) : StockStep

    /** The stock launcher is about to inject KEYCODE_HOME: don't treat it as the user's (G4). */
    data class ExpectInjectedHome(val ms: Long) : StockStep
}

/**
 * Plans a `changeMenu` command. Pure, so the ordering rules are unit-tested.
 *
 * - **Priming**: `ChangeMenuReceiver` ignores every command while `LauncherApplication.launcherHandler` is
 *   null, and only `Launcher.onCreate` sets it. After a stock process (re)start, e.g. MainService restarted
 *   as a sticky service, that's the case even though CAN frames flow. So unless we know the Launcher ran
 *   in the current stock process ([primed]), start it first and give its onCreate time.
 * - **HOME injection**: commands handled via MainService message 1036 inject KEYCODE_HOME (we're HOME).
 * - **Stock screens** (phone, BT music, settings) live inside the stock Launcher activity, which is behind
 *   us after that injected HOME: bring it to the front once `goToIcon` (at +200 ms) has switched it.
 * - After priming for anything else, put our HOME back in front of the stock launcher we raised.
 */
internal object StockCommandPlanner {
    const val PRIME_MS = 1_500L
    const val HOME_GUARD_MS = 2_500L
    const val FRONT_DELAY_MS = 900L

    fun plan(menu: StockMenu, primed: Boolean): List<StockStep> = buildList {
        if (!primed) {
            // MainService.onCreate injects KEYCODE_HOME too if this is what starts it.
            add(StockStep.ExpectInjectedHome(PRIME_MS + HOME_GUARD_MS))
            add(StockStep.ShowStockLauncher)
            add(StockStep.Wait(PRIME_MS))
        }
        if (menu.injectsHome) add(StockStep.ExpectInjectedHome(HOME_GUARD_MS))
        add(StockStep.Broadcast(menu))
        when {
            menu.showsStockScreen -> {
                add(StockStep.Wait(FRONT_DELAY_MS))
                add(StockStep.ShowStockLauncher)
            }
            !primed -> {
                add(StockStep.Wait(FRONT_DELAY_MS))
                add(StockStep.ShowOurHome)
            }
        }
    }
}

/** What the input router and the overlay producer need from the stock launcher besides [StockLauncher]. */
internal interface StockControl : StockHooks {
    /** A 360° view we opened (not the reverse camera) is probably on screen. */
    val cameraViewOpen: Boolean

    /** Bring our HOME activity to the front (knob star while a stock screen or another app is in front). */
    fun showOurHome()

    /**
     * When (on the graph's clock, elapsedRealtime) the owner last asked for a stock screen (original screen, radio,
     * phone, BT music, settings, instrument) in this boot; null if never. Kept with the boot id, so it survives our
     * process being restarted (a crash, the low-memory killer). The standby recovery leaves such a screen in front.
     * May read storage the first time: call off the main thread.
     */
    val lastStockScreenRequestAtMs: Long?
}

/** The Android side of [StockLauncherImpl]; replaced by a recorder in tests. */
internal interface StockActions {
    fun broadcast(menu: StockMenu)

    /** Starts (or brings to front) the stock Launcher activity. False if it can't be started. */
    fun showStockLauncher(): Boolean

    fun showOurHome(): Boolean

    /** The stock pid whose Launcher we know has run, if remembered for this boot. */
    fun loadPrimedPid(): Int?

    fun savePrimedPid(pid: Int)

    /** The owner's last stock-screen request time ([StockControl.lastStockScreenRequestAtMs]) saved in this boot. */
    fun loadStockRequest(): Long? = null

    fun saveStockRequest(atMs: Long) = Unit
}

internal class AndroidStockActions(private val context: Context) : StockActions {
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    override fun broadcast(menu: StockMenu) = StockBroadcasts.changeMenu(context, menu)

    override fun showStockLauncher(): Boolean = start(
        Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(Packages.STOCK_LAUNCHER, STOCK_LAUNCHER_ACTIVITY))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
    )

    override fun showOurHome(): Boolean = start(
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setPackage(Packages.SELF)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
    )

    override fun loadPrimedPid(): Int? = runCatching {
        if (prefs.getString(KEY_BOOT_ID, null) == BootId.current) prefs.getInt(KEY_PID, 0).takeIf { it > 0 } else null
    }.getOrNull()

    /** Pids are only comparable within one boot: stored with the kernel's boot id (not the clock-derived boot time). */
    override fun savePrimedPid(pid: Int) {
        runCatching { prefs.edit().putInt(KEY_PID, pid).putString(KEY_BOOT_ID, BootId.current).apply() }
    }

    override fun loadStockRequest(): Long? = runCatching {
        if (prefs.getString(KEY_REQUEST_BOOT_ID, null) == BootId.current && prefs.contains(KEY_REQUEST_AT)) prefs.getLong(KEY_REQUEST_AT, 0L) else null
    }.getOrNull()

    /** elapsedRealtime values are only comparable within one boot: stored with the boot id. */
    override fun saveStockRequest(atMs: Long) {
        runCatching { prefs.edit().putLong(KEY_REQUEST_AT, atMs).putString(KEY_REQUEST_BOOT_ID, BootId.current).apply() }
    }

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        CarLog.w(TAG, "Activity not found: ${intent.component ?: intent.`package`}")
        false
    } catch (e: SecurityException) {
        CarLog.w(TAG, "Not allowed to start ${intent.component ?: intent.`package`}")
        false
    }

    private companion object {
        const val TAG = "StockLauncher"
        const val PREFS = "car_stock_launcher"
        const val KEY_PID = "primed_pid"
        const val KEY_BOOT_ID = "primed_boot_id"
        const val KEY_REQUEST_AT = "stock_request_at"
        const val KEY_REQUEST_BOOT_ID = "stock_request_boot_id"
        const val STOCK_LAUNCHER_ACTIVITY = "com.touchus.benchilauncher.Launcher"
    }
}

/**
 * Remote control of the stock launcher, and keeping its MainService (CAN/MCU link, BT, radio) alive.
 * Commands run one at a time, in order, on [scope]; every public method returns at once.
 *
 * MainService is not exported and only the stock `Launcher` activity starts it (`Launcher.onCreate`);
 * `LauncherApplication.onCreate` doesn't, so a broadcast that merely wakes the process is not enough.
 * [ensureRunning] therefore starts that activity once, waits for CAN frames to appear in the log (which
 * proves MainService runs) and returns to our HOME. Because that briefly covers the screen, it only does so:
 * - when no live stock log line has arrived for [FRESH_MS] (replayed lines never count, see [CarLogPipeline]);
 * - while our Home is in front and the car is parked ([mayInterrupt]): never over CarPlay, full-screen Waze or
 *   another app, never while driving; otherwise it waits for the next check;
 * - at most once per [MIN_RELAUNCH_INTERVAL_MS], and at most [MAX_FAILED_ATTEMPTS] times per process when no
 *   frames follow (READ_LOGS missing, CAN box unplugged, a firmware log-format change): then it gives up and says
 *   so in [stockServiceProblem] instead of flashing the stock screen every 10 minutes.
 *
 * @param health the car data source health (CAN frames in the log = MainService runs).
 * @param stockPid the stock launcher's process id from its log lines (see [CarLogPipeline.stockPid]).
 * @param mayInterrupt true while starting the stock Launcher may cover the screen (our Home in front, parked).
 * @param onHomeGuard told when an injected KEYCODE_HOME is expected, until when.
 */
internal class StockLauncherImpl(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val health: () -> StateFlow<SourceHealth>,
    private val stockPid: () -> StateFlow<Int?>,
    private val actions: StockActions,
    private val mayInterrupt: () -> Boolean = { true },
    private val onHomeGuard: (untilMs: Long) -> Unit = {},
) : StockLauncher, StockControl {

    private sealed interface Job {
        data class Menu(val menu: StockMenu) : Job
        data object EnsureRunning : Job
        data object OurHome : Job
    }

    private val jobs = Channel<Job>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val workerStarted = AtomicBoolean(false)

    @Volatile private var homeGuardUntilMs = Long.MIN_VALUE
    @Volatile private var primedPid: Int? = null
    private var primedLoaded = false
    @Volatile private var lastLaunchAtMs: Long? = null
    @Volatile private var cameraOpenedAtMs: Long? = null
    private val wakeQueued = AtomicBoolean(false)

    private val _screenOff = MutableStateFlow(false)
    override val screenOff: StateFlow<Boolean> = _screenOff.asStateFlow()

    private var failedAttempts = 0
    private val _problem = MutableStateFlow<String?>(null)
    override val stockServiceProblem: StateFlow<String?> = _problem.asStateFlow()

    override val cameraViewOpen: Boolean
        get() = cameraOpenedAtMs?.let { clock.nowMs() - it < CAMERA_TIMEOUT_MS } ?: false

    override fun isInjectedHomeExpected(): Boolean = clock.nowMs() < homeGuardUntilMs

    @Volatile private var stockRequestAtMs: Long? = null

    /** What an earlier process of this boot saved; read once, on first use (off the main thread). */
    private val savedStockRequestAtMs: Long? by lazy { actions.loadStockRequest() }

    override val lastStockScreenRequestAtMs: Long?
        get() = stockRequestAtMs ?: savedStockRequestAtMs

    override fun changeMenu(menu: StockMenu) {
        // Every menu that opens a stock screen comes from the owner's tap (Car page, Apps, Media, Settings, Phone).
        // Saved by the worker (off the main thread) so a restarted process still knows.
        if (menu.injectsHome) stockRequestAtMs = clock.nowMs()
        submit(Job.Menu(menu))
    }

    override fun ensureRunning() = submit(Job.EnsureRunning)

    override fun showOurHome() = submit(Job.OurHome)

    override fun wakeScreen() {
        if (_screenOff.value && wakeQueued.compareAndSet(false, true)) changeMenu(StockMenu.OPEN_SCREEN)
    }

    /** The 360° view is gone (the layer went back to Android, or we closed it). */
    fun onCameraClosed() {
        cameraOpenedAtMs = null
    }

    /** ACC off: any 360° view goes with it. A screen we switched off stays "off" until the wake. */
    fun onStandby() {
        cameraOpenedAtMs = null
    }

    /** ACC on: make sure a screen we switched off before standby comes back on. */
    fun onWake() {
        cameraOpenedAtMs = null
        wakeScreen()
    }

    private fun submit(job: Job) {
        if (workerStarted.compareAndSet(false, true)) {
            scope.launch {
                for (j in jobs) {
                    try {
                        run(j)
                    } catch (e: RuntimeException) {
                        CarLog.w(TAG, "Stock command failed: ${e.javaClass.simpleName}")
                    }
                }
            }
        }
        jobs.trySend(job)
    }

    private suspend fun run(job: Job) {
        if (!primedLoaded) {
            primedLoaded = true
            primedPid = actions.loadPrimedPid()
        }
        when (job) {
            is Job.Menu -> {
                if (job.menu.injectsHome) stockRequestAtMs?.let(actions::saveStockRequest)
                runMenu(job.menu)
            }
            Job.EnsureRunning -> ensureRunningNow()
            Job.OurHome -> actions.showOurHome()
        }
    }

    private suspend fun runMenu(menu: StockMenu) {
        val pid = stockPid().value
        val primed = pid != null && pid == primedPid
        for (step in StockCommandPlanner.plan(menu, primed)) {
            when (step) {
                StockStep.ShowStockLauncher -> actions.showStockLauncher()
                StockStep.ShowOurHome -> actions.showOurHome()
                is StockStep.Wait -> delay(step.ms)
                is StockStep.ExpectInjectedHome -> guardHome(step.ms)
                is StockStep.Broadcast -> {
                    if (!primed) markPrimed()
                    send(step.menu)
                }
            }
        }
    }

    private fun send(menu: StockMenu) {
        actions.broadcast(menu)
        when {
            menu == StockMenu.CLOSE_SCREEN -> _screenOff.value = true
            menu == StockMenu.OPEN_SCREEN -> {
                _screenOff.value = false
                wakeQueued.set(false)
            }
            menu == StockMenu.CLOSE_360 -> cameraOpenedAtMs = null
            menu.opensCamera -> cameraOpenedAtMs = clock.nowMs()
        }
    }

    /** The stock Launcher has run in the current stock process (we just started it). */
    private suspend fun markPrimed() {
        // If the stock process was not running, its first log line names the new process.
        val pid = stockPid().value ?: withTimeoutOrNull(WAIT_FOR_SERVICE_MS) { stockPid().first { it != null } }
        primedPid = pid
        // Remembered across our own restarts (same boot), so an app update doesn't flash the stock screen.
        if (pid != null) actions.savePrimedPid(pid)
    }

    private fun guardHome(ms: Long) {
        homeGuardUntilMs = maxOf(homeGuardUntilMs, clock.nowMs() + ms)
        onHomeGuard(homeGuardUntilMs)
    }

    private suspend fun ensureRunningNow() {
        if (logIsFresh()) {
            if (_problem.value != null) _problem.value = null
            failedAttempts = 0
            return
        }
        if (failedAttempts >= MAX_FAILED_ATTEMPTS) return
        if (!mayInterrupt()) return
        val last = lastLaunchAtMs
        if (last != null && clock.nowMs() - last < MIN_RELAUNCH_INTERVAL_MS) return

        val launchedAt = clock.nowMs()
        lastLaunchAtMs = launchedAt
        // MainService.onCreate injects KEYCODE_HOME when it starts; we also return HOME ourselves below.
        guardHome(WAIT_FOR_SERVICE_MS + SETTLE_MS + HOME_RETURN_GUARD_MS)
        if (!actions.showStockLauncher()) return
        CarLog.i(TAG, "Started the stock launcher to bring up its MainService")
        val frame = withTimeoutOrNull(WAIT_FOR_SERVICE_MS) {
            health().first { (it.lastFrameAtMs ?: Long.MIN_VALUE) >= launchedAt }
        }
        if (frame == null) {
            failedAttempts++
            CarLog.w(TAG, "No CAN frames ${WAIT_FOR_SERVICE_MS}ms after starting the stock launcher ($failedAttempts/$MAX_FAILED_ATTEMPTS)")
            if (failedAttempts >= MAX_FAILED_ATTEMPTS) {
                _problem.value = "No car data after starting the stock launcher $MAX_FAILED_ATTEMPTS times; stopped trying"
            }
        } else {
            failedAttempts = 0
            _problem.value = null
        }
        markPrimed()
        delay(SETTLE_MS)
        guardHome(HOME_RETURN_GUARD_MS)
        actions.showOurHome()
    }

    private fun logIsFresh(): Boolean {
        val last = health().value.lastFrameAtMs ?: return false
        return clock.nowMs() - last < FRESH_MS
    }

    companion object {
        private const val TAG = "StockLauncher"
        const val FRESH_MS = 10_000L
        const val WAIT_FOR_SERVICE_MS = 6_000L
        const val SETTLE_MS = 400L
        const val HOME_RETURN_GUARD_MS = 1_500L
        const val MIN_RELAUNCH_INTERVAL_MS = 10 * 60_000L

        /** Relaunches with no CAN frames afterwards before the watchdog gives up for this process. */
        const val MAX_FAILED_ATTEMPTS = 2

        /** Forget a 360° view we opened after this long, in case its close was never seen. */
        const val CAMERA_TIMEOUT_MS = 10 * 60_000L
    }
}
