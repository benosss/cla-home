package app.clahome.system.waze

import app.clahome.system.waze.WazeLaunchPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** First-launch robustness (device: after the first boot following install.sh the panel stayed black). */
class WazeLaunchPolicyTest {

    private val p = WazeLaunchPolicy()

    @Test
    fun landingOnOurDisplayWorksAndStartsANewCycle() {
        p.onStarted()
        assertEquals(Decision.Working, p.onLanding(Landing.OURS))
        assertEquals(0, p.attempts)
        p.onStarted()
        assertEquals(Decision.Working, p.onLanding(Landing.UNKNOWN_HOME_VISIBLE))
    }

    @Test
    fun aStartThatLandsNowhereIsRetriedWithAGrowingPauseThenFallsBack() {
        val pauses = mutableListOf<Long>()
        p.onStarted()
        while (true) {
            // A cold start can take seconds: look a few times before starting again.
            repeat(WazeLaunchPolicy.CHECKS_PER_ATTEMPT - 1) {
                assertEquals(Decision.CheckAgain(WazeLaunchPolicy.CHECK_MS), p.onLanding(Landing.NOWHERE))
            }
            when (val d = p.onLanding(Landing.NOWHERE)) {
                is Decision.Relaunch -> {
                    assertEquals(p.attempts + 1, d.attempt)
                    pauses += d.delayMs
                    p.onStarted()
                }
                is Decision.GiveUp -> {
                    assertTrue(d.why, d.why.startsWith("Waze never appeared"))
                    break
                }
                else -> error("unexpected $d")
            }
        }
        assertEquals(WazeLaunchPolicy.BACKOFF_MS, pauses)
        assertEquals(pauses.sorted(), pauses) // never shorter than the one before
        assertEquals(WazeLaunchPolicy.BACKOFF_MS.size + 1, p.attempts)
    }

    @Test
    fun aLateLandingDuringRetriesStillCounts() {
        p.onStarted()
        repeat(WazeLaunchPolicy.CHECKS_PER_ATTEMPT) { p.onLanding(Landing.NOWHERE) }
        p.onStarted()
        assertEquals(Decision.Working, p.onLanding(Landing.OURS))
    }

    @Test
    fun wazeOnTheMainDisplayIsResentTwiceThenTheStrategyFails() {
        p.onStarted()
        val first = p.onLanding(Landing.MAIN)
        assertTrue(first is Decision.Relaunch)
        assertEquals(WazeLaunchPolicy.BACKOFF_MS[0], (first as Decision.Relaunch).delayMs)
        p.onStarted()
        assertTrue(p.onLanding(Landing.UNKNOWN_HOME_COVERED) is Decision.Relaunch)
        p.onStarted()
        val last = p.onLanding(Landing.MAIN)
        assertEquals(Decision.GiveUp("Waze opened on the main display, not in the panel"), last)
    }

    @Test
    fun classifiesTheStacks() {
        assertEquals(Landing.OURS, classifyLanding(setOf(3), ours = 3, homeVisible = true))
        assertEquals(Landing.OURS, classifyLanding(setOf(0, 3), ours = 3, homeVisible = true))
        assertEquals(Landing.MAIN, classifyLanding(setOf(0), ours = 3, homeVisible = false))
        assertEquals("an old panel's display", Landing.NOWHERE, classifyLanding(setOf(2), ours = 3, homeVisible = true))
        assertEquals(Landing.NOWHERE, classifyLanding(emptySet(), ours = 3, homeVisible = true))
        assertEquals("our id unknown: any secondary display", Landing.OURS, classifyLanding(setOf(5), ours = null, homeVisible = true))
        assertEquals(Landing.UNKNOWN_HOME_VISIBLE, classifyLanding(null, ours = 3, homeVisible = true))
        assertEquals(Landing.UNKNOWN_HOME_COVERED, classifyLanding(null, ours = 3, homeVisible = false))
    }

    @Test
    fun checksTheFullScreenMove() {
        assertEquals(true, fullScreenLanded(setOf(0), ours = 3, homeVisible = false))
        assertEquals(false, fullScreenLanded(setOf(3), ours = 3, homeVisible = true))
        assertEquals("Home still in front: Waze didn't cover it", false, fullScreenLanded(null, ours = 3, homeVisible = true))
        assertNull(fullScreenLanded(null, ours = 3, homeVisible = false))
        assertNull(fullScreenLanded(emptySet(), ours = 3, homeVisible = false))
    }

    @Test
    fun eventLogKeepsTheLastTenWithABracketedTimeOfDay() {
        var now = 45_296_000L // 12:34:56 UTC
        val log = WazeEventLog(wallClockMs = { now }, zone = { ZoneOffset.UTC })
        assertEquals(listOf("[12:34:56] ACTIVITY_VIEW is working"), log.add("ACTIVITY_VIEW is working"))
        var last = emptyList<String>()
        repeat(12) { i ->
            now += 1_000
            last = log.add("event $i")
        }
        assertEquals(WazeEventLog.CAPACITY, last.size)
        assertEquals("[12:34:59] event 2", last.first())
        assertEquals("[12:35:08] event 11", last.last())
    }

    @Test
    fun theStampSurvivesTheDumpScrubber() {
        // The dump replaces 7+ digit runs (phone numbers); a stamp next to sizes must not look like one.
        val line = "[" + WazeEventLog.stamp(45_296_000L, ZoneOffset.UTC) + "] 1920x720"
        assertEquals(line, app.clahome.system.diag.DiagnosticsDump.scrub(line))
    }
}
