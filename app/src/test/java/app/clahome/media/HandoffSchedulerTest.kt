package app.clahome.media

import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.media.spotify.HandoffOutcome
import app.clahome.media.spotify.HandoffScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When handoffs run and retry: one run per burst of triggers, offline-safe retries, 429 back-off. */
class HandoffSchedulerTest {

    private val skipped = HandoffOutcome(HandoffStatus.Skipped("Nothing playing on the phone", 0))
    private val offline = HandoffOutcome(HandoffStatus.Failed("Offline", 0), retryable = true)

    @Test
    fun bootRunsOncePerProcess() {
        val s = HandoffScheduler()
        assertTrue(s.admit(HandoffReason.BOOT, isRetry = false, nowMs = 0))
        s.onResult(skipped, 0)
        assertFalse(s.admit(HandoffReason.BOOT, isRetry = false, nowMs = 10 * 60_000L))
    }

    @Test
    fun aBurstOfAutomaticTriggersCostsOneRun() {
        val s = HandoffScheduler(minAutoIntervalMs = 60_000)
        assertTrue(s.admit(HandoffReason.BOOT, false, 0))
        s.onResult(skipped, 2_000)
        assertFalse(s.admit(HandoffReason.IPHONE_BLUETOOTH, false, 10_000))
        assertFalse(s.admit(HandoffReason.SCREEN_ON, false, 61_000))
        assertTrue(s.admit(HandoffReason.CAR_WAKE, false, 62_001))
    }

    @Test
    fun manualAlwaysRunsUnlessBackingOff() {
        val s = HandoffScheduler()
        assertTrue(s.admit(HandoffReason.NETWORK_UP, false, 0))
        s.onResult(skipped, 0)
        assertTrue(s.admit(HandoffReason.MANUAL, false, 1_000))
        s.onResult(HandoffOutcome(HandoffStatus.BackingOff(untilMs = 600_000), retryable = true), 1_000)
        assertFalse(s.admit(HandoffReason.MANUAL, false, 2_000))
        assertTrue(s.admit(HandoffReason.MANUAL, false, 600_000))
    }

    @Test
    fun offlineAtBootDoesNotBlockTheNetworkComingUp() {
        val s = HandoffScheduler(minAutoIntervalMs = 60_000)
        assertTrue(s.admit(HandoffReason.BOOT, false, 0))
        assertEquals(15_000L, s.onResult(offline, 100))
        // The network comes up 5 s later: it runs right away, it doesn't wait for the rate limit.
        assertTrue(s.admit(HandoffReason.NETWORK_UP, false, 5_000))
    }

    @Test
    fun retryableFailuresRetryTwiceThenStop() {
        val s = HandoffScheduler(retryDelaysMs = listOf(15_000, 45_000))
        assertTrue(s.admit(HandoffReason.IPHONE_USB, false, 0))
        assertEquals(15_000L, s.onResult(offline, 0))
        assertTrue(s.admit(HandoffReason.IPHONE_USB, isRetry = true, nowMs = 15_000))
        assertEquals(45_000L, s.onResult(offline, 15_000))
        assertTrue(s.admit(HandoffReason.IPHONE_USB, isRetry = true, nowMs = 60_000))
        assertNull(s.onResult(offline, 60_000))
        // A fresh trigger starts a fresh retry budget.
        assertTrue(s.admit(HandoffReason.SCREEN_ON, false, 70_000))
        assertEquals(15_000L, s.onResult(offline, 70_000))
    }

    @Test
    fun aShortRateLimitIsRetriedAfterItEndsALongOneIsNot() {
        val s = HandoffScheduler(maxBackoffRetryMs = 120_000)
        assertTrue(s.admit(HandoffReason.BOOT, false, 0))
        val retry = s.onResult(HandoffOutcome(HandoffStatus.BackingOff(untilMs = 30_000), retryable = true), 0)!!
        assertTrue(retry >= 30_000)
        assertFalse("nothing runs before Retry-After", s.admit(HandoffReason.NETWORK_UP, false, 29_000))
        assertTrue(s.admit(HandoffReason.BOOT, isRetry = true, nowMs = retry))
        assertNull(s.onResult(HandoffOutcome(HandoffStatus.BackingOff(untilMs = retry + 3_600_000), retryable = true), retry))
    }

    @Test
    fun aConclusiveResultResetsRetries() {
        val s = HandoffScheduler(minAutoIntervalMs = 60_000)
        assertTrue(s.admit(HandoffReason.BOOT, false, 0))
        assertEquals(15_000L, s.onResult(offline, 0))
        assertTrue(s.admit(HandoffReason.BOOT, true, 15_000))
        assertNull(s.onResult(HandoffOutcome(HandoffStatus.Transferred("CLA Home", 15_000)), 15_000))
        assertFalse(s.admit(HandoffReason.IPHONE_BLUETOOTH, false, 20_000))
    }
}
