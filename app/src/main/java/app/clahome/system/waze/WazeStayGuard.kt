package app.clahome.system.waze

import android.content.pm.ActivityInfo

/**
 * Keeps Waze on our panel's display after it got there (REQUIREMENTS C1, B11). Pure logic; [WazePanelView] reads the
 * stacks and runs the decisions.
 *
 * Seen on the car (cold start): our start put Waze's splash (`FreeMapAppActivity`) on the panel's display, the landing
 * check saw it there ("ACTIVITY_VIEW is working"), and 0.8 s later the splash started `MainActivity`, which Android 9
 * placed in a new fullscreen stack on the main display (`am_focused_stack [0,7,6,launchToSide]`). Waze kept the
 * panel's 728x672 configuration there, so it drew stretched with the right third black, over our Home, until HOME was
 * pressed. So, after every start into the panel, Waze is checked for [windowMs] (every [checkEveryMs]), and on every
 * task-stack change Android reports: if it is on the main display and the owner didn't ask for full screen, it comes
 * back the size-neutral way ([WazeWindowMachine.adoptFromMain]), also while our Home is hidden behind it.
 *
 * Seen on the car again (2026-11-23, after an ACC off/on where the stock launcher force-stopped Waze), three more rules:
 *
 * - **Cold-start hold** ([coldHoldMs]): moving Waze between displays before its `MainActivity` has added its first
 *   window crashes it (`BadTokenException: Unable to add window`: the plain re-start 3.6 s into the cold start did
 *   exactly that). After a start that found no Waze task (a cold start, [isColdStart]) nothing moves Waze for
 *   [coldHoldMs]: the pull waits ([Decision.Wait], not counted), and so does the landing policy's re-start
 *   ([holdRemainingMs]).
 * - **Home first** ([Decision.PullBack.showHome]): a start into our display does nothing while Waze's task is the top
 *   of the focused stack on the main display (Android 9 moves a reused task to the requested display only when it
 *   isn't already in front). Eight pulls went nowhere until the owner pressed HOME, then one start brought Waze back in
 *   1 s. So when Waze covers our Home, the pull brings our Home to the front first.
 * - **No giving up while Waze covers Home:** the periodic check keeps running while Waze sits over our Home ([armed]),
 *   and the pulls go on with a growing pause ([coverBackoffMs]) instead of stopping after [maxPulls], up to
 *   [maxPullsPerWake] in all per wake (counted since the panel was built, [reset], or Waze last cold-started).
 *
 * It never acts while the owner's full screen is up (the expand or search button), while a return is already running,
 * or while a fresh start is still being checked ([WazeLaunchPolicy] decides then). With Waze not covering our Home
 * (behind another app), pull-backs are spaced at least [minIntervalMs] apart and capped at [maxPulls] within [resetMs],
 * so it can never fight Waze in a loop.
 */
internal class WazeStayGuard(
    private val windowMs: Long = WINDOW_MS,
    private val minIntervalMs: Long = MIN_PULL_INTERVAL_MS,
    private val maxPulls: Int = MAX_PULLS,
    private val resetMs: Long = PULL_RESET_MS,
    private val coldHoldMs: Long = COLD_START_HOLD_MS,
    private val coverBackoffMs: List<Long> = COVER_BACKOFF_MS,
    private val maxPullsPerWake: Int = MAX_PULLS_PER_WAKE,
) {
    sealed interface Decision {
        data object Stay : Decision

        /** Bring Waze back into the panel now; [showHome]: bring our Home to the front first (Waze covers it). */
        data class PullBack(val why: String, val showHome: Boolean = false) : Decision

        /**
         * Waze is still starting: it is pulled back once the cold-start hold is over (logged once per cold start).
         * [showHome]: meanwhile our Home comes to the front over it (that doesn't move Waze, so it is safe).
         */
        data class Wait(val why: String, val showHome: Boolean = false) : Decision

        /** Waze keeps leaving: stop pulling (logged once). Home shown again still brings it back. */
        data class Leave(val why: String) : Decision
    }

    private var armedUntilMs = Long.MIN_VALUE
    private var pulls = 0
    private var lastPullAtMs: Long? = null
    private var gaveUp = false

    /** Pulls in this wake (since the panel was built or Waze last cold-started), never reset by time. */
    private var wakePulls = 0
    private var wakeGaveUp = false

    /** When the cold start being held was sent (null: none). */
    private var coldStartAtMs: Long? = null
    private var holdLogged = false
    private var holdHomeShown = false

    /** The last check saw Waze on the main display over our Home and we haven't given up: keep checking. */
    private var watching = false

    /**
     * A start of Waze into the panel was sent at [nowMs]: watch it for the next [windowMs]. [cold]: Waze had no task
     * before it ([isColdStart]); a cold start still being held keeps its original time.
     */
    fun onStartedInPanel(nowMs: Long, cold: Boolean = false) {
        armedUntilMs = nowMs + windowMs
        val since = coldStartAtMs
        if (cold && (since == null || nowMs - since >= coldHoldMs)) {
            coldStartAtMs = nowMs
            holdLogged = false
            holdHomeShown = false
            // Waze starting from nothing (after ACC off the stock launcher force-stops it): a new wake's budget.
            wakePulls = 0
            wakeGaveUp = false
        }
    }

    /** How long Waze must still be left where it is (0: free to move). The landing policy's re-starts wait too. */
    fun holdRemainingMs(nowMs: Long): Long {
        val since = coldStartAtMs ?: return 0L
        return (since + coldHoldMs - nowMs).coerceAtLeast(0L)
    }

    /**
     * The periodic check runs while this is true: for [windowMs] after a start, during a cold-start hold, and while
     * Waze covers our Home (until it is back or we gave up). Task-stack events are checked at any time.
     */
    fun armed(nowMs: Long): Boolean = nowMs <= armedUntilMs || holdRemainingMs(nowMs) > 0 || watching

    val checkEveryMs: Long get() = CHECK_EVERY_MS

    /** A new panel (one wake): every count and hold starts over. */
    fun reset() {
        armedUntilMs = Long.MIN_VALUE
        pulls = 0
        lastPullAtMs = null
        gaveUp = false
        wakePulls = 0
        wakeGaveUp = false
        coldStartAtMs = null
        holdLogged = false
        holdHomeShown = false
        watching = false
    }

    /**
     * @param where where the stacks say Waze is ([classifyLanding]).
     * @param ownerFullScreen the owner asked for full screen ([WazeWindowMachine.fullScreen]).
     * @param returning a return into the panel is running ([WazeWindowMachine.busy]).
     * @param verifying a start is still being checked by the landing policy.
     * @param coversHome Waze is in front on the main display with our Home hidden behind it.
     */
    fun check(
        nowMs: Long,
        where: Landing,
        ownerFullScreen: Boolean,
        returning: Boolean,
        verifying: Boolean,
        coversHome: Boolean = false,
    ): Decision {
        val last = lastPullAtMs
        if (last != null && nowMs - last > resetMs) {
            pulls = 0
            gaveUp = false
        }
        val covering = where == Landing.MAIN && coversHome && !ownerFullScreen
        watching = covering && !wakeGaveUp
        val hold = holdRemainingMs(nowMs)
        return when {
            where != Landing.MAIN || ownerFullScreen || returning || verifying -> Decision.Stay
            hold > 0 -> {
                // Logged once per cold start; again once if Waze covers our Home only later in the hold.
                val first = !holdLogged
                val home = covering && !holdHomeShown
                holdLogged = true
                if (home) holdHomeShown = true
                if (first || home) {
                    Decision.Wait("Waze is still starting; bringing it into the panel in ${(hold + 999) / 1000} s", showHome = home)
                } else {
                    Decision.Stay
                }
            }
            wakePulls >= maxPullsPerWake -> if (wakeGaveUp) {
                Decision.Stay
            } else {
                wakeGaveUp = true
                watching = false
                Decision.Leave("Waze keeps leaving the panel ($wakePulls times); it comes back when Home is shown")
            }
            !covering && pulls >= maxPulls -> if (gaveUp) {
                Decision.Stay
            } else {
                gaveUp = true
                Decision.Leave("Waze keeps leaving the panel ($pulls times); leaving it to the periodic check")
            }
            last != null && nowMs - last < pauseBeforeNextPull(covering) -> Decision.Stay
            else -> {
                pulls++
                wakePulls++
                lastPullAtMs = nowMs
                if (covering) {
                    Decision.PullBack("Waze is full screen over Home; bringing it back into the panel", showHome = true)
                } else {
                    Decision.PullBack("Waze left the panel for the main display; bringing it back")
                }
            }
        }
    }

    /** Over our Home: a growing pause ([coverBackoffMs]) instead of a cap. Otherwise the fixed [minIntervalMs]. */
    private fun pauseBeforeNextPull(covering: Boolean): Long =
        if (covering && pulls > 0) coverBackoffMs[(pulls - 1).coerceAtMost(coverBackoffMs.lastIndex)] else minIntervalMs

    companion object {
        /** A cold Waze start: splash, init, then MainActivity, within a few seconds; 20 s leaves a wide margin. */
        const val WINDOW_MS = 20_000L
        const val CHECK_EVERY_MS = 1_000L

        /** A full return (resize, move, landing check, shrink) takes about 1.5 s. */
        const val MIN_PULL_INTERVAL_MS = 3_000L
        const val MAX_PULLS = 4
        const val PULL_RESET_MS = 60_000L

        /**
         * After a cold start Waze isn't moved for this long. On the car its MainActivity added its first window 4.9 s
         * after our start (moved 3.6 s in, it crashed), and Waze logged its own start-up as done 9.7 s after our start.
         */
        const val COLD_START_HOLD_MS = 12_000L

        /** Pauses between pulls while Waze covers our Home (after the 1st, the 2nd, ...; the last one repeats). */
        val COVER_BACKOFF_MS = listOf(3_000L, 5_000L, 10_000L, 20_000L, 30_000L)

        /** About 4 minutes of pulls in all with [COVER_BACKOFF_MS]; after that only Home shown brings Waze back. */
        const val MAX_PULLS_PER_WAKE = 12

        /** Task-stack events come in bursts (moved to front, stack changed): one check per burst. */
        const val EVENT_DEBOUNCE_MS = 150L

        /** A start that found no Waze task (or couldn't tell, with Home in front) is a cold start of Waze. */
        fun isColdStart(before: Landing): Boolean = before == Landing.NOWHERE || before == Landing.UNKNOWN_HOME_VISIBLE
    }
}

/**
 * Which Waze activity our starts use. Waze's launcher activity is a splash (`FreeMapAppActivity`) that starts
 * `MainActivity` itself, and Android 9 doesn't let Waze (not `allowEmbedded`) put that on our display, so it lands on
 * the main display. Starting [MAIN_ACTIVITY] directly avoids the splash, but only if Waze exports it (we aren't the
 * system uid) and it is single-task or single-instance (so an existing Waze task is brought back rather than a second
 * instance stacked on it). Read from the package manager at runtime; otherwise the launcher activity.
 */
internal object WazeEntry {
    const val MAIN_ACTIVITY = "com.waze.MainActivity"

    enum class Kind { DIRECT, LAUNCHER }

    /** What the package manager says about [MAIN_ACTIVITY]; null = not in the package. */
    data class Info(val exported: Boolean, val enabled: Boolean, val launchMode: Int)

    fun choose(info: Info?, refused: Boolean): Kind = when {
        refused || info == null -> Kind.LAUNCHER
        !info.exported || !info.enabled -> Kind.LAUNCHER
        info.launchMode == ActivityInfo.LAUNCH_SINGLE_TASK || info.launchMode == ActivityInfo.LAUNCH_SINGLE_INSTANCE -> Kind.DIRECT
        else -> Kind.LAUNCHER
    }

    /** Fixed words for the event log. */
    fun describe(info: Info?, refused: Boolean): String = when {
        refused -> "launcher activity (MainActivity refused)"
        info == null -> "launcher activity (no MainActivity)"
        !info.exported -> "launcher activity (MainActivity not exported)"
        !info.enabled -> "launcher activity (MainActivity disabled)"
        choose(info, refused = false) == Kind.DIRECT -> "MainActivity, no splash"
        else -> "launcher activity (MainActivity launch mode ${info.launchMode})"
    }
}
