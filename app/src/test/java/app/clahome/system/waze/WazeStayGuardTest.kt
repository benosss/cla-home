package app.clahome.system.waze

import android.content.pm.ActivityInfo
import app.clahome.system.waze.WazeStayGuard.Decision
import app.clahome.system.waze.WazeWindowMachine.Action
import app.clahome.system.waze.WazeWindowMachine.State
import app.clahome.system.waze.WazeWindowMachine.Timer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Waze stays in the panel after a start (C1). The car's cold start, 2026-11-21: start 1 sent at 19:55:04, "ACTIVITY_VIEW
 * is working" at 19:55:06, then at 19:55:06.835 the splash started MainActivity and Waze's task moved to a new
 * fullscreen stack on display 0 with our Home hidden behind it; nothing corrected it until HOME was pressed.
 */
class WazeStayGuardTest {

    private val guard = WazeStayGuard()
    private val policy = WazeLaunchPolicy()
    private val machine = WazeWindowMachine(canResize = { true })

    /** The panel's view of things: a start being verified, and the clock (ms after start 1 was sent). */
    private var verifying = false

    private fun check(at: Long, where: Landing) =
        guard.check(at, where, ownerFullScreen = machine.fullScreen, returning = machine.busy, verifying = verifying)

    private fun List<Action>.steps() = filterNot { it is Action.Log }

    /** Start 1 sent to the panel at t=0; the landing check at 1.5 s sees Waze's splash on our display. */
    private fun coldStartLandsInThePanel() {
        policy.onStarted()
        guard.onStartedInPanel(0)
        verifying = true
        assertEquals(WazeLaunchPolicy.Decision.Working, policy.onLanding(Landing.OURS))
        verifying = false
    }

    /** What the panel runs for a pull-back, through to "back in the panel" (Home hidden all along until the move). */
    private fun runReturn(adopt: List<Action>, startAt: Long) {
        assertEquals(
            "size-neutral: our display goes to the screen's size before Waze moves",
            listOf(Action.CancelTimers, Action.CoverOn, Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)),
            adopt.steps(),
        )
        assertEquals(State.RETURNING, machine.state)
        assertEquals("the panel is hidden behind Waze: that doesn't stop it", emptyList<Action>(), machine.panelHidden())
        assertEquals(
            listOf(Action.StartInPanel, Action.Schedule(Timer.LANDING_CHECK, WazeWindowMachine.LANDING_CHECK_MS)),
            machine.timer(Timer.RETURN_SETTLE).steps(),
        )
        guard.onStartedInPanel(startAt + WazeWindowMachine.RESIZE_SETTLE_MS)
        assertEquals(listOf(Action.CheckLanding), machine.timer(Timer.LANDING_CHECK))
        assertEquals(
            listOf(Action.ResizeToPanel, Action.Schedule(Timer.SHRINK_SETTLE, WazeWindowMachine.SHRINK_SETTLE_MS)),
            machine.landing(Landing.OURS).steps(),
        )
        val done = machine.timer(Timer.SHRINK_SETTLE)
        assertEquals(listOf(Action.CoverOff), done.steps())
        assertEquals("Waze is back in the panel", done.filterIsInstance<Action.Log>().single().message)
        assertEquals(State.PANEL, machine.state)
    }

    @Test
    fun theCarsColdStartSequenceIsPulledBackOnTheTaskMovedEvent() {
        coldStartLandsInThePanel()
        // 19:55:06.835: task moved to display 0 (task-stack event, checked after the debounce). Home is hidden.
        val decision = check(2_835 + WazeStayGuard.EVENT_DEBOUNCE_MS, Landing.MAIN)
        assertTrue(decision is Decision.PullBack)
        val adopt = machine.adoptFromMain((decision as Decision.PullBack).why)
        assertEquals("Waze left the panel for the main display; bringing it back", adopt.filterIsInstance<Action.Log>().single().message)
        runReturn(adopt, startAt = 2_985)
        // From then on it stays: the checks see it on our display.
        assertEquals(Decision.Stay, check(5_000, Landing.OURS))
    }

    @Test
    fun withoutTheEventThePeriodicCheckCatchesItWithinASecond() {
        coldStartLandsInThePanel()
        assertTrue(guard.armed(2_000))
        assertEquals(Decision.Stay, check(2_000, Landing.OURS))
        // The next periodic check after the move at 2.835 s.
        val decision = check(3_000, Landing.MAIN)
        assertTrue(decision is Decision.PullBack)
        runReturn(machine.adoptFromMain((decision as Decision.PullBack).why), startAt = 3_000)
    }

    @Test
    fun thePeriodicCheckRunsForTwentySecondsAfterEachStart() {
        guard.onStartedInPanel(0)
        assertTrue(guard.armed(WazeStayGuard.WINDOW_MS))
        assertFalse(guard.armed(WazeStayGuard.WINDOW_MS + 1))
        guard.onStartedInPanel(30_000)
        assertTrue(guard.armed(45_000))
        // Task events are checked outside the window too.
        assertTrue(check(60_000, Landing.MAIN) is Decision.PullBack)
    }

    @Test
    fun theOwnersFullScreenIsLeftAlone() {
        coldStartLandsInThePanel()
        machine.expand()
        assertEquals("expanding", Decision.Stay, check(3_000, Landing.MAIN))
        machine.timer(Timer.EXPAND_SETTLE)
        assertEquals(State.FULL_SCREEN, machine.state)
        assertEquals(Decision.Stay, check(4_000, Landing.MAIN))
        assertEquals(Decision.Stay, check(30_000, Landing.MAIN))
    }

    @Test
    fun itKeepsOutOfTheWayOfAReturnAndOfAStartBeingVerified() {
        verifying = true
        assertEquals("the landing policy decides first", Decision.Stay, check(1_000, Landing.MAIN))
        verifying = false
        machine.adoptFromMain()
        assertEquals("a return is already running", Decision.Stay, check(1_200, Landing.MAIN))
    }

    @Test
    fun onlyTheMainDisplayCounts() {
        for (where in listOf(Landing.OURS, Landing.NOWHERE, Landing.UNKNOWN_HOME_VISIBLE, Landing.UNKNOWN_HOME_COVERED)) {
            assertEquals(where.name, Decision.Stay, check(5_000, where))
        }
    }

    @Test
    fun pullBacksAreSpacedAndCappedSoItNeverFightsWaze() {
        val pulls = (0 until 10).map { i -> check(i * 1_000L, Landing.MAIN) }
        // 0 s, 3 s, 6 s, 9 s: every 3 s at most.
        assertEquals(listOf(0, 3, 6, 9), pulls.indices.filter { pulls[it] is Decision.PullBack })
        val leave = check(12_000, Landing.MAIN)
        assertTrue("logged once", leave is Decision.Leave)
        assertEquals(Decision.Stay, check(15_000, Landing.MAIN))
        // A minute after the last pull it may try again.
        assertTrue(check(9_000 + WazeStayGuard.PULL_RESET_MS + 1, Landing.MAIN) is Decision.PullBack)
    }

    @Test
    fun anOwnerFullScreenReturnLeftMidwayStillStartsOverButAnAdoptionCarriesOn() {
        machine.expand()
        machine.timer(Timer.EXPAND_SETTLE)
        machine.surfaceReady()
        assertEquals(listOf(Action.CancelTimers), machine.panelHidden())
        assertEquals(State.FULL_SCREEN, machine.state)

        val other = WazeWindowMachine(canResize = { true })
        other.adoptFromMain()
        assertEquals(emptyList<Action>(), other.panelHidden())
        other.timer(Timer.RETURN_SETTLE)
        assertEquals(State.LANDING, other.state)
        assertEquals("still waiting to see it arrive", emptyList<Action>(), other.panelHidden())
        assertEquals(State.LANDING, other.state)
    }

    // ---- Which activity the starts use ----

    @Test
    fun mainActivityIsUsedOnlyWhenExportedEnabledAndSingleTask() {
        fun info(exported: Boolean = true, enabled: Boolean = true, mode: Int = ActivityInfo.LAUNCH_SINGLE_TASK) =
            WazeEntry.Info(exported, enabled, mode)
        assertEquals(WazeEntry.Kind.DIRECT, WazeEntry.choose(info(), refused = false))
        assertEquals(WazeEntry.Kind.DIRECT, WazeEntry.choose(info(mode = ActivityInfo.LAUNCH_SINGLE_INSTANCE), refused = false))
        assertEquals(WazeEntry.Kind.LAUNCHER, WazeEntry.choose(info(exported = false), refused = false))
        assertEquals(WazeEntry.Kind.LAUNCHER, WazeEntry.choose(info(enabled = false), refused = false))
        assertEquals("a second instance could stack", WazeEntry.Kind.LAUNCHER, WazeEntry.choose(info(mode = ActivityInfo.LAUNCH_MULTIPLE), refused = false))
        assertEquals(WazeEntry.Kind.LAUNCHER, WazeEntry.choose(info(mode = ActivityInfo.LAUNCH_SINGLE_TOP), refused = false))
        assertEquals(WazeEntry.Kind.LAUNCHER, WazeEntry.choose(null, refused = false))
        assertEquals("refused once: never again", WazeEntry.Kind.LAUNCHER, WazeEntry.choose(info(), refused = true))
    }

    @Test
    fun theEntryIsDescribedInFixedWords() {
        assertEquals("MainActivity, no splash", WazeEntry.describe(WazeEntry.Info(true, true, ActivityInfo.LAUNCH_SINGLE_TASK), false))
        assertEquals("launcher activity (MainActivity not exported)", WazeEntry.describe(WazeEntry.Info(false, true, 2), false))
        assertEquals("launcher activity (no MainActivity)", WazeEntry.describe(null, false))
        assertEquals("launcher activity (MainActivity refused)", WazeEntry.describe(WazeEntry.Info(true, true, 2), true))
    }
}
