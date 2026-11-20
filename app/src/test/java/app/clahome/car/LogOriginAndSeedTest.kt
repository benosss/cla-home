package app.clahome.car

import app.clahome.car.logcat.LineAgeClassifier
import app.clahome.car.logcat.LineSource
import app.clahome.car.logcat.LogLine
import app.clahome.car.logcat.LogOriginFilter
import app.clahome.car.logcat.ResumeFilter
import app.clahome.core.Clock
import app.clahome.core.InputEvent
import app.clahome.core.SourceHealth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Log origin (I2), seed handling (H1, H2, E6) and resuming after a logcat restart (F1, F5). */
@OptIn(ExperimentalCoroutinesApi::class)
class LogOriginAndSeedTest {

    private fun TestScope.pipeline() = CarLogPipeline(
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = Clock { 0L },
        source = LineSource { emptyFlow() },
        wallClock = { 0L },
    )

    @Test
    fun theUidFieldIsParsedFromLogcatsUidFormat() {
        val system = LogLine.parse("11-20 17:05:39.870 D/listenlogread( 1000: 2099): <<<onWakeUp ECarLayer = ANDROID")!!
        assertEquals(1000, system.uid)
        assertEquals(2099, system.pid)
        assertEquals("listenlogread", system.tag)
        assertEquals("<<<onWakeUp ECarLayer = ANDROID", system.message)
        val app = LogLine.parse("11-20 17:05:39.870 D/driverlog_canbox(10123: 5555): canboxParse:[2e360a3fff000000000000000081]")!!
        assertEquals(10123, app.uid)
        assertEquals(5555, app.pid)
        assertEquals(LogLine.UID_NAMED, LogLine.parse("11-20 17:05:39.870 D/listenlogread( root: 1234): x")!!.uid)
        val plain = LogLine.parse("11-20 17:05:39.870 D/listenlogread( 2099): x")!!
        assertEquals(LogLine.UID_ABSENT, plain.uid)
        assertEquals(2099, plain.pid)
    }

    @Test
    fun onceUidsAreSeenOnlyTheSystemUidCounts() {
        val f = LogOriginFilter()
        assertTrue("fixtures without a uid field are accepted", f.accept(LogLine.parse("11-20 17:05:39.870 D/listenlogread( 2099): x")!!))
        assertTrue(f.degraded)
        assertTrue(f.accept(LogLine.parse("11-20 17:05:39.870 D/listenlogread( 1000: 2099): x")!!))
        assertFalse(f.degraded)
        assertFalse(f.accept(LogLine.parse("11-20 17:05:39.870 D/listenlogread(10123: 5555): x")!!))
        assertFalse(f.accept(LogLine.parse("11-20 17:05:39.870 D/listenlogread( root: 1): x")!!))
        assertFalse("no uid any more: can't be the stock launcher", f.accept(LogLine.parse("11-20 17:05:39.870 D/listenlogread( 2099): x")!!))
        assertEquals(3L, f.rejected)
    }

    @Test
    fun forgedStockLinesFromAnotherAppNeverActOrSetThePid() = runTest {
        val p = pipeline()
        val keys = mutableListOf<InputEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { p.input.collect { keys += it } }
        p.process("11-20 17:05:30.000 D/driverlog_canbox( 1000: 2099): canboxParse:[2e360a3fff000000000000000081]", true, 1)
        assertEquals(2099, p.stockPid.value)
        // Another app logs a knob press and a speed frame with the stock tags.
        val press = "listenlogread<<<onHandleIdriver\t\tEIdriverEnum--PRESS;\tEBtnStateEnum--BTN_UP"
        p.process("11-20 17:05:31.000 D/com.touchus.benchilauncher.MainService(10123: 6666): $press", true, 2)
        testScheduler.runCurrent()
        assertTrue(keys.isEmpty())
        assertEquals(2099, p.stockPid.value)
        // The same line from the stock launcher's uid is a key.
        p.process("11-20 17:05:32.000 D/com.touchus.benchilauncher.MainService( 1000: 2099): $press", true, 2_000)
        testScheduler.runCurrent()
        assertEquals(1, keys.size)
        assertTrue(p.health.value.detail!!.contains("1 foreign lines dropped"))
    }

    @Test
    fun seedLinesNeverMarkTheSourceHealthyAndShowAsStaleUntilALiveLine() = runTest {
        val p = pipeline()
        for (line in Fixtures.lines("knob-session.log").take(80)) p.process(line, live = false, nowMs = 1_000)
        assertTrue(p.state.value.hasData)
        assertTrue("replayed values are the last known ones, not live", p.state.value.stale)
        assertNull("the watchdog must still see a dead MainService", p.health.value.lastFrameAtMs)
        assertEquals(SourceHealth.Status.STOPPED, p.health.value.status)
        p.process("11-20 17:05:30.000 D/driverlog_canbox( 2099): canboxParse:[2e360a3fff000000000000000081]", true, 2_000)
        assertFalse(p.state.value.stale)
        assertEquals(SourceHealth.Status.OK, p.health.value.status)
    }

    @Test
    fun theSeedRebuildsStandbyAfterTheStockLauncherForceStoppedUs() = runTest {
        // knob-session.log: ACC off at 17:06:57, onEnterStandbyMode at 17:06:58.4, ACC on 17:07:30, onWakeUp 17:07:33.5.
        val inStandby = pipeline()
        for (line in Fixtures.lines("knob-session.log")) {
            val t = Fixtures.timeMs(line) ?: continue
            if (t > Fixtures.timeOfDay("17:07:10.000")) break
            inStandby.process(line, live = false, nowMs = 0)
        }
        assertNull(inStandby.restoredAcc.value)
        inStandby.onSeedDone()
        assertEquals(RestoredAcc(standby = true, fromSeed = true), inStandby.restoredAcc.value)

        val awake = pipeline()
        Fixtures.lines("knob-session.log").forEach { awake.process(it, live = false, nowMs = 0) }
        awake.onSeedDone()
        assertEquals(false, awake.restoredAcc.value!!.standby)

        // ACC already on, onWakeUp not logged yet: iAccOpen=true in the base info wins.
        val waking = pipeline()
        for (line in Fixtures.lines("knob-session.log")) {
            val t = Fixtures.timeMs(line) ?: continue
            if (t > Fixtures.timeOfDay("17:07:31.000")) break
            waking.process(line, live = false, nowMs = 0)
        }
        waking.onSeedDone()
        assertEquals(false, waking.restoredAcc.value!!.standby)
    }

    @Test
    fun anActiveCallWithNoBluetoothTrafficForAQuarterHourEnds() {
        val t = app.clahome.car.decode.CallTracker { 0L }
        t.apply("tag-bt2MG: onPhoneStatus() CONNECTED", 0, live = true)
        t.apply("tag-bt2IG: talking", 1_000, live = true)
        assertTrue(t.state.isActive)
        assertFalse(t.expire(1_000 + app.clahome.car.decode.CallTracker.ACTIVE_TIMEOUT_MS - 1))
        assertTrue(t.expire(1_000 + app.clahome.car.decode.CallTracker.ACTIVE_TIMEOUT_MS + 1))
        assertFalse(t.state.isActive)
    }

    @Test
    fun aRestartedFollowerResumesAfterTheLastLineItDelivered() {
        val last = "11-20 17:05:39.870 D/listenlogread( 1000: 2099): <<<b"
        val r = ResumeFilter(last)
        assertEquals(listOf("-T", "11-20 17:05:39.870"), r.followArgs().toList())
        assertFalse(r.isNew("11-20 17:05:39.100 D/listenlogread( 1000: 2099): <<<older"))
        assertFalse("same ms, before it", r.isNew("11-20 17:05:39.870 D/listenlogread( 1000: 2099): <<<a"))
        assertFalse("the line itself", r.isNew(last))
        assertTrue("same ms, after it", r.isNew("11-20 17:05:39.870 D/listenlogread( 1000: 2099): <<<c"))
        assertTrue(r.isNew("11-20 17:05:41.000 D/listenlogread( 1000: 2099): <<<d"))
        assertEquals(listOf("-T", "1"), ResumeFilter(null).followArgs().toList())
    }

    @Test
    fun linesReplayedSecondsLateAreStateOnly() {
        val cal = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 20, 17, 5, 40); set(Calendar.MILLISECOND, 0) }
        var wall = cal.timeInMillis
        var elapsed = 0L
        val c = LineAgeClassifier({ wall }, { elapsed })
        assertTrue("just logged", c.isLive("11-20 17:05:39.500 D/listenlogread( 1000: 2099): x"))
        assertFalse("pressed 5 s ago, while logcat was down", c.isLive("11-20 17:05:35.000 D/listenlogread( 1000: 2099): x"))
        // New Year: a December line read on 1 January is from last year (a minute old, not 11 months ahead).
        val ny = Calendar.getInstance().apply { set(2027, Calendar.JANUARY, 1, 0, 0, 30); set(Calendar.MILLISECOND, 0) }
        wall = ny.timeInMillis
        assertFalse(c.isLive("12-31 23:59:30.000 D/listenlogread( 1000: 2099): x"))
        assertTrue(c.isLive("01-01 00:00:29.900 D/listenlogread( 1000: 2099): x"))
        // Clocks that disagree (lines steadily "old" for 10 s of real time): the check turns itself off.
        repeat(60) {
            elapsed += 500
            c.isLive("12-31 23:00:00.000 D/listenlogread( 1000: 2099): x")
        }
        assertTrue(c.isLive("12-31 23:00:00.000 D/listenlogread( 1000: 2099): x"))
    }
}
