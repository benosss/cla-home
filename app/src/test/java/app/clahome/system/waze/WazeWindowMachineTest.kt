package app.clahome.system.waze

import app.clahome.system.waze.WazeWindowMachine.Action
import app.clahome.system.waze.WazeWindowMachine.State
import app.clahome.system.waze.WazeWindowMachine.Timer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B11 full screen and back, size-neutral (device: Waze filled only the left 1456 px after a plain move). */
class WazeWindowMachineTest {

    private var resizable = true
    private val m = WazeWindowMachine(canResize = { resizable })

    /** The actions without the log lines, for sequence checks. */
    private fun List<Action>.steps() = filterNot { it is Action.Log }

    private fun List<Action>.logs() = filterIsInstance<Action.Log>()

    private fun toFullScreen() {
        m.expand()
        m.timer(Timer.EXPAND_SETTLE)
        assertEquals(State.FULL_SCREEN, m.state)
    }

    @Test
    fun expandResizesOurDisplayToTheScreenBeforeMovingWaze() {
        val first = m.expand()
        assertEquals(
            listOf(Action.CoverOn, Action.ResizeToScreen, Action.Schedule(Timer.EXPAND_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)),
            first.steps(),
        )
        assertFalse("never moved in the same step as the resize", Action.MoveToMain in first)
        assertEquals(State.EXPANDING, m.state)
        assertTrue("intents go to the main display from now on", m.fullScreen)

        val moved = m.timer(Timer.EXPAND_SETTLE)
        assertEquals(listOf(Action.MoveToMain, Action.Schedule(Timer.FULL_CHECK, WazeWindowMachine.FULL_CHECK_MS)), moved.steps())
        assertEquals(State.FULL_SCREEN, m.state)
    }

    @Test
    fun aSecondTapWhileExpandingDoesNothingAndATapWhenFullScreenReasserts() {
        m.expand()
        assertEquals(emptyList<Action>(), m.expand())
        m.timer(Timer.EXPAND_SETTLE)
        assertEquals(listOf(Action.MoveToMain), m.expand())
        assertEquals(State.FULL_SCREEN, m.state)
    }

    @Test
    fun backToThePanelIsSizeNeutralAndShrinksOnlyOnceWazeIsSeenOnOurDisplay() {
        toFullScreen()
        val back = m.surfaceReady()
        assertEquals(
            listOf(Action.CancelTimers, Action.CoverOn, Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)),
            back.steps(),
        )
        assertEquals(State.RETURNING, m.state)
        assertTrue(m.busy)

        // Our display is the screen's size before Waze moves in: the move itself changes nothing about Waze's size.
        assertEquals(
            listOf(Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)),
            m.timer(Timer.RETURN_SETTLE).steps(),
        )
        assertEquals(State.LANDING, m.state)
        assertEquals(listOf(Action.CheckLanding), m.timer(Timer.LANDING_CHECK))

        assertEquals(
            listOf(Action.ResizeToPanel, Action.Schedule(Timer.SHRINK_SETTLE, WazeWindowMachine.SHRINK_SETTLE_MS)),
            m.landing(Landing.OURS).steps(),
        )
        assertEquals(State.SHRINKING, m.state)
        val done = m.timer(Timer.SHRINK_SETTLE)
        assertEquals(listOf(Action.CoverOff), done.steps())
        assertEquals(State.PANEL, m.state)
        assertFalse(m.fullScreen)
        assertFalse(m.busy)
    }

    @Test
    fun noRelaunchAnywhere() {
        // Restoring must never relaunch Waze: the only starts are moves of the existing task.
        val all = buildList {
            addAll(m.expand())
            addAll(m.timer(Timer.EXPAND_SETTLE))
            addAll(m.surfaceReady())
            addAll(m.timer(Timer.RETURN_SETTLE))
            addAll(m.landing(Landing.OURS))
            addAll(m.timer(Timer.SHRINK_SETTLE))
        }
        assertEquals(1, all.count { it == Action.MoveToMain })
        assertEquals(1, all.count { it == Action.StartInPanel })
        assertEquals("covered once each way", 2, all.count { it == Action.CoverOn })
        assertEquals("uncovered once, at the end", Action.CoverOff, all.last { it !is Action.Log })
    }

    @Test
    fun theSurfaceComingBackOutsideFullScreenDoesNothing() {
        assertEquals(emptyList<Action>(), m.surfaceReady())
        m.expand()
        assertEquals(emptyList<Action>(), m.surfaceReady())
        assertEquals(State.EXPANDING, m.state)
    }

    @Test
    fun wazeSlowToComeBackIsResentThenTheCoverNeverStaysUp() {
        toFullScreen()
        m.surfaceReady()
        m.timer(Timer.RETURN_SETTLE)
        repeat(WazeWindowMachine.LANDING_CHECKS - 1) {
            assertEquals(listOf(Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)), m.landing(Landing.MAIN))
        }
        val resend = m.landing(Landing.MAIN)
        assertEquals(listOf(Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)), resend.steps())
        assertTrue(resend.logs().single().warn)
        repeat(WazeWindowMachine.LANDING_CHECKS - 1) { m.landing(Landing.NOWHERE) }
        val giveUp = m.landing(Landing.NOWHERE)
        assertEquals(listOf(Action.ResizeToPanel, Action.CoverOff), giveUp.steps())
        assertEquals(State.PANEL, m.state)
    }

    @Test
    fun unreadableStacksWithHomeInFrontCountAsBack() {
        toFullScreen()
        m.surfaceReady()
        m.timer(Timer.RETURN_SETTLE)
        m.landing(Landing.UNKNOWN_HOME_VISIBLE)
        assertEquals(State.SHRINKING, m.state)
    }

    @Test
    fun leavingHomeMidReturnStartsOverOrSettles() {
        toFullScreen()
        m.surfaceReady()
        // Before Waze was sent back: it's still full screen.
        assertEquals(listOf(Action.CancelTimers), m.panelHidden())
        assertEquals(State.FULL_SCREEN, m.state)

        m.surfaceReady()
        m.timer(Timer.RETURN_SETTLE)
        // After: settle in the panel size now, and uncover (nobody sees it).
        assertEquals(listOf(Action.CancelTimers, Action.ResizeToPanel, Action.CoverOff), m.panelHidden())
        assertEquals(State.PANEL, m.state)
    }

    @Test
    fun theMoveThatDidntHappenUncoversThePanel() {
        toFullScreen()
        assertEquals(listOf(Action.CheckFullScreen), m.timer(Timer.FULL_CHECK))
        val stuck = m.fullScreenChecked(onMain = false, detail = "no stack on the main display, screen 1920x720")
        assertEquals(listOf(Action.ResizeToPanel, Action.CoverOff), stuck.steps())
        assertTrue(stuck.logs().single().warn)
        assertEquals(State.PANEL, m.state)
    }

    @Test
    fun theFullScreenCheckLogsTheSizesItSaw() {
        toFullScreen()
        val ok = m.fullScreenChecked(onMain = true, detail = "stack 1920x720, screen 1920x720")
        assertEquals("Full screen: Waze on the main display (stack 1920x720, screen 1920x720)", ok.logs().single().message)
        assertEquals(State.FULL_SCREEN, m.state)
    }

    @Test
    fun withoutAccessToTheDisplayItFallsBackToPlainMoves() {
        resizable = false
        val expand = m.expand()
        assertEquals(listOf(Action.MoveToMain, Action.Schedule(Timer.FULL_CHECK, WazeWindowMachine.FULL_CHECK_MS)), expand.steps())
        assertTrue(expand.logs().single().warn)
        assertEquals(State.FULL_SCREEN, m.state)
        val back = m.surfaceReady()
        assertEquals(
            listOf(Action.CancelTimers, Action.CoverOn, Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)),
            back.steps(),
        )
        assertEquals(State.LANDING, m.state)
    }

    @Test
    fun wazeFoundOnTheMainDisplayIsAdoptedTheSameWay() {
        val adopt = m.adoptFromMain()
        assertTrue(Action.ResizeToScreen in adopt)
        assertEquals(State.RETURNING, m.state)
        assertEquals(emptyList<Action>(), m.adoptFromMain()) // already on it
    }

    @Test
    fun adoptingWazeThatCoversOurHomeBringsHomeToTheFrontFirst() {
        val adopt = m.adoptFromMain(showHome = true)
        assertEquals(
            listOf(Action.CancelTimers, Action.ShowHome, Action.CoverOn, Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)),
            adopt.steps(),
        )
        assertEquals("Home is on top before Waze is sent to our display", listOf(Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)), m.timer(Timer.RETURN_SETTLE).steps())

        val plain = WazeWindowMachine(canResize = { false })
        assertEquals(
            listOf(Action.CancelTimers, Action.ShowHome, Action.CoverOn, Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)),
            plain.adoptFromMain(showHome = true).steps(),
        )
        assertFalse("not asked: no Home", Action.ShowHome in WazeWindowMachine(canResize = { true }).adoptFromMain())
        val owner = WazeWindowMachine(canResize = { true }).apply {
            expand()
            timer(Timer.EXPAND_SETTLE)
        }
        assertFalse("the owner's own return never needs it", Action.ShowHome in owner.surfaceReady())
    }

    @Test
    fun theSurfaceComingBackDuringAReturnSizesOurDisplayToTheScreenAgainBeforeTheMove() {
        m.adoptFromMain(showHome = true)
        // Our Home in front: its surface is created and ActivityView sizes our display to the panel first.
        assertEquals(listOf(Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)), m.surfaceReady())
        assertEquals(State.RETURNING, m.state)
        m.timer(Timer.RETURN_SETTLE)
        assertEquals(State.LANDING, m.state)
        assertEquals("once Waze is on its way, an in-place resize is fine", emptyList<Action>(), m.surfaceReady())
    }

    @Test
    fun expandingInTheMiddleOfAReturnCancelsIt() {
        toFullScreen()
        m.surfaceReady()
        m.timer(Timer.RETURN_SETTLE)
        val again = m.expand()
        assertEquals(Action.CancelTimers, again.first())
        assertEquals(State.EXPANDING, m.state)
        assertEquals("stale timers are ignored", emptyList<Action>(), m.timer(Timer.LANDING_CHECK))
    }

    @Test
    fun resetDropsAnyTransition() {
        m.expand()
        assertEquals(listOf(Action.CancelTimers), m.reset())
        assertEquals(State.PANEL, m.state)
        assertEquals(emptyList<Action>(), m.reset())
        assertEquals(emptyList<Action>(), m.timer(Timer.EXPAND_SETTLE))
    }
}
