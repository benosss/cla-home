package app.clahome.system

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import app.clahome.HomeActivity
import app.clahome.car.StockControl
import app.clahome.core.AppServices
import app.clahome.core.Clock
import app.clahome.core.Packages
import app.clahome.core.StockEvent
import app.clahome.system.waze.Hidden
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the standby recovery reads and does on the unit; replaced by a recorder in tests. Every read is cheap and
 * safe off the main thread.
 */
internal interface WakeScreen {
    /** Package of the activity in front (the focused stack's top), or null if it can't be read. */
    fun topPackage(): String?

    /** Our HomeActivity is visible. */
    fun homeVisible(): Boolean

    fun standby(): Boolean

    fun callActive(): Boolean

    /** The reverse camera (a hardware layer) is up. */
    fun reverseActive(): Boolean

    /** When the owner last opened a stock screen through us, on the recovery's clock; null if never. */
    fun ownerStockRequestAtMs(): Long?

    /** Brings HomeActivity to the front, keeping its current page. */
    fun bringHomeToFront()

    /** Something plays on the unit now (a media session or the phone's Bluetooth audio). */
    fun musicPlaying(): Boolean

    /** Play on the last music app, in the background (the play key reaches it even when its process is gone). */
    fun resumeMusic()
}

/** Why the recovery did or didn't bring Home to the front, for the log and the tests. */
internal enum class WakeDecision {
    BROUGHT_HOME,
    NOT_ARMED,
    STANDBY,
    HOME_IN_FRONT,
    OTHER_APP_IN_FRONT,
    OWNER_OPENED_STOCK,
    CALL,
    REVERSE,
}

/**
 * Standby recovery (seen on the car 2026-11-22). At ACC off the stock launcher force-stops every non-stock task, ours
 * included, and shows its own Launcher; Android restarts our process at once, but the stock Launcher stays in front,
 * so after the next ACC on the owner sees the stock menu instead of CLA Home.
 *
 * Each wake arms ONE check, [SETTLE_MS] after the signal: the live ACC-on event (the stock launcher's
 * `<<<onWakeUp` line or the MCU `wakeUp` broadcast, which arrive with or right after `wakeUpFromAcc end`), or, when the
 * wake happened while our process was down, our process start finding the car already awake after a standby this boot
 * ([app.clahome.core.StockStatus.standbyBeforeStart]). The check brings
 * HomeActivity to the front, keeping its page, only when the stock launcher is what's in front, and never fights the
 * owner: not if they opened a stock screen through us in the last [OWNER_INTENT_MS], not during a call, not in
 * reverse, not in standby; and at most once per wake. It never disables or patches the stock launcher. Not
 * thread-safe: [WakeRecoveryRunner] drives it from one coroutine.
 *
 * The stock media restore (car test 2026-11-23): at boot and about 1.5 s after each wake the stock `recoverMedia`
 * reopens its last third-party media app full screen when music was playing at the ACC off (it once reopened the
 * unit's FM radio app at a cold start). [onMediaRestore] arms a check that also brings Home back over that app (not
 * over CarPlay), and the music it played resumes in the background.
 */
internal class WakeRecovery(private val clock: Clock, private val screen: WakeScreen) {
    private var armed = false

    /** The stock launcher is reopening its last media app: that app in front isn't the owner's choice. */
    private var restoring = false

    /** Music was playing at the ACC off (the restore says so) and hasn't been resumed yet. */
    private var resumePending = false

    /** ACC off: nothing to do until the next wake. */
    fun onStandby() {
        armed = false
        restoring = false
        resumePending = false
    }

    /** A wake signal: arms one check, due [SETTLE_MS] from now. */
    fun onWake() {
        armed = true
    }

    /** The stock `recoverMedia` line: arms a check, due [RESTORE_CHECKS_MS] from now; other values change nothing. */
    fun onMediaRestore(musicType: Int) {
        if (musicType != StockEvent.MediaRestore.THIRD_PARTY_APP) return
        armed = true
        restoring = true
        resumePending = true
    }

    /**
     * The armed check (call it [SETTLE_MS] after [onWake], or at each of [RESTORE_CHECKS_MS] after [onMediaRestore];
     * the last one [final]). Disarms whatever it decides, except that an early restore check that finds Home in
     * front stays armed: the reopened app may still be on its way. During a restore, the first check that finds Home
     * in front (or brings it there) resumes the music if nothing plays.
     */
    fun check(final: Boolean = true): WakeDecision {
        if (!armed) return WakeDecision.NOT_ARMED
        val decision = decide()
        val keepWaiting = !final && restoring && decision == WakeDecision.HOME_IN_FRONT
        if (!keepWaiting) {
            armed = false
            restoring = false
        }
        if (decision == WakeDecision.BROUGHT_HOME) screen.bringHomeToFront()
        if (resumePending && decision in RESUME_AFTER) {
            resumePending = false
            if (!screen.musicPlaying()) screen.resumeMusic()
        }
        if (!keepWaiting) resumePending = false
        return decision
    }

    private fun decide(): WakeDecision {
        if (screen.standby()) return WakeDecision.STANDBY
        if (screen.homeVisible()) return WakeDecision.HOME_IN_FRONT
        // Unreadable counts as the stock launcher: right after a wake every other app has just been force-stopped.
        // During a restore the app in front is the one the stock launcher reopened, except CarPlay (the phone's choice).
        val top = screen.topPackage()
        // Waze full screen at a wake is Android putting our embedded Waze back where it was at the ACC off (car test
        // 2026-11-24: the cover waited 20 s and lifted onto it): Home comes first, and the panel takes Waze back.
        if (top != null && top != Packages.STOCK_LAUNCHER && top != Packages.WAZE && (!restoring || top == Packages.ZLINK)) {
            return WakeDecision.OTHER_APP_IN_FRONT
        }
        val asked = screen.ownerStockRequestAtMs()
        if (asked != null && clock.nowMs() - asked < OWNER_INTENT_MS) return WakeDecision.OWNER_OPENED_STOCK
        if (screen.callActive()) return WakeDecision.CALL
        if (screen.reverseActive()) return WakeDecision.REVERSE
        return WakeDecision.BROUGHT_HOME
    }

    companion object {
        /** After the wake signal, let the stock launcher finish `wakeUpFromAcc` (about 1.5 s more) first. */
        const val SETTLE_MS = 2_000L

        /** A stock screen the owner opened through us this recently stays in front. */
        const val OWNER_INTENT_MS = 30_000L

        /** How long a process start waits for the ACC state to be rebuilt (log seed or the saved flag). */
        const val RESTORE_TIMEOUT_MS = 15_000L

        /**
         * After the stock `recoverMedia` line: an early check, then the final one. The reopened app is the focused
         * top within milliseconds (`startActivity` right after the line); its window can take seconds on a busy unit.
         */
        val RESTORE_CHECKS_MS = longArrayOf(3_000L, 8_000L)

        /** Only these end a restore with the music resumed (not in standby, a call, reverse, CarPlay or a stock screen). */
        private val RESUME_AFTER = setOf(WakeDecision.BROUGHT_HOME, WakeDecision.HOME_IN_FRONT)
    }
}

/**
 * Runs [WakeRecovery] for the process: the live ACC events, and once at process start (the car may have woken while
 * the stock launcher had us stopped). Started once by [CarCoreService] with its lifecycle scope; everything runs on one
 * background thread at a time (the stack read is a binder call), the activity start on the main thread.
 */
internal class WakeRecoveryRunner(private val graph: AppServices, private val screen: WakeScreen = AndroidWakeScreen(graph)) {
    private val recovery = WakeRecovery(graph.env.clock, screen)
    private var pending: Job? = null

    fun start(parent: CoroutineScope) {
        val scope = CoroutineScope(parent.coroutineContext + graph.env.dispatchers.default.limitedParallelism(1))
        scope.launch {
            // The process start counts as a wake only after a standby this boot that no running process of ours saw
            // end (the ACC state saved at the ACC off), and with the car awake once the ACC state is known. A crash or
            // a restart while the car is simply awake is not a wake: the owner's screen stays.
            val status = withTimeoutOrNull(WakeRecovery.RESTORE_TIMEOUT_MS) { graph.stockEvents.status.first { it.restored } }
            if (status != null && !status.standby && status.standbyBeforeStart) schedule(scope)
            else if (status != null && !status.standby) Log.d(TAG, "Process start while awake with no standby before it: no wake check")
        }
        scope.launch {
            graph.stockEvents.events.collect { event ->
                when (event) {
                    StockEvent.Standby -> {
                        pending?.cancel()
                        recovery.onStandby()
                    }
                    StockEvent.Wake -> schedule(scope)
                    is StockEvent.MediaRestore -> if (event.musicType == StockEvent.MediaRestore.THIRD_PARTY_APP) {
                        scheduleRestore(scope, event.musicType)
                    }
                    is StockEvent.Zlink -> Unit
                }
            }
        }
    }

    private fun schedule(scope: CoroutineScope) {
        recovery.onWake()
        pending?.cancel()
        pending = scope.launch {
            delay(WakeRecovery.SETTLE_MS)
            val decision = recovery.check()
            if (decision == WakeDecision.BROUGHT_HOME) Log.i(TAG, "Back in front after a standby/wake cycle")
            else Log.d(TAG, "Wake check: $decision")
        }
    }

    /** The stock launcher reopens its last media app: checks at each of [WakeRecovery.RESTORE_CHECKS_MS]. */
    private fun scheduleRestore(scope: CoroutineScope, musicType: Int) {
        recovery.onMediaRestore(musicType)
        pending?.cancel()
        pending = scope.launch {
            var waited = 0L
            val checks = WakeRecovery.RESTORE_CHECKS_MS
            for ((i, at) in checks.withIndex()) {
                delay(at - waited)
                waited = at
                val decision = recovery.check(final = i == checks.lastIndex)
                if (decision == WakeDecision.BROUGHT_HOME) Log.i(TAG, "Back in front over the stock media restore")
                else Log.d(TAG, "Restore check: $decision")
                if (decision != WakeDecision.HOME_IN_FRONT) break
            }
        }
    }

    private companion object {
        const val TAG = "WakeRecovery"
    }
}

/** [WakeScreen] on the unit. */
internal class AndroidWakeScreen(private val graph: AppServices) : WakeScreen {
    private val context: Context get() = graph.env.context

    override fun topPackage(): String? = Hidden.focusedTopPackage()

    override fun homeVisible(): Boolean = graph.homeVisible.value

    override fun standby(): Boolean = graph.stockEvents.status.value.standby

    override fun callActive(): Boolean = graph.calls.state.value.isActive

    override fun reverseActive(): Boolean = graph.carData.state.value.reverseActive

    override fun ownerStockRequestAtMs(): Long? = (graph.stockLauncher as? StockControl)?.lastStockScreenRequestAtMs

    override fun musicPlaying(): Boolean = graph.media.state.value?.isPlaying == true

    /**
     * The card's play: the session's transport, or the play/pause key to the last media-button receiver. Since
     * [StockMediaClaim] the stock launcher no longer reopens the music app at the wake, so the app it had force-stopped
     * at the ACC off is first started in the background ([MediaAppStarter]): a stopped app gets no media key.
     */
    override fun resumeMusic() {
        graph.env.scope.launch {
            val claimed = MediaAppStarter.lastClaimed(context)
            if (claimed != null && graph.media.state.value?.appPackage != claimed && MediaAppStarter.ensureRunning(graph, claimed)) {
                delay(MediaAppStarter.START_GRACE_MS)
            }
            withContext(graph.env.dispatchers.main) {
                if (graph.media.state.value?.isPlaying != true) graph.media.playPause()
            }
        }
    }

    /**
     * An explicit intent without CATEGORY_HOME: HomeActivity (singleTask) comes to the front and its onNewIntent
     * leaves the page alone (only a HOME press goes back to the Home page).
     */
    override fun bringHomeToFront() {
        graph.env.scope.launch {
            withContext(graph.env.dispatchers.main) {
                try {
                    context.startActivity(
                        Intent(context, HomeActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    )
                } catch (e: ActivityNotFoundException) {
                    Log.w(TAG, "HomeActivity not found")
                } catch (e: SecurityException) {
                    Log.w(TAG, "Not allowed to start HomeActivity")
                }
            }
        }
    }

    private companion object {
        const val TAG = "WakeRecovery"
    }
}
