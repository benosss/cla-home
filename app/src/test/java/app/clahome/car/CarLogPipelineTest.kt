package app.clahome.car

import app.clahome.car.logcat.LineSource
import app.clahome.core.ButtonState
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.Gear
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.StockEvent
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replays the real captures through the whole pipeline (parser, decoder, reducer, key events). */
class CarLogPipelineTest {

    private fun TestScope.pipeline() = CarLogPipeline(
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = Clock { 0L },
        source = LineSource { emptyFlow() },
        wallClock = { 0L },
    )

    /** Replays [file] and returns the car state right after the last line at or before each requested time. */
    private suspend fun CarLogPipeline.replay(file: String, at: List<String> = emptyList(), live: Boolean = true): Map<String, CarState> {
        val wanted = at.map { it to Fixtures.timeOfDay(it) }.toMutableList()
        val out = HashMap<String, CarState>()
        for (line in Fixtures.lines(file)) {
            val t = Fixtures.timeMs(line) ?: continue
            while (wanted.isNotEmpty() && t > wanted.first().second) out[wanted.removeAt(0).first] = state.value
            process(line, live, t)
        }
        wanted.forEach { out[it.first] = state.value }
        return out
    }

    @Test
    fun rawSessionMatchesTheGroundTruth() = runTest {
        val p = pipeline()
        val states = p.replay("raw-can-bt-session.log", at = listOf("17:05:00.000"))
        val s = states.getValue("17:05:00.000")
        assertTrue(s.hasData)
        assertEquals(0, s.speedKmh)
        assertNotNull(s.outsideTempC)
        assertTrue("outside ${s.outsideTempC}", s.outsideTempC!! in 29.0f..29.5f)
        assertTrue(s.handbrake)
        assertTrue(s.lights.low)
        assertFalse(s.reverseActive)
        assertFalse(s.originalScreenActive)
        // This CAN box never reports P (iInP=false in every frame although the car was in P): gear row hidden.
        assertEquals(Gear.UNKNOWN, s.gear)
        assertEquals(70_129L, s.odometerKm)
        assertNull(s.rpm)
        assertFalse(s.tpmsSupported) // all four sensors read the fixed 260
        assertTrue(s.canboxVersion!!.startsWith("LY-Benz-V242"))
    }

    @Test
    fun wheelDoorsSessionTracksTheDoors() = runTest {
        // Decoded lines only (no raw frames): the fallback path.
        val p = pipeline()
        val s = p.replay(
            "wheel-doors-session.log",
            at = listOf("16:46:00.000", "16:47:20.000", "16:47:30.000", "16:49:30.000"),
        )
        // RHD: front LEFT is the passenger door, front RIGHT the driver's.
        assertTrue(s.getValue("16:46:00.000").doors.frontLeft)
        assertFalse(s.getValue("16:46:00.000").doors.frontRight)
        assertTrue(s.getValue("16:47:20.000").doors.frontRight)
        assertFalse(s.getValue("16:47:30.000").doors.frontRight)
        assertTrue(s.getValue("16:47:30.000").doors.frontLeft)
        assertFalse(s.getValue("16:49:30.000").doors.anyOpen)
        assertTrue(s.getValue("16:46:00.000").lights.low)
        assertTrue(s.getValue("16:46:00.000").handbrake)
        assertTrue(s.getValue("16:46:00.000").tpms != null)
        assertFalse(s.getValue("16:46:00.000").tpmsSupported)
    }

    @Test
    fun originalScreenFollowsTheStockView() = runTest {
        val p = pipeline()
        val s = p.replay("wheel-doors-session.log", at = listOf("16:47:09.400", "16:47:10.000"))
        assertFalse(s.getValue("16:47:09.400").originalScreenActive)
        assertTrue(s.getValue("16:47:10.000").originalScreenActive)
    }

    @Test
    fun wheelKeysBecomeInputEvents() = runTest {
        val p = pipeline()
        val events = mutableListOf<InputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { p.input.collect { events += it } }
        p.replay("wheel-doors-session.log")
        val keys = events.map { it.key to it.btnState }
        assertTrue(keys.contains(InputKey.PICK_UP to ButtonState.UP))
        assertTrue(keys.contains(InputKey.HANG_UP to ButtonState.UP))
        assertTrue(keys.contains(InputKey.VOL_ADD to ButtonState.DOWN))
        assertTrue(keys.contains(InputKey.VOL_ADD to ButtonState.UP))
        assertTrue(keys.contains(InputKey.MUTE to ButtonState.UP))
        assertTrue(keys.contains(InputKey.SPEECH to ButtonState.UP))
    }

    @Test
    fun knobSessionKeysAndAccEvents() = runTest {
        val p = pipeline()
        val events = mutableListOf<InputEvent>()
        val stock = mutableListOf<StockEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { p.input.collect { events += it } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { p.stockEvents.collect { stock += it } }
        p.replay("knob-session.log")
        runCurrent()
        val counts = events.groupingBy { it.key }.eachCount()
        assertEquals(14, counts[InputKey.TURN_LEFT])
        assertEquals(10, counts[InputKey.TURN_RIGHT])
        listOf(InputKey.PRESS, InputKey.UP, InputKey.DOWN, InputKey.LEFT, InputKey.RIGHT, InputKey.BACK, InputKey.HOME)
            .forEach { assertEquals(it.name, 1, counts[it]) }
        assertEquals(listOf(StockEvent.Standby, StockEvent.Wake), stock)
    }

    @Test
    fun seededLinesNeverProduceKeys() = runTest {
        val p = pipeline()
        val events = mutableListOf<InputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { p.input.collect { events += it } }
        val s = p.replay("knob-session.log", live = false)
        assertTrue(events.isEmpty())
        assertTrue(p.state.value.hasData)
        assertTrue(s.isEmpty())
    }
}
