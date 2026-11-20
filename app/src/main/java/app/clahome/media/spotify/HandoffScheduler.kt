package app.clahome.media.spotify

import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus

/**
 * When a handoff may run, and when to retry one (pure; the caller serialises access).
 *
 * - BOOT runs once per process. MANUAL always runs (unless Spotify asked us to back off).
 * - Automatic triggers (network, USB, Bluetooth, wake, screen on) run at most once per [minAutoIntervalMs]
 *   after a conclusive run, so the burst of triggers at start-up costs one run. A retryable failure (offline,
 *   5xx, 429) doesn't count as conclusive: the next trigger, e.g. the network coming up, runs right away.
 * - Retryable failures are retried a few times on their own ([retryDelaysMs]); a 429 is retried once its
 *   Retry-After has passed, if that is soon enough. Nothing runs while backing off.
 */
class HandoffScheduler(
    private val minAutoIntervalMs: Long = 60_000L,
    private val retryDelaysMs: List<Long> = listOf(15_000L, 45_000L),
    private val maxBackoffRetryMs: Long = 120_000L,
) {
    private var bootDone = false
    private var lastConclusiveAtMs: Long? = null
    private var backoffUntilMs = Long.MIN_VALUE
    private var retries = 0

    /** True if a run for [reason] may start now. [isRetry] = a retry this scheduler asked for. */
    fun admit(reason: HandoffReason, isRetry: Boolean, nowMs: Long): Boolean {
        if (nowMs < backoffUntilMs) return false
        if (isRetry) return true
        if (reason == HandoffReason.BOOT) {
            if (bootDone) return false
            bootDone = true
        }
        if (reason != HandoffReason.MANUAL) {
            val last = lastConclusiveAtMs
            if (last != null && nowMs - last < minAutoIntervalMs) return false
        }
        retries = 0
        return true
    }

    /** Records a finished run. Returns the delay before a retry, or null for none. */
    fun onResult(outcome: HandoffOutcome, nowMs: Long): Long? {
        val status = outcome.status
        if (status is HandoffStatus.BackingOff) backoffUntilMs = status.untilMs
        if (!outcome.retryable) {
            lastConclusiveAtMs = nowMs
            retries = 0
            return null
        }
        if (retries >= retryDelaysMs.size) return null
        val delay = if (status is HandoffStatus.BackingOff) {
            val wait = (status.untilMs - nowMs).coerceAtLeast(0L)
            if (wait > maxBackoffRetryMs) return null
            wait + BACKOFF_MARGIN_MS
        } else {
            retryDelaysMs[retries]
        }
        retries++
        return delay
    }

    private companion object {
        /** A retry scheduled for the end of a back-off must not land a hair before it. */
        const val BACKOFF_MARGIN_MS = 500L
    }
}
