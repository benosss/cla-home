package app.clahome.car

import app.clahome.car.logcat.LineSource
import app.clahome.core.Climate
import app.clahome.core.Clock
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B7 after a restart: the CAN box sends the climate frame (0x03) only when the panel changes, so the last state the
 * car reported is saved (with its time) and shown until the car reports again. "—" only if it never reported one.
 */
class ClimatePersistenceTest {

    private class FakeStore(var saved: SavedClimate? = null) : ClimateStore {
        val writes = mutableListOf<SavedClimate>()
        var loads = 0

        override fun load(): SavedClimate? {
            loads++
            return saved
        }

        override fun save(saved: SavedClimate) {
            writes += saved
            this.saved = saved
        }
    }

    private fun TestScope.pipeline(store: ClimateStore?, wallMs: Long = WALL_MS) = CarLogPipeline(
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        clock = Clock { 0L },
        source = LineSource { emptyFlow() },
        wallClock = { wallMs },
        climateStore = store,
    )

    private val off = Climate(20f, 20f, fan = 0, auto = true, ac = false, recirc = true, defrost = false, on = false)
    private val auto21 = Climate(21.5f, 22f, fan = 4, auto = true, ac = true, recirc = false, defrost = false, on = true)

    @Test
    fun theSavedClimateShowsAfterARestartUntilTheCarReportsOne() = runTest {
        val store = FakeStore(SavedClimate(auto21, savedAtMs = WALL_MS - 3_600_000L))
        val p = pipeline(store)
        // Running info arrives, but no 0x03 (engine off, panel untouched): the saved state shows.
        p.process(RUNNING_35, live = true, nowMs = 1_000L)
        assertEquals(auto21, p.state.value.climate)
        assertTrue(p.state.value.hasData)
        assertTrue("showing it is not a new report", store.writes.isEmpty())
        // The car reports a different climate (switched off): it wins and is saved with the time.
        p.process(AIR_FRAME, live = true, nowMs = 2_000L)
        val reported = p.state.value.climate!!
        assertFalse(reported.on)
        assertEquals(20f, reported.leftC, 0f)
        assertEquals(listOf(SavedClimate(reported, WALL_MS)), store.writes)
        assertEquals("read once", 1, store.loads)
    }

    @Test
    fun nothingSavedMeansNoClimateUntilTheCarReportsOne() = runTest {
        val p = pipeline(FakeStore())
        p.onSeedDone()
        p.process(RUNNING_35, live = true, nowMs = 1_000L)
        assertNull("the UI shows —", p.state.value.climate)
        val noStore = pipeline(null)
        noStore.process(RUNNING_35, live = true, nowMs = 1_000L)
        assertNull(noStore.state.value.climate)
    }

    @Test
    fun aClimateReplayedFromTheSeedWinsOverTheSavedOne() = runTest {
        val store = FakeStore(SavedClimate(auto21, savedAtMs = 1L))
        val p = pipeline(store)
        // During the seed the saved state is held back, so the climate card can't pop for the swap.
        p.process(RUNNING_35, live = false, nowMs = 500L)
        assertNull(p.state.value.climate)
        p.process(AIR_FRAME, live = false, nowMs = 600L)
        p.onSeedDone()
        assertFalse("the seed's report, not the saved one", p.state.value.climate!!.on)
        assertEquals(1, store.writes.size)
    }

    @Test
    fun theSavedClimateShowsOnceTheSeedIsDone() = runTest {
        // The car-test case: "Off" before the restart, no 0x03 for 60 s after it.
        val p = pipeline(FakeStore(SavedClimate(off, savedAtMs = 1L)))
        p.process(RUNNING_35, live = false, nowMs = 500L)
        assertNull(p.state.value.climate)
        p.onSeedDone()
        assertEquals(off, p.state.value.climate)
    }

    @Test
    fun onlyAChangedClimateIsWritten() = runTest {
        val store = FakeStore()
        val p = pipeline(store)
        p.process(AIR_FRAME, live = true, nowMs = 1_000L)
        p.process(AIR_FRAME, live = true, nowMs = 2_000L)
        p.process(RUNNING_35, live = true, nowMs = 3_000L)
        assertEquals(1, store.writes.size)
        // The same state as the saved one (from an earlier process) is not written again either.
        val sameStore = FakeStore(store.saved)
        val again = pipeline(sameStore)
        again.process(AIR_FRAME, live = true, nowMs = 1_000L)
        assertEquals(store.saved!!.climate, again.state.value.climate)
        assertTrue(sameStore.writes.isEmpty())
    }

    @Test
    fun theCodecRoundTripsAndRejectsAnythingElse() {
        for (c in listOf(off, auto21, auto21.copy(defrost = true, fan = 7, leftC = 16f, rightC = 28.5f))) {
            val saved = SavedClimate(c, 1_795_190_000_000L)
            assertEquals(saved, ClimateCodec.decode(ClimateCodec.encode(saved)))
        }
        assertEquals("v1;21.5;22.0;4;1;1;0;0;1;42", ClimateCodec.encode(SavedClimate(auto21, 42L)))
        for (bad in listOf(
            null,
            "",
            "v2;21.5;22.0;4;1;1;0;0;1;42",
            "v1;21.5;22.0;4;1;1;0;0;1",
            "v1;21.5;22.0;9;1;1;0;0;1;42",
            "v1;x;22.0;4;1;1;0;0;1;42",
            "v1;NaN;22.0;4;1;1;0;0;1;42",
            "v1;21.5;22.0;4;1;2;0;0;1;42",
            "v1;21.5;22.0;4;1;1;0;0;1;-1",
            "v1;21.5;22.0;4;1;1;0;0;1;42;extra",
            "v1;" + "9".repeat(200),
        )) {
            assertNull(bad, ClimateCodec.decode(bad))
        }
    }

    private companion object {
        const val WALL_MS = 1_795_200_000_000L

        // Real lines from docs/fixtures/logs/raw-can-bt-session.log (0x35 running info, 0x03 climate: off, 20 °C).
        const val RUNNING_35 = "11-20 17:04:27.334 D/driverlog_canbox( 2099): canboxParse:[2e350b020100003fff8b000ab370c6]"
        const val AIR_FRAME = "11-20 17:07:33.733 D/driverlog_canbox( 2099): canboxParse:[2e030710000a0a000000d1]"
    }
}
