package app.clahome.car

import app.clahome.core.CarDataSource
import app.clahome.core.CarState
import app.clahome.core.Clock
import app.clahome.core.SourceHealth
import app.clahome.core.SourceHealth.Status
import app.clahome.core.StockEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StockEventsAndSourcesTest {

    @Test
    fun accArrivesTwiceButCountsOnce() = runTest {
        var now = 0L
        val source = StockEventSourceImpl(Clock { now })
        val events = mutableListOf<StockEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { source.events.collect { events += it } }

        source.onTrusted(StockEvent.Standby) // the broadcast
        now = 40
        source.onTrusted(StockEvent.Standby) // the stock launcher's log line
        assertTrue(source.status.value.standby)
        now = 35_000
        source.onTrusted(StockEvent.Wake)
        now = 35_100
        source.onTrusted(StockEvent.Wake)
        assertFalse(source.status.value.standby)
        source.onTrusted(StockEvent.Zlink("CONNECTED", "carplay_wireless"))
        source.onTrusted(StockEvent.Zlink("CONNECTED", "carplay_wireless"))
        runCurrent()
        assertEquals(
            listOf(
                StockEvent.Standby,
                StockEvent.Wake,
                StockEvent.Zlink("CONNECTED", "carplay_wireless"),
                StockEvent.Zlink("CONNECTED", "carplay_wireless"),
            ),
            events,
        )
        assertEquals("carplay_wireless", source.status.value.zlinkPhoneMode)
        // A real second ACC cycle later is reported again.
        now = 600_000
        source.onTrusted(StockEvent.Standby)
        runCurrent()
        assertEquals(StockEvent.Standby, events.last())
    }

    @Test
    fun rateMeterAveragesOverTheWindow() {
        val m = RateMeter(windowSeconds = 10)
        assertEquals(0f, m.perSecond(0), 0f)
        repeat(30) { m.record(it * 100L) } // 30 messages within 3 s
        assertEquals(10f, m.perSecond(2_999), 0.01f)
        assertEquals(3f, m.perSecond(9_999), 0.01f)
        assertEquals(0f, m.perSecond(20_000), 0.01f)
    }

    private class FakeSource(status: Status, lastFrame: Long?, val name: String) : CarDataSource {
        override val state = MutableStateFlow(CarState(canboxVersion = name))
        override val health = MutableStateFlow(SourceHealth(source = name, status = status, lastFrameAtMs = lastFrame))
    }

    @Test
    fun theFallbackSourcePicksTheFirstHealthyOne() {
        fun h(status: Status, last: Long?) = SourceHealth(status = status, lastFrameAtMs = last)
        assertEquals(0, FallbackCarDataSource.pick(listOf(h(Status.OK, 1), h(Status.OK, 1))))
        assertEquals(1, FallbackCarDataSource.pick(listOf(h(Status.STALE, 1), h(Status.OK, 1))))
        assertEquals(0, FallbackCarDataSource.pick(listOf(h(Status.STALE, 1), h(Status.ERROR, null))))
        assertEquals(1, FallbackCarDataSource.pick(listOf(h(Status.STARTING, null), h(Status.STALE, 5))))
        assertEquals(0, FallbackCarDataSource.pick(listOf(h(Status.STOPPED, null), h(Status.STOPPED, null))))
    }

    @Test
    fun theFallbackSourceSwitchesWhenThePrimaryGoesQuiet() = runTest {
        val logcat = FakeSource(Status.OK, 1, "logcat")
        val bridge = FakeSource(Status.OK, 1, "bridge")
        val combined = FallbackCarDataSource(backgroundScope, listOf(logcat, bridge))
        val seen = mutableListOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { combined.state.collect { seen += it.canboxVersion } }
        runCurrent()
        logcat.health.value = logcat.health.value.copy(status = Status.STALE)
        runCurrent()
        assertEquals("bridge", combined.state.value.canboxVersion)
        logcat.health.value = logcat.health.value.copy(status = Status.OK)
        runCurrent()
        assertEquals(listOf("logcat", "bridge", "logcat"), seen)
    }
}
