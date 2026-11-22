package app.clahome.car

import app.clahome.core.ButtonState
import app.clahome.core.CallState
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.Clock
import app.clahome.core.DrivingState
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.SpeedSource
import app.clahome.core.StockEvent
import app.clahome.core.UiAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speed fusion and fail-closed lockouts (A12, G1, H3), standby restore (H2), call-aware knob (F4/G1), climate (B7). */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeedFusionAndRestoreTest {

    private fun can(speed: Int?, atMs: Long, stale: Boolean = false) = CarState(speedKmh = speed, lastFrameAtMs = atMs, stale = stale)

    @Test
    fun aStaleCanZeroNeverKeepsTheCarParkedWhileGpsSaysItMoves() {
        val f = SpeedFusion()
        assertEquals(SpeedSource.CAN, f.fuse(can(0, 0), null, 1_000).source)
        // The stock process dies at a red light: CAN goes stale at 0 km/h, the car pulls away, GPS says 40.
        val i = f.fuse(can(0, 0, stale = true), SpeedFusion.GpsSample(40, 20_000), 20_500)
        assertEquals(SpeedSource.GPS, i.source)
        assertEquals(40, i.speedKmh)
        // Even without the stale flag, a CAN frame older than the stale window doesn't count.
        assertEquals(SpeedSource.GPS, SpeedFusion().fuse(can(0, 0), SpeedFusion.GpsSample(40, 30_000), 30_000).source)
    }

    @Test
    fun gpsOverridesACanSpeedThatKeepsReadingStopped() {
        val f = SpeedFusion()
        var t = 0L
        // CAN fresh at 0 while GPS reports 60 km/h: overridden once GPS has held > 10 km/h for 5 s.
        while (t < SpeedFusion.GPS_OVERRIDE_HOLD_MS) {
            assertEquals(SpeedSource.CAN, f.fuse(can(0, t), SpeedFusion.GpsSample(60, t), t).source)
            t += 1_000
        }
        val i = f.fuse(can(0, t), SpeedFusion.GpsSample(60, t), t)
        assertEquals(SpeedSource.GPS, i.source)
        assertTrue(f.gpsOverrodeCan)
        // A real CAN speed wins over GPS.
        assertEquals(55, f.fuse(can(55, t), SpeedFusion.GpsSample(60, t), t).speedKmh)
        // GPS jitter while parked (under 10 km/h) never overrides.
        val parked = SpeedFusion()
        for (s in 0..20) assertEquals(SpeedSource.CAN, parked.fuse(can(0, s * 1_000L), SpeedFusion.GpsSample(7, s * 1_000L), s * 1_000L).source)
    }

    @Test
    fun withNoFreshSourceTheLockoutHoldsItsLastState() = runTest {
        val f = SpeedFusion()
        val moving = f.fuse(can(50, 0), null, 0)
        assertTrue(moving.fresh)
        val lost = f.fuse(can(50, 0, stale = true), null, 30_000)
        assertFalse(lost.fresh)
        assertEquals(50, lost.speedKmh)
        assertEquals(SpeedSource.NONE, lost.source)

        val input = MutableStateFlow(moving)
        val states = mutableListOf<DrivingState>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        backgroundScope.launch(dispatcher) { input.withHysteresis(Clock { testScheduler.currentTime }).collect { states += it } }
        testScheduler.advanceTimeBy(100)
        input.value = DrivingRules.Input(0, SpeedSource.NONE, night = false, fresh = false)
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertTrue("never unlocks from an old sample", states.last().moving)
    }

    @Test
    fun theStatelessPickTreatsStaleCanAsMissing() {
        assertEquals(SpeedSource.GPS, DrivingRules.input(CarState(speedKmh = 0, stale = true), 30).source)
        assertFalse(DrivingRules.input(CarState(speedKmh = 0, stale = true), null).fresh)
    }

    private class MemoryAccStore(var saved: Boolean? = null) : AccStore {
        override fun load(): Boolean? = saved
        override fun save(standby: Boolean) {
            saved = standby
        }
    }

    @Test
    fun standbyIsRestoredFromTheSeedWithoutEmittingEvents() = runTest {
        val store = MemoryAccStore()
        val src = StockEventSourceImpl(Clock { 0L }, store)
        val events = mutableListOf<StockEvent>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { src.events.collect { events += it } }
        assertFalse(src.status.value.restored)
        src.onRestored(RestoredAcc(standby = true, fromSeed = true))
        testScheduler.runCurrent()
        assertTrue(src.status.value.standby)
        assertTrue(src.status.value.restored)
        assertTrue("state only: no CAR_WAKE handoff, no mute reset", events.isEmpty())
        assertEquals(true, store.saved)
    }

    @Test
    fun aLiveEventBeatsTheSeedAndTheSavedValue() {
        val src = StockEventSourceImpl(Clock { 0L }, MemoryAccStore(saved = true))
        src.onTrusted(StockEvent.Wake)
        src.loadSaved()
        src.onRestored(RestoredAcc(standby = true, fromSeed = true))
        assertFalse(src.status.value.standby)
        assertTrue(src.status.value.restored)
    }

    @Test
    fun theSavedValueAppliesUntilTheSeedSaysOtherwise() {
        val src = StockEventSourceImpl(Clock { 0L }, MemoryAccStore(saved = true))
        src.loadSaved()
        assertTrue(src.status.value.standby)
        assertFalse("still waiting for the seed", src.status.value.restored)
        src.onRestored(RestoredAcc(standby = false, fromSeed = true))
        assertFalse(src.status.value.standby)
        // A seed with nothing about ACC keeps what we had.
        val quiet = StockEventSourceImpl(Clock { 0L }, MemoryAccStore(saved = true))
        quiet.loadSaved()
        quiet.onRestored(RestoredAcc(standby = null, fromSeed = true))
        assertTrue(quiet.status.value.standby)
        assertTrue(quiet.status.value.restored)
    }

    @Test
    fun onHomeTheKnobAnswersTheCallCardInsteadOfTogglingTheHiddenMusic() {
        val m = InputMapper()
        val home = InputContext(page = Page.HOME, homeVisible = true, callActive = true, callCardShown = true)
        fun ev(k: InputKey, s: ButtonState = ButtonState.UP) = InputEvent(k, s, 0)
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS), home))
        assertEquals(UiAction.FocusNext, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN), home))
        assertEquals(UiAction.FocusPrev, m.map(ev(InputKey.TURN_LEFT, ButtonState.DOWN), home))
        // Without the card the push is still Activate: the UI plays/pauses on Home (F4, owner decision 2026-11-21).
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS), home.copy(callCardShown = false, callActive = false)))
        // Which overlays count: the ringing/dialing card, not the compact active-call banner, not on the Phone page.
        assertTrue(callCardShown(OverlayEvent.Call(CallState.Ringing("A", null)), Page.HOME))
        assertFalse(callCardShown(OverlayEvent.Call(CallState.Active("A", null, 0)), Page.HOME))
        assertFalse(callCardShown(OverlayEvent.Call(CallState.Ringing("A", null)), Page.PHONE))
        assertFalse(callCardShown(OverlayEvent.Warning("t", app.clahome.core.WarningKind.OTHER, "x"), Page.HOME))
    }

    @Test
    fun theClimateCardOnlyCountsWhatTheDriverSets() {
        val auto = Climate(21f, 21f, fan = 2, auto = true, ac = true, recirc = false, defrost = false)
        assertEquals("AUTO stepping the fan is not a panel change", CarRules.climateControls(auto), CarRules.climateControls(auto.copy(fan = 5)))
        assertTrue(CarRules.climateControls(auto) != CarRules.climateControls(auto.copy(rightC = 22f)))
        val manual = auto.copy(auto = false)
        assertTrue("a manual fan change is the driver's", CarRules.climateControls(manual) != CarRules.climateControls(manual.copy(fan = 5)))
    }
}
