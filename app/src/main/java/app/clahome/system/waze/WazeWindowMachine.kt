package app.clahome.system.waze

/**
 * Full screen and back for the embedded Waze (REQUIREMENTS B11), as a pure state machine; [WazePanelView] runs the
 * actions.
 *
 * Why: on the unit, Waze moved from the panel's 728x672 virtual display to the 1920x720 main display drew at the old
 * scale from the top-left, leaving the right third black (and the same after an app restart, when Android 9 moves the
 * task of a removed ActivityView display to the main display). Every time, Waze changed display AND size in one step.
 * Android 9's ActivityView resizes its display in place when its surface changes size (AOSP 9
 * `ActivityView.SurfaceCallback.surfaceChanged` → `VirtualDisplay.resize`), the ordinary multi-window resize Waze
 * handles. So each display move is made size-neutral:
 *
 * - **Expand:** cover the panel, resize our display to the screen's size and density, let Waze lay out, THEN move the
 *   task to the main display. Same size and density on both sides: nothing about Waze's layout changes in the move.
 * - **Back:** when the panel's surface is back, resize our display to the screen's size again, move Waze in
 *   (still size-neutral, no relaunch: the same task and activity), and once it is seen on our display shrink the
 *   display to the panel (an in-place resize). The cover lifts once Waze has redrawn at the panel size.
 *
 * - **Adopt:** Waze found on the main display without the owner asking for full screen (a leftover task, or Waze's
 *   own splash moving it there on a cold start, [WazeStayGuard]) comes back the same way as Back, also while our Home
 *   is hidden behind it. When Waze covers our Home, our Home is brought to the front first ([Action.ShowHome]):
 *   Android 9 ignores a start into our display while Waze's task is the top of the focused stack (seen on the car:
 *   eight starts did nothing until HOME was pressed).
 *
 * Without access to the virtual display (a ROM change), it falls back to the plain moves.
 */
internal class WazeWindowMachine(private val canResize: () -> Boolean) {

    enum class State {
        /** Waze in the panel at the panel size. */
        PANEL,

        /** Our display resized to the screen, waiting for Waze to lay out before the move. */
        EXPANDING,

        /** Waze on the main display, full screen. */
        FULL_SCREEN,

        /** Panel back: our display resized to the screen, waiting before moving Waze in. */
        RETURNING,

        /** Waze sent back into the panel; waiting to see it on our display. */
        LANDING,

        /** Waze is back; our display shrunk to the panel, waiting for Waze to redraw before uncovering. */
        SHRINKING,
    }

    enum class Timer { EXPAND_SETTLE, FULL_CHECK, RETURN_SETTLE, LANDING_CHECK, SHRINK_SETTLE }

    sealed interface Action {
        /** Cover the panel (Waze not ready to be seen). */
        data object CoverOn : Action

        /** Uncover once the panel sits at its final rect. */
        data object CoverOff : Action
        data object ResizeToScreen : Action
        data object ResizeToPanel : Action

        /** Move the Waze task to the main display, full screen. */
        data object MoveToMain : Action

        /** Start Waze into our display (moves the existing task, no relaunch). */
        data object StartInPanel : Action

        /** Bring our Home to the front (Waze covers it on the main display: a start into our display would be ignored). */
        data object ShowHome : Action

        /** Read the stacks and report with [landing]. */
        data object CheckLanding : Action

        /** Read the stacks and report with [fullScreenChecked]. */
        data object CheckFullScreen : Action
        data class Schedule(val timer: Timer, val delayMs: Long) : Action
        data object CancelTimers : Action
        data class Log(val message: String, val warn: Boolean = false) : Action
    }

    var state = State.PANEL
        private set

    /** Waze is (or is about to be) full screen on the main display: new intents go there, not into the panel. */
    val fullScreen: Boolean get() = state == State.EXPANDING || state == State.FULL_SCREEN

    /** A return to the panel is in progress: the periodic "is Waze still here" check must stay out of the way. */
    val busy: Boolean get() = state != State.PANEL && state != State.FULL_SCREEN

    private var landingChecks = 0
    private var returnStarts = 0

    /** The return in progress brings back the owner's full screen (true) or adopts a Waze that left by itself. */
    private var returnForOwner = false

    /** The expand button, the search button, the Apps tile or the next-turn chip. */
    fun expand(): List<Action> = when (state) {
        State.EXPANDING -> emptyList()
        State.FULL_SCREEN -> listOf(Action.MoveToMain) // e.g. behind another app: bring it to the front again
        State.PANEL, State.RETURNING, State.LANDING, State.SHRINKING -> {
            val cancel = if (state == State.PANEL) emptyList() else listOf(Action.CancelTimers)
            if (canResize()) {
                state = State.EXPANDING
                cancel + listOf(
                    Action.CoverOn,
                    Action.ResizeToScreen,
                    Action.Schedule(Timer.EXPAND_SETTLE, RESIZE_SETTLE_MS),
                    Action.Log("Full screen: panel display resized to the screen first"),
                )
            } else {
                state = State.FULL_SCREEN
                cancel + listOf(
                    Action.MoveToMain,
                    Action.Schedule(Timer.FULL_CHECK, FULL_CHECK_MS),
                    Action.Log("Full screen: display resize unavailable, plain move", warn = true),
                )
            }
        }
    }

    /**
     * The panel's surface is ready (again) while the panel is on screen. During a return, before Waze is moved:
     * ActivityView has just sized our display back to the panel (its own surface callback runs first), so it goes to
     * the screen's size again and the settle starts over (e.g. our Home brought to the front by [Action.ShowHome]).
     */
    fun surfaceReady(): List<Action> = when (state) {
        State.FULL_SCREEN -> bringBack("Back to the panel", forOwner = true, showHome = false)
        State.RETURNING -> listOf(Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, RESIZE_SETTLE_MS))
        else -> emptyList()
    }

    /**
     * Waze was found on the main display while we thought it was in the panel (opened from elsewhere, a leftover task
     * from our previous process, or Waze's splash moving it there): bring it back the same size-neutral way. Works
     * while the panel is hidden too (Waze on the main display covers our Home): leaving it then doesn't cancel it.
     * [showHome]: Waze covers our Home, which comes to the front first so the start into our display isn't ignored.
     */
    fun adoptFromMain(why: String = ADOPT_LOG, showHome: Boolean = false): List<Action> = when (state) {
        State.PANEL, State.FULL_SCREEN -> bringBack(why, forOwner = false, showHome = showHome)
        else -> emptyList()
    }

    private fun bringBack(why: String, forOwner: Boolean, showHome: Boolean): List<Action> {
        returnForOwner = forOwner
        returnStarts = 0
        landingChecks = 0
        val home = if (showHome) listOf(Action.ShowHome) else emptyList()
        return if (canResize()) {
            state = State.RETURNING
            listOf(Action.CancelTimers) + home + listOf(
                Action.CoverOn,
                Action.ResizeToScreen,
                Action.Schedule(Timer.RETURN_SETTLE, RESIZE_SETTLE_MS),
                Action.Log(why),
            )
        } else {
            state = State.LANDING
            returnStarts = 1
            listOf(Action.CancelTimers) + home + listOf(
                Action.CoverOn,
                Action.StartInPanel,
                Action.Schedule(Timer.LANDING_CHECK, LANDING_CHECK_MS),
                Action.Log("$why (plain move)"),
            )
        }
    }

    /** The panel left the screen (another page, or Home hidden). */
    fun panelHidden(): List<Action> = when (state) {
        // The owner's full screen: Waze is still there; start over when the panel is back.
        State.RETURNING -> if (returnForOwner) {
            state = State.FULL_SCREEN
            listOf(Action.CancelTimers)
        } else {
            emptyList() // adopting: carry on, the panel needn't be on screen for Waze to move into it
        }
        // Waze is (on its way) in our display: settle at the panel size now, nobody sees it.
        State.LANDING, State.SHRINKING -> if (!returnForOwner && state == State.LANDING) {
            emptyList() // adopting: the landing check still has to see it arrive
        } else {
            state = State.PANEL
            listOf(Action.CancelTimers, Action.ResizeToPanel, Action.CoverOff)
        }
        else -> emptyList()
    }

    fun timer(t: Timer): List<Action> = when {
        t == Timer.EXPAND_SETTLE && state == State.EXPANDING -> {
            state = State.FULL_SCREEN
            listOf(Action.MoveToMain, Action.Schedule(Timer.FULL_CHECK, FULL_CHECK_MS))
        }
        t == Timer.FULL_CHECK && state == State.FULL_SCREEN -> listOf(Action.CheckFullScreen)
        t == Timer.RETURN_SETTLE && state == State.RETURNING -> {
            state = State.LANDING
            returnStarts = 1
            landingChecks = 0
            listOf(Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, LANDING_CHECK_MS))
        }
        t == Timer.LANDING_CHECK && state == State.LANDING -> listOf(Action.CheckLanding)
        t == Timer.SHRINK_SETTLE && state == State.SHRINKING -> {
            state = State.PANEL
            listOf(Action.CoverOff, Action.Log("Waze is back in the panel"))
        }
        else -> emptyList()
    }

    /** Result of [Action.CheckLanding]. */
    fun landing(where: Landing): List<Action> {
        if (state != State.LANDING) return emptyList()
        return when (where) {
            Landing.OURS, Landing.UNKNOWN_HOME_VISIBLE -> {
                state = State.SHRINKING
                listOf(Action.ResizeToPanel, Action.Schedule(Timer.SHRINK_SETTLE, SHRINK_SETTLE_MS))
            }
            Landing.MAIN, Landing.NOWHERE, Landing.UNKNOWN_HOME_COVERED -> when {
                ++landingChecks < LANDING_CHECKS -> listOf(Action.Schedule(Timer.LANDING_CHECK, LANDING_CHECK_MS))
                returnStarts < RETURN_STARTS -> {
                    returnStarts++
                    landingChecks = 0
                    listOf(
                        Action.StartInPanel,
                        Action.Schedule(Timer.LANDING_CHECK, LANDING_CHECK_MS),
                        Action.Log("Waze not back yet; sending it to the panel again", warn = true),
                    )
                }
                else -> {
                    // Leave it to the panel's periodic check; never leave the panel covered.
                    state = State.PANEL
                    listOf(
                        Action.ResizeToPanel,
                        Action.CoverOff,
                        Action.Log("Waze did not come back into the panel", warn = true),
                    )
                }
            }
        }
    }

    /** Result of [Action.CheckFullScreen]: true = on the main display, false = still in the panel, null = unknown. */
    fun fullScreenChecked(onMain: Boolean?, detail: String): List<Action> {
        if (state != State.FULL_SCREEN) return emptyList()
        return when (onMain) {
            true -> listOf(Action.Log("Full screen: Waze on the main display ($detail)"))
            null -> listOf(Action.Log("Full screen: can't read the stacks ($detail)", warn = true))
            false -> {
                state = State.PANEL
                listOf(
                    Action.ResizeToPanel,
                    Action.CoverOff,
                    Action.Log("Full screen: Waze did not leave the panel ($detail)", warn = true),
                )
            }
        }
    }

    /** The embedded display is gone (panel rebuilt or released). */
    fun reset(): List<Action> {
        val wasIdle = state == State.PANEL
        state = State.PANEL
        return if (wasIdle) emptyList() else listOf(Action.CancelTimers)
    }

    companion object {
        const val ADOPT_LOG = "Waze is on the main display; bringing it into the panel"

        /** Display change → WM → AM → Waze relayout: a few frames at 47 Hz, with margin for a busy MT6771. */
        const val RESIZE_SETTLE_MS = 400L
        const val FULL_CHECK_MS = 1_500L
        const val LANDING_CHECK_MS = 500L
        const val LANDING_CHECKS = 6
        const val RETURN_STARTS = 2

        /** Waze redraws at the panel size before the cover lifts. */
        const val SHRINK_SETTLE_MS = 500L
    }
}
