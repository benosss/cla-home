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
 * It never acts while the owner's full screen is up, while a return is already running, or while a fresh start is
 * still being checked ([WazeLaunchPolicy] decides then). Pull-backs are spaced at least [minIntervalMs] apart and
 * capped at [maxPulls] within [resetMs], so it can never fight Waze in a loop.
 */
internal class WazeStayGuard(
    private val windowMs: Long = WINDOW_MS,
    private val minIntervalMs: Long = MIN_PULL_INTERVAL_MS,
    private val maxPulls: Int = MAX_PULLS,
    private val resetMs: Long = PULL_RESET_MS,
) {
    sealed interface Decision {
        data object Stay : Decision

        /** Bring Waze back into the panel now. */
        data class PullBack(val why: String) : Decision

        /** Waze keeps leaving: leave it to the panel's periodic check (logged once). */
        data class Leave(val why: String) : Decision
    }

    private var armedUntilMs = Long.MIN_VALUE
    private var pulls = 0
    private var lastPullAtMs: Long? = null
    private var gaveUp = false

    /** A start of Waze into the panel was sent at [nowMs]: watch it for the next [windowMs]. */
    fun onStartedInPanel(nowMs: Long) {
        armedUntilMs = nowMs + windowMs
    }

    /** The periodic check runs while this is true. Task-stack events are checked at any time. */
    fun armed(nowMs: Long): Boolean = nowMs <= armedUntilMs

    val checkEveryMs: Long get() = CHECK_EVERY_MS

    /**
     * @param where where the stacks say Waze is ([classifyLanding]).
     * @param ownerFullScreen the owner asked for full screen ([WazeWindowMachine.fullScreen]).
     * @param returning a return into the panel is running ([WazeWindowMachine.busy]).
     * @param verifying a start is still being checked by the landing policy.
     */
    fun check(nowMs: Long, where: Landing, ownerFullScreen: Boolean, returning: Boolean, verifying: Boolean): Decision {
        val last = lastPullAtMs
        if (last != null && nowMs - last > resetMs) {
            pulls = 0
            gaveUp = false
        }
        return when {
            where != Landing.MAIN || ownerFullScreen || returning || verifying -> Decision.Stay
            last != null && nowMs - last < minIntervalMs -> Decision.Stay
            pulls >= maxPulls -> if (gaveUp) {
                Decision.Stay
            } else {
                gaveUp = true
                Decision.Leave("Waze keeps leaving the panel ($pulls times); leaving it to the periodic check")
            }
            else -> {
                pulls++
                lastPullAtMs = nowMs
                Decision.PullBack("Waze left the panel for the main display; bringing it back")
            }
        }
    }

    companion object {
        /** A cold Waze start: splash, init, then MainActivity, within a few seconds; 20 s leaves a wide margin. */
        const val WINDOW_MS = 20_000L
        const val CHECK_EVERY_MS = 1_000L

        /** A full return (resize, move, landing check, shrink) takes about 1.5 s. */
        const val MIN_PULL_INTERVAL_MS = 3_000L
        const val MAX_PULLS = 4
        const val PULL_RESET_MS = 60_000L

        /** Task-stack events come in bursts (moved to front, stack changed): one check per burst. */
        const val EVENT_DEBOUNCE_MS = 150L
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
