package app.clahome.car

import app.clahome.core.Clock
import app.clahome.core.DrivingState
import app.clahome.core.SpeedSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovingHysteresisTest {

    @Test
    fun turnsOnAboveFiveAtOnce() {
        val h = MovingHysteresis()
        h.update(5, 0)
        assertFalse(h.moving)
        assertNull(h.update(6, 100))
        assertTrue(h.moving)
    }

    @Test
    fun staysMovingWhileCreepingAndStopsOnlyAfterThreeSecondsBelowThree() {
        val h = MovingHysteresis()
        h.update(30, 0)
        // Slowing to 4 km/h in traffic: still moving (no flicker around the 5 km/h line).
        assertNull(h.update(4, 1_000))
        assertTrue(h.moving)
        // Below 3 km/h: a stop is pending, due 3 s later.
        assertEquals(5_000L, h.update(2, 2_000))
        assertTrue(h.moving)
        assertEquals(5_000L, h.update(0, 4_000))
        assertTrue(h.moving)
        // Pulling away again before the 3 s cancels the pending stop.
        assertNull(h.update(4, 4_500))
        assertTrue(h.moving)
        assertEquals(8_000L, h.update(0, 5_000))
        assertNull(h.update(0, 8_000))
        assertFalse(h.moving)
    }

    @Test
    fun theStopCompletesOnTimeWithoutANewFrame() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = Clock { testScheduler.currentTime }
        val input = MutableStateFlow(DrivingRules.Input(40, SpeedSource.CAN, night = false))
        val states = mutableListOf<DrivingState>()
        backgroundScope.launch(dispatcher) { input.withHysteresis(clock).collect { states += it } }
        runCurrent()
        assertTrue(states.last().moving)

        input.value = DrivingRules.Input(0, SpeedSource.CAN, night = false)
        runCurrent()
        assertTrue("still moving right after stopping", states.last().moving)
        assertEquals(0, states.last().speedKmh)
        // No further CAN frame arrives (identical frames don't re-emit): the timer completes the stop.
        advanceTimeBy(3_001)
        runCurrent()
        assertFalse(states.last().moving)
    }
}
