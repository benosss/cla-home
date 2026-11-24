package app.clahome.system

import app.clahome.core.Clock
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.StartupCoverState
import app.clahome.core.WazeStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The switch-on cover's rules: it stays until music, Waze and Home are all settled (or the 20 s cap), always plays
 * the sweep, lifts 450 ms after ready, and goes at once for a tap, standby, a call or reverse.
 */
class StartupCoverTest {
    private var now = 100_000L
    private val clock = Clock { now }
    private val cover = StartupCover(clock)

    private val settled = CoverProbe(homeVisible = true, topPackage = Packages.SELF, wazeSettled = true, musicPlaying = true)

    private fun at(ms: Long, probe: CoverProbe): StartupCoverState? {
        now = 100_000L + ms
        return cover.update(probe)
    }

    @Test
    fun readyOnlyAfterTheSweepEvenWhenEverythingIsSettled() {
        cover.start()
        assertNull(at(150, settled)!!.readyAtMs)
        val ready = at(1_200, settled)!!
        assertEquals(101_200L, ready.readyAtMs)
        assertNotNull(at(1_500, settled))
        assertNull("gone 450 ms after ready", at(1_650, settled))
        assertNull(cover.state)
    }

    @Test
    fun waitsForWazeAndHomeThenLifts() {
        cover.start()
        val waze = settled.copy(wazeSettled = false, homeVisible = false, topPackage = Packages.WAZE)
        assertNull(at(5_000, waze)!!.readyAtMs)
        val homeBack = at(8_000, waze.copy(homeVisible = true, topPackage = Packages.SELF))!!
        assertEquals(108_000L, homeBack.homeDoneAtMs)
        assertNull(homeBack.navDoneAtMs)
        assertNull(homeBack.readyAtMs)
        val ready = at(13_000, settled)!!
        assertEquals(113_000L, ready.navDoneAtMs)
        assertEquals("Home kept its first time", 108_000L, ready.homeDoneAtMs)
        assertEquals(113_000L, ready.readyAtMs)
    }

    @Test
    fun homeAndWazeAreCheckedAgainUntilReady() {
        cover.start()
        at(2_000, settled.copy(wazeSettled = false))
        // The restored music app jumps over Home: Home is not done any more.
        val covered = at(3_000, settled.copy(wazeSettled = false, homeVisible = false, topPackage = Packages.SPOTIFY))!!
        assertNull(covered.homeDoneAtMs)
        assertNotNull("music stays done", covered.musicDoneAtMs)
    }

    @Test
    fun musicIsDoneWhenNoRestoreCameOrTheRestoreGaveUp() {
        cover.start()
        val quiet = settled.copy(musicPlaying = false, wakeAtMs = 100_000L)
        assertNull(at(4_000, quiet)!!.musicDoneAtMs)
        assertEquals(104_500L, at(4_500, quiet)!!.musicDoneAtMs)

        cover.skip()
        now = 200_000L
        cover.start()
        val restoring = quiet.copy(restoreAtMs = 201_500L)
        assertNull("a restore is waited for", at(105_000, restoring)!!.musicDoneAtMs)
        assertNotNull("but not for ever", at(110_500, restoring)!!.musicDoneAtMs)
    }

    @Test
    fun theCapLiftsItWhateverIsLeft() {
        cover.start()
        val stuck = CoverProbe(topPackage = Packages.WAZE)
        assertNull(at(19_850, stuck)!!.readyAtMs)
        assertEquals(120_000L, at(20_000, stuck)!!.readyAtMs)
        assertNull(at(20_450, stuck))
    }

    @Test
    fun callAndReverseTakeItDownAtOnce() {
        for (probe in listOf(settled.copy(callActive = true), settled.copy(reverseActive = true))) {
            cover.start()
            assertNull(at(500, probe))
            assertNull(cover.state)
        }
    }

    @Test
    fun aWakeKeepsARunningCoverAndRestartsOnlyOneThatIsLifting() {
        val first = cover.start()
        now += 9_000
        assertSame("the boot's cover stays for the car's own wake", first, cover.start())
        at(9_200, settled)
        assertNotNull(cover.state!!.readyAtMs)
        val again = cover.start()
        assertEquals(now, again.startedAtMs)
    }

    @Test
    fun aBootCoverWaitsForTheCarsOwnWakeBeforeTheMusicCounts() {
        cover.start()
        val boot = settled.copy(musicPlaying = false, wakeAtMs = null)
        assertNull("no wake yet: the stock launcher still has to reopen its screen", at(8_000, boot)!!.readyAtMs)
        val woke = boot.copy(wakeAtMs = 109_000L)
        assertNull(at(13_000, woke)!!.readyAtMs)
        assertEquals("4.5 s after the wake", 113_500L, at(13_500, woke)!!.readyAtMs)
    }

    @Test
    fun wazeFocusedInsideOurPanelStillCountsAsHomeInFront() {
        cover.start()
        // Car test 2026-11-24: with Waze in the panel Android reported Waze as the focused app; the cover sat to the cap.
        val ready = at(1_500, settled.copy(topPackage = Packages.WAZE, wazeSettled = true))!!
        assertNotNull(ready.homeDoneAtMs)
        assertNotNull(ready.readyAtMs)
        cover.skip()
        cover.start()
        assertNull("Waze full screen is not Home", at(1_500, settled.copy(topPackage = Packages.WAZE, wazeSettled = false))!!.homeDoneAtMs)
    }

    @Test
    fun wazeIsSettledOnlyOnOurDisplayOrWhenThereIsNothingToWaitFor() {
        val panel = { displays: Set<Int>? -> StartupCover.wazeSettled(true, WazeStrategy.ACTIVITY_VIEW, Page.HOME, displays, Packages.SELF) }
        assertTrue(panel(setOf(3)))
        assertFalse("still on the main display", panel(setOf(0)))
        assertFalse("on both while moving", panel(setOf(0, 3)))
        assertFalse("not started yet", panel(emptySet()))
        assertTrue("unreadable, not in front", panel(null))
        assertFalse("unreadable, in front", StartupCover.wazeSettled(true, WazeStrategy.ACTIVITY_VIEW, Page.HOME, null, Packages.WAZE))
        assertTrue("not installed", StartupCover.wazeSettled(false, WazeStrategy.ACTIVITY_VIEW, Page.HOME, setOf(0), Packages.WAZE))
        assertTrue("panel not on screen", StartupCover.wazeSettled(true, WazeStrategy.ACTIVITY_VIEW, Page.MEDIA, emptySet(), Packages.SELF))
        assertTrue("a tile, no panel display", StartupCover.wazeSettled(true, WazeStrategy.TILE, Page.HOME, emptySet(), Packages.SELF))
    }
}
