package app.clahome.ui

import app.clahome.core.StartupCoverState
import app.clahome.ui.overlay.CoverMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cover's needle (design 4a): sweep full and back, honest progress, blips, the slam and the cut. */
class StartupCoverMotionTest {
    private val start = StartupCoverState(startedAtMs = 0L)

    @Test
    fun ignitionSweepGoesToTheEndOfTheRedZoneAndBack() {
        assertEquals(0f, CoverMotion.value(0f, start), 1e-4f)
        assertEquals(CoverMotion.VMAX, CoverMotion.value(0.5f, start), 1e-3f)
        val back = CoverMotion.value(1.2f, start)
        assertTrue("back down to the real progress, $back", back < 0.4f)
    }

    @Test
    fun progressCreepsWhileWaitingAndNeverReachesTheRedZone() {
        var last = 0f
        for (t in 2..19) {
            val p = CoverMotion.progress(t.toFloat(), start)
            assertTrue(p >= last)
            assertTrue(p < 0.9f)
            last = p
        }
    }

    @Test
    fun aFinishedStepFillsItsShareAndBlips() {
        val music = start.copy(musicDoneAtMs = 3_000L)
        assertEquals(0.35f + 0.55f * 0.85f * (1f - kotlin.math.exp(-4f / 5f)) + 0.10f * 0.6f * (1f - kotlin.math.exp(-4f)), CoverMotion.progress(4f, music), 1e-3f)
        val kick = CoverMotion.value(3.09f, music) - CoverMotion.progress(3.09f, music)
        assertTrue("the blip kicks the needle up, $kick", kick > 0.05f)
    }

    @Test
    fun theSlamReachesTheEndAndTheCutFadesOut() {
        val ready = StartupCoverState(startedAtMs = 0L, musicDoneAtMs = 2_000L, navDoneAtMs = 12_000L, homeDoneAtMs = 12_000L, readyAtMs = 12_000L)
        assertEquals(CoverMotion.VMAX, CoverMotion.value(12.2f, ready), 0.03f)
        assertEquals(1f, CoverMotion.flash(12.01f, ready), 0f)
        assertEquals(0.35f, CoverMotion.flash(12.1f, ready), 0f)
        assertEquals(1f, CoverMotion.alpha(12.3f, ready), 0f)
        assertEquals(0f, CoverMotion.alpha(12.45f, ready), 1e-4f)
        assertEquals("Ready", CoverMotion.status(ready))
    }

    @Test
    fun statusFollowsTheFirstStepNotDone() {
        assertEquals("Restoring music", CoverMotion.status(start))
        assertEquals("Starting Waze", CoverMotion.status(start.copy(musicDoneAtMs = 1L)))
        assertEquals("Almost there", CoverMotion.status(start.copy(musicDoneAtMs = 1L, navDoneAtMs = 2L)))
    }
}
