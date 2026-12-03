package app.clahome.system.waze

/** Where the activity stacks say Waze is, a moment after a start into the panel. */
internal enum class Landing {
    /** On our panel's virtual display. */
    OURS,

    /** Only on the main display (the ROM ignored our display, or a leftover task from a previous run). */
    MAIN,

    /** No Waze task anywhere yet (cold start, or the start was dropped). */
    NOWHERE,

    /** The stacks can't be read; our Home is still in front, so Waze didn't cover it. */
    UNKNOWN_HOME_VISIBLE,

    /** The stacks can't be read and something covers our Home: most likely Waze on the main display. */
    UNKNOWN_HOME_COVERED,
}

/**
 * The landing check and retries for starting Waze in the panel (REQUIREMENTS C1, C2). Pure logic; the panel view runs
 * the decisions. After every start, [onStarted]; then, every check, [onLanding] says what to do next:
 *
 * - landed on our display: working;
 * - not there yet: look again every [checkMs], [checksPerAttempt] times (a cold Waze start can take seconds);
 * - still nowhere: start again after a growing pause ([backoffMs]); the first boot after an install can drop the first
 *   start, or Waze is still being optimised;
 * - only on the main display: re-send a couple of times (it may be a leftover task from our previous process that the
 *   start hadn't moved yet), then give up so the strategy falls back (the ROM ignores our display).
 *
 * A give-up fails the strategy (C2: freeform or the tile), so the panel is never left black.
 */
internal class WazeLaunchPolicy(
    private val backoffMs: List<Long> = BACKOFF_MS,
    private val checksPerAttempt: Int = CHECKS_PER_ATTEMPT,
    private val checkMs: Long = CHECK_MS,
    private val mainRetries: Int = MAIN_RETRIES,
) {
    sealed interface Decision {
        data object Working : Decision

        data class CheckAgain(val delayMs: Long) : Decision

        /** Start again after [delayMs]. [attempt] is the start about to be made (2 = first retry). */
        data class Relaunch(val delayMs: Long, val attempt: Int, val why: String) : Decision

        data class GiveUp(val why: String) : Decision
    }

    /** Starts made in this cycle. */
    var attempts = 0
        private set
    private var checks = 0
    private var mainSeen = 0

    fun onStarted() {
        attempts++
        checks = 0
    }

    /** A new cycle (Waze landed, or the panel was rebuilt). */
    fun reset() {
        attempts = 0
        checks = 0
        mainSeen = 0
    }

    fun onLanding(where: Landing): Decision = when (where) {
        Landing.OURS, Landing.UNKNOWN_HOME_VISIBLE -> {
            reset()
            Decision.Working
        }
        Landing.MAIN, Landing.UNKNOWN_HOME_COVERED -> if (++mainSeen <= mainRetries) {
            Decision.Relaunch(backoff(), attempts + 1, "Waze is on the main display")
        } else {
            Decision.GiveUp("Waze opened on the main display, not in the panel")
        }
        Landing.NOWHERE -> when {
            ++checks < checksPerAttempt -> Decision.CheckAgain(checkMs)
            attempts <= backoffMs.size -> Decision.Relaunch(backoff(), attempts + 1, "no Waze task")
            else -> Decision.GiveUp("Waze never appeared after $attempts starts")
        }
    }

    private fun backoff(): Long = backoffMs[(attempts - 1).coerceIn(0, backoffMs.lastIndex)]

    companion object {
        /** About 2 minutes of retries in all, then the fallback. */
        val BACKOFF_MS = listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L, 30_000L)
        const val CHECKS_PER_ATTEMPT = 6
        const val CHECK_MS = 1_500L
        const val MAIN_RETRIES = 2
    }
}

/** Display id of the main display (android.view.Display.DEFAULT_DISPLAY), kept here so the logic stays pure. */
internal const val MAIN_DISPLAY = 0

/**
 * Where Waze is, from the display ids of its stacks ([displays], null = unreadable), our panel's display id ([ours],
 * null = unknown: then any secondary display counts) and whether our Home is still in front.
 * Waze on some other secondary display (an old panel's not yet released) can't be seen: like no task at all.
 */
internal fun classifyLanding(displays: Set<Int>?, ours: Int?, homeVisible: Boolean): Landing = when {
    displays == null -> if (homeVisible) Landing.UNKNOWN_HOME_VISIBLE else Landing.UNKNOWN_HOME_COVERED
    ours != null && ours in displays -> Landing.OURS
    ours == null && displays.any { it != MAIN_DISPLAY } -> Landing.OURS
    MAIN_DISPLAY in displays -> Landing.MAIN
    else -> Landing.NOWHERE
}

/**
 * After an expand: true = Waze is on the main display, false = it is still in the panel (the move didn't happen),
 * null = can't tell. Without the stacks, our Home still in front after the move means Waze didn't cover it.
 */
internal fun fullScreenLanded(displays: Set<Int>?, ours: Int?, homeVisible: Boolean): Boolean? = when {
    displays == null -> if (homeVisible) false else null
    MAIN_DISPLAY in displays -> true
    ours != null && ours in displays -> false
    ours == null && displays.any { it != MAIN_DISPLAY } -> false
    else -> null
}
