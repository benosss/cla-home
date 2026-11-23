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

    // ---- ACC off/on, 2026-11-23: the stock launcher force-stopped Waze, CLA Home cold-started it ----
    // Times are ms after the start in question was sent. Waze's own log: MainActivity started 1.85 s after our start,
    // added its first window at 4.9 s, and reported its start-up done ("StartStateReady") at 9.7 s.

    private fun checkOverHome(at: Long, where: Landing = Landing.MAIN, covers: Boolean = true) =
        guard.check(at, where, machine.fullScreen, machine.busy, verifying, coversHome = covers)

    @Test
    fun theLandingPolicysRestartWaitsOutTheColdStartInsteadOfCrashingWaze() {
        // Start 1, cold (no Waze task before it). The check at 1.5 s finds Waze on the main display (the splash already
        // started MainActivity there). On the car the re-start went 2 s later, 3.6 s into the cold start, moved
        // MainActivity before it had a window, and Waze crashed (BadTokenException).
        policy.onStarted()
        guard.onStartedInPanel(0, cold = WazeStayGuard.isColdStart(Landing.NOWHERE))
        verifying = true
        val d = policy.onLanding(Landing.MAIN)
        assertTrue(d is WazeLaunchPolicy.Decision.Relaunch)
        val delay = maxOf((d as WazeLaunchPolicy.Decision.Relaunch).delayMs, guard.holdRemainingMs(1_500))
        assertEquals("start 2 at 12 s, not at 3.5 s", 12_000L, 1_500 + delay)
        // Meanwhile the guard keeps out of the policy's way (our Home was brought to the front by the policy).
        assertEquals(Decision.Stay, checkOverHome(2_000))
        // Start 2 (Waze running: not cold) is free to move it; the policy sees it land in the panel.
        policy.onStarted()
        guard.onStartedInPanel(12_000, cold = WazeStayGuard.isColdStart(Landing.MAIN))
        assertEquals(0L, guard.holdRemainingMs(12_000))
        assertEquals(WazeLaunchPolicy.Decision.Working, policy.onLanding(Landing.OURS))
        verifying = false
        assertEquals(Decision.Stay, check(14_000, Landing.OURS))
    }

    @Test
    fun theCarsColdStartOverHomeEndsInThePanelSoonAfterWazeHasStartedWithNoHomePress() {
        // "Waze was gone; relaunching it in the panel" (Waze had crashed): a cold start. The landing check at 1.5 s
        // still sees the splash on our display.
        policy.onStarted()
        guard.onStartedInPanel(0, cold = WazeStayGuard.isColdStart(Landing.NOWHERE))
        verifying = true
        assertEquals(WazeLaunchPolicy.Decision.Working, policy.onLanding(Landing.OURS))
        verifying = false

        // 1.85 s: MainActivity on the main display, over our Home. On the car the guard pulled at 2.08 s, during the
        // cold start. Now it waits (not counted) and brings our Home to the front meanwhile; Waze isn't moved.
        val wait = checkOverHome(2_080)
        assertTrue(wait is Decision.Wait)
        assertTrue("our Home in front while Waze starts", (wait as Decision.Wait).showHome)
        assertEquals("Waze is still starting; bringing it into the panel in 10 s", wait.why)
        for (t in 3_000L..11_000L step 1_000L) {
            assertTrue("the periodic check keeps running while our Home is hidden", guard.armed(t))
            assertEquals("held at $t", Decision.Stay, checkOverHome(t, covers = false))
        }

        // 12 s (Waze finished its start-up at 9.7 s): back the size-neutral way. Our Home is in front already.
        val pull = checkOverHome(12_000, covers = false)
        assertEquals(Decision.PullBack("Waze left the panel for the main display; bringing it back", showHome = false), pull)
        runReturn(machine.adoptFromMain((pull as Decision.PullBack).why), startAt = 12_000)
        assertEquals(Decision.Stay, check(14_000, Landing.OURS))
    }

    @Test
    fun wazeStillOverHomeAfterTheHoldIsPulledWithHomeFirst() {
        guard.onStartedInPanel(0, cold = true)
        assertTrue(checkOverHome(2_000) is Decision.Wait)
        // Waze came back over our Home before the hold ended (only one Wait per cold start: Home shown once).
        assertEquals(Decision.Stay, checkOverHome(6_000))
        val pull = checkOverHome(12_000)
        assertEquals(Decision.PullBack("Waze is full screen over Home; bringing it back into the panel", showHome = true), pull)
        val adopt = machine.adoptFromMain((pull as Decision.PullBack).why, showHome = pull.showHome)
        assertEquals(
            "our Home on top first: Android 9 ignores the start into our display while Waze's task is in front",
            listOf(Action.CancelTimers, Action.ShowHome, Action.CoverOn, Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)),
            adopt.steps(),
        )
        // Our Home's surface comes back: ActivityView has sized our display to the panel, so to the screen again.
        assertEquals(
            listOf(Action.ResizeToScreen, Action.Schedule(Timer.RETURN_SETTLE, WazeWindowMachine.RESIZE_SETTLE_MS)),
            machine.surfaceReady(),
        )
        assertEquals(State.RETURNING, machine.state)
        assertEquals(Action.StartInPanel, machine.timer(Timer.RETURN_SETTLE).first())
    }

    @Test
    fun aWaitIsRepeatedOnceIfWazeCoversHomeOnlyLaterInTheHold() {
        guard.onStartedInPanel(0, cold = true)
        val first = checkOverHome(2_000, covers = false)
        assertEquals(false, (first as Decision.Wait).showHome)
        assertEquals(Decision.Stay, checkOverHome(3_000, covers = false))
        assertEquals(true, (checkOverHome(4_000) as Decision.Wait).showHome)
        assertEquals(Decision.Stay, checkOverHome(5_000))
    }

    @Test
    fun theHoldFollowsOnlyAColdStartAndKeepsItsFirstTime() {
        assertTrue(WazeStayGuard.isColdStart(Landing.NOWHERE))
        assertTrue(WazeStayGuard.isColdStart(Landing.UNKNOWN_HOME_VISIBLE))
        assertFalse(WazeStayGuard.isColdStart(Landing.MAIN))
        assertFalse(WazeStayGuard.isColdStart(Landing.OURS))
        assertFalse(WazeStayGuard.isColdStart(Landing.UNKNOWN_HOME_COVERED))

        guard.onStartedInPanel(0, cold = false)
        assertEquals(0L, guard.holdRemainingMs(0))
        guard.onStartedInPanel(1_000, cold = true)
        guard.onStartedInPanel(5_000, cold = true) // a re-start within the same cold start
        assertEquals(8_000L, guard.holdRemainingMs(5_000))
        assertEquals(0L, guard.holdRemainingMs(13_000))
        guard.onStartedInPanel(20_000, cold = true) // a new cold start (Waze died again)
        assertEquals(WazeStayGuard.COLD_START_HOLD_MS, guard.holdRemainingMs(20_000))
    }

    @Test
    fun wazeOverHomeIsNeverLeftAfterFourPullsButKeepsAGrowingPauseAndACapPerWake() {
        // The car: four pulls in 25 s, then "leaving it to the periodic check", which never ran (our Home was hidden,
        // so the panel's own check was paused, and the guard's window had run out). 85 s until HOME was pressed.
        val pulls = mutableListOf<Long>()
        var leave: Decision.Leave? = null
        for (t in 0L..400_000L step 1_000L) {
            if (t > 0) assertTrue("still checking at $t", leave != null || guard.armed(t))
            when (val d = checkOverHome(t)) {
                is Decision.PullBack -> {
                    assertTrue(d.showHome)
                    pulls += t
                }
                is Decision.Leave -> {
                    assertEquals("logged once", null, leave)
                    leave = d
                }
                else -> Unit
            }
        }
        assertEquals(listOf(0L, 3_000L, 8_000L, 18_000L, 38_000L, 68_000L, 98_000L), pulls.take(7))
        assertEquals(WazeStayGuard.MAX_PULLS_PER_WAKE, pulls.size)
        assertEquals("Waze keeps leaving the panel (12 times); it comes back when Home is shown", leave?.why)
        assertFalse("given up for this wake: the timer stops", guard.armed(400_001))
        // The next wake starts over: Waze cold-started again (the panel lived on through ACC off)...
        guard.onStartedInPanel(500_000, cold = true)
        assertTrue(checkOverHome(501_000) is Decision.Wait)
        assertTrue(checkOverHome(512_000) is Decision.PullBack)
        // ...or a new panel.
        guard.reset()
        assertTrue(checkOverHome(600_000) is Decision.PullBack)
    }

    @Test
    fun theOwnersFullScreenOverHomeIsNeitherPulledNorWatched() {
        machine.expand()
        machine.timer(Timer.EXPAND_SETTLE)
        assertEquals(Decision.Stay, checkOverHome(1_000))
        assertFalse(guard.armed(1_000))
        guard.onStartedInPanel(2_000, cold = true)
        assertEquals("not even a Wait", Decision.Stay, checkOverHome(3_000))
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
