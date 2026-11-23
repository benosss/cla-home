package app.clahome.car

import app.clahome.car.logcat.LineSource
import app.clahome.core.ButtonState
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.Gear
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.SourceHealth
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
        assertEquals("LY-Benz-V242", s.canboxVersion)
        // Fuel: the cluster showed about half a tank, but this CAN box has no fuel field at all (neither the
        // raw frames nor the stock CarRunInfo carry one), and range reads 0 with the engine off.
        assertNull(s.fuelL100)
        assertNull(s.rangeKm)
        assertFalse(s.stale)
    }

    @Test
    fun rawSessionAcrossTheAccDipAndTheWakeBurst() = runTest {
        val p = pipeline()
        val s = p.replay("raw-can-bt-session.log", at = listOf("17:06:59.000", "17:07:34.000", "17:09:30.000"))
        // 17:06:56: the low beam went off and ACC dropped (standby 17:06:58), back at 17:07:30-33.
        assertFalse(s.getValue("17:06:59.000").lights.low)
        val woken = s.getValue("17:07:34.000")
        assertTrue(woken.lights.low)
        // The CAN box re-sent everything after the wake: climate, doors (passenger door open), radar.
        val climate = woken.climate!!
        assertEquals(20.0f, climate.leftC, 0.01f)
        assertEquals(20.0f, climate.rightC, 0.01f)
        assertFalse(climate.on)
        assertTrue(woken.doors.frontLeft)
        assertFalse(woken.doors.frontRight)
        assertTrue(woken.seatbeltWarning)
        assertEquals(12, woken.radar!!.rearLeft)
        assertEquals(12, woken.radar!!.frontRight)
        // 0x35 reported the handbrake off for 70 ms at 17:07:27.2; it's on again (as on the cluster).
        assertTrue(s.getValue("17:09:30.000").handbrake)
        // The trip survived the 35 s ACC dip.
        assertEquals(5, s.getValue("17:09:30.000").tripTimeMin)
        assertEquals(2099, p.stockPid.value)
    }

    @Test
    fun healthReportsFramesPerSecondAndGoesStale() = runTest {
        val p = pipeline()
        var last = 0L
        for (line in Fixtures.lines("raw-can-bt-session.log")) {
            val t = Fixtures.timeMs(line) ?: continue
            if (t > Fixtures.timeOfDay("17:05:00.000")) break
            p.process(line, live = true, nowMs = t)
            last = t
        }
        val h = p.health.value
        assertEquals(SourceHealth.Status.OK, h.status)
        assertEquals("logcat", h.source)
        // ~3 CAN frames and ~1.5 decoded lines per second in this capture.
        assertTrue("fps ${h.framesPerSecond}", h.framesPerSecond!! in 2f..8f)
        assertTrue(h.detail!!.contains("frames/s"))

        p.checkHealth(last + 10_000)
        assertEquals(SourceHealth.Status.OK, p.health.value.status)
        p.checkHealth(last + CarLogPipeline.STALE_MS + 2_000)
        assertEquals(SourceHealth.Status.STALE, p.health.value.status)
        assertTrue(p.state.value.stale)
        // Frames again: live.
        p.process("11-20 17:05:30.000 D/driverlog_canbox( 2099): canboxParse:[2e360a3fff000000000000000081]", true, last + 40_000)
        assertEquals(SourceHealth.Status.OK, p.health.value.status)
        assertFalse(p.state.value.stale)
    }

    @Test
    fun aRestartedStockProcessShowsUpAsANewPid() = runTest {
        val p = pipeline()
        assertNull(p.stockPid.value)
        p.process("11-20 17:05:30.000 D/driverlog_canbox( 2099): canboxParse:[2e360a3fff000000000000000081]", false, 0)
        assertNull("seeded lines may come from an older process", p.stockPid.value)
        p.process("11-20 17:05:31.000 D/driverlog_canbox( 2099): canboxParse:[2e360a3fff000000000000000081]", true, 1)
        assertEquals(2099, p.stockPid.value)
        p.process("11-20 17:15:31.000 D/listenlogread( 3150): <<<onWakeUp ECarLayer = ANDROID", true, 2)
        assertEquals(3150, p.stockPid.value)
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

    @Test
    fun theStockMediaRestoreLineIsALiveStockEvent() = runTest {
        val p = pipeline()
        val stock = mutableListOf<StockEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { p.stockEvents.collect { stock += it } }
        // Seeded (old) lines never trigger an action; the other ENTERACC lines aren't the restore.
        p.process("11-23 10:05:51.000 E/ENTERACC( 1000: 2493): VariableManage.musicType = 5", false, 0)
        p.process("11-23 10:05:52.000 E/ENTERACC( 1000: 2493): enterAcc VariableManage.iAccOff = false", true, 1)
        p.process("11-23 10:05:52.100 E/ENTERACC( 1000: 2493): wakeUpFromAcc end", true, 2)
        runCurrent()
        assertTrue(stock.isEmpty())
        p.process("11-23 10:05:53.000 E/ENTERACC( 1000: 2493): VariableManage.musicType = 5", true, 3)
        p.process("11-23 10:05:54.000 E/ENTERACC( 1000: 2493): VariableManage.musicType = 0", true, 4)
        runCurrent()
        assertEquals(listOf(StockEvent.MediaRestore(5), StockEvent.MediaRestore(0)), stock)
        // Another app writing the stock tag doesn't count (I2).
        p.process("11-23 10:05:55.000 E/ENTERACC( 10123: 4444): VariableManage.musicType = 5", true, 5)
        runCurrent()
        assertEquals(2, stock.size)
    }

    @Test
    fun musicTypeParsesOnlyTheRecoverMediaLine() {
        assertEquals(5, app.clahome.car.decode.StockLogParser.musicType("VariableManage.musicType = 5"))
        assertEquals(0, app.clahome.car.decode.StockLogParser.musicType(" VariableManage.musicType = 0 "))
        assertNull(app.clahome.car.decode.StockLogParser.musicType("enterAcc VariableManage.iAccOff = true"))
        assertNull(app.clahome.car.decode.StockLogParser.musicType("VariableManage.musicType = x"))
        assertNull(app.clahome.car.decode.StockLogParser.musicType("VariableManage.musicType = 12345"))
    }
}
