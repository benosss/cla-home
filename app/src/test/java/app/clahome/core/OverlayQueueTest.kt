package app.clahome.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OverlayQueueTest {

    private val safety = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT), speedKmh = 32)
    private val call = OverlayEvent.Call(CallState.Ringing("Alex", null))
    private val tyre = OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure")
    private val lights = OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on")
    private val climate = OverlayEvent.ClimateFeedback(Climate(21.5f, 22f, 3, auto = true, ac = true, recirc = false, defrost = false))
    private val volume = OverlayEvent.VolumeFeedback(level = 12, max = 30, muted = false)

    private fun TestScope.queue(): OverlayQueue =
        OverlayQueue(backgroundScope, Clock { testScheduler.currentTime }).also { runCurrent() }

    @Test
    fun emptyQueueShowsNothing() = runTest {
        val q = queue()
        assertNull(q.visible.value)
        assertEquals(OverlayQueueState(), q.state.value)
    }

    @Test
    fun higherPriorityPreemptsAndLowerComesBack() = runTest {
        val q = queue()
        q.post(tyre)
        assertEquals(tyre, q.visible.value)

        q.post(call)
        assertEquals(call, q.visible.value)

        q.post(safety)
        assertEquals(safety, q.visible.value)
        assertEquals(listOf(call, tyre), q.state.value.waiting)

        q.resolve(OverlayEvent.SafetyAlert.KEY)
        assertEquals(call, q.visible.value)
        q.resolve(OverlayEvent.Call.KEY)
        assertEquals(tyre, q.visible.value)
    }

    @Test
    fun samePriorityIsFirstComeFirstShown() = runTest {
        val q = queue()
        q.post(tyre)
        q.post(lights)
        assertEquals(tyre, q.visible.value)

        // Updating the first one keeps its place in line.
        val updated = tyre.copy(detail = "Front left 1.9 bar")
        q.post(updated)
        assertEquals(updated, q.visible.value)
        assertEquals(listOf(lights), q.state.value.waiting)
    }

    @Test
    fun feedbackHidesAfterItsTimeout() = runTest {
        val q = queue()
        q.post(volume)
        assertEquals(volume, q.visible.value)

        advanceTimeBy(OverlayEvent.VolumeFeedback.TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(volume, q.visible.value)

        advanceTimeBy(1)
        runCurrent()
        assertNull(q.visible.value)
    }

    @Test
    fun repostingFeedbackRestartsItsTimeout() = runTest {
        val q = queue()
        q.post(climate)
        advanceTimeBy(3_000)
        q.post(climate.copy(climate = climate.climate.copy(leftC = 22f)))
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(q.visible.value is OverlayEvent.ClimateFeedback)

        advanceTimeBy(1_000)
        runCurrent()
        assertNull(q.visible.value)
    }

    @Test
    fun latestFeedbackWinsThenOlderReturnsIfStillLive() = runTest {
        val q = queue()
        q.post(climate)
        advanceTimeBy(500)
        q.post(volume)
        assertEquals(volume, q.visible.value)

        advanceTimeBy(OverlayEvent.VolumeFeedback.TIMEOUT_MS)
        runCurrent()
        assertEquals(climate, q.visible.value)

        advanceTimeBy(OverlayEvent.ClimateFeedback.TIMEOUT_MS)
        runCurrent()
        assertNull(q.visible.value)
    }

    @Test
    fun feedbackExpiresWhileWaitingBehindHigherPriority() = runTest {
        val q = queue()
        q.post(call)
        q.post(volume)
        assertEquals(call, q.visible.value)
        assertEquals(listOf<OverlayEvent>(volume), q.state.value.waiting)

        advanceTimeBy(OverlayEvent.VolumeFeedback.TIMEOUT_MS)
        runCurrent()
        assertEquals(emptyList<OverlayEvent>(), q.state.value.waiting)

        q.resolve(OverlayEvent.Call.KEY)
        assertNull(q.visible.value)
    }

    @Test
    fun dismissedWarningStaysHiddenUntilResolved() = runTest {
        val q = queue()
        q.post(tyre)
        assertTrue(q.dismiss(tyre.key))
        assertNull(q.visible.value)
        assertEquals(setOf(tyre.key), q.state.value.dismissed)

        // The producer keeps re-posting while the condition holds: ignored.
        assertFalse(q.post(tyre))
        assertNull(q.visible.value)

        // Condition cleared, then it comes back: shown again.
        q.resolve(tyre.key)
        assertEquals(emptySet<String>(), q.state.value.dismissed)
        assertTrue(q.post(tyre))
        assertEquals(tyre, q.visible.value)
    }

    @Test
    fun onlyDismissibleEventsCanBeDismissed() = runTest {
        val q = queue()
        q.post(safety)
        q.post(call)
        assertFalse(q.dismiss(OverlayEvent.SafetyAlert.KEY))
        assertFalse(q.dismiss(OverlayEvent.Call.KEY))
        assertFalse(q.dismiss("warning:unknown"))
        assertEquals(safety, q.visible.value)
    }

    @Test
    fun dismissingTheVisibleWarningShowsTheNextOne() = runTest {
        val q = queue()
        q.post(tyre)
        q.post(lights)
        q.dismiss(tyre.key)
        assertEquals(lights, q.visible.value)
    }

    @Test
    fun suppressionHidesEverythingButKeepsTheQueue() = runTest {
        val q = queue()
        q.post(safety)
        q.post(volume)
        q.setSuppressed(true)
        assertNull(q.visible.value)
        assertTrue(q.state.value.suppressed)
        assertEquals(listOf(safety, volume), q.state.value.waiting)

        // Timeouts keep running while suppressed.
        advanceTimeBy(OverlayEvent.VolumeFeedback.TIMEOUT_MS)
        runCurrent()
        assertEquals(listOf<OverlayEvent>(safety), q.state.value.waiting)

        q.setSuppressed(false)
        assertEquals(safety, q.visible.value)
        assertFalse(q.state.value.suppressed)
    }

    @Test
    fun postsWhileSuppressedAppearAfterwards() = runTest {
        val q = queue()
        q.setSuppressed(true)
        q.post(call)
        assertNull(q.visible.value)
        q.setSuppressed(false)
        assertEquals(call, q.visible.value)
    }

    @Test
    fun safetyAlertUpdatesInPlace() = runTest {
        val q = queue()
        q.post(safety)
        val more = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT, SafetyIssue.SEATBELT), speedKmh = 40)
        q.post(more)
        assertEquals(more, q.visible.value)
        assertEquals(emptyList<OverlayEvent>(), q.state.value.waiting)
    }

    @Test
    fun resolvingUnknownKeyIsHarmless() = runTest {
        val q = queue()
        q.post(tyre)
        q.resolve("nope")
        assertEquals(tyre, q.visible.value)
    }
}
