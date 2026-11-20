package app.clahome.car.decode

import kotlin.math.roundToInt

/**
 * Trip time and average speed. This CAN box reports neither (the stock `averSpeed` field is filled only
 * by the Smartpie protocol and reads 0 on this car), so they are computed from the CAN speed:
 * distance is the trapezoidal integral of speed over time, average = distance / trip time.
 *
 * A trip starts with the first frame after boot (every ignition-on is a cold boot on this unit) and
 * survives short ACC dips (engine cranking, a quick stop): only a standby longer than
 * [resetAfterStandbyMs], or one we didn't see begin, starts a new trip. Not thread-safe.
 */
class TripComputer(
    private val maxGapMs: Long = MAX_GAP_MS,
    private val resetAfterStandbyMs: Long = RESET_AFTER_STANDBY_MS,
) {
    private var startAtMs: Long? = null
    private var lastSpeedAtMs: Long? = null
    private var lastSpeedKmh = 0
    private var standbySinceMs: Long? = null

    /** Distance driven this trip, in km. */
    var distanceKm: Double = 0.0
        private set

    /** Any car frame: starts the trip clock if it isn't running. */
    fun onFrame(nowMs: Long) {
        if (startAtMs == null) startAtMs = nowMs
    }

    /** A speed sample. Gaps longer than [maxGapMs] (log reader restart, standby) are not integrated. */
    fun onSpeed(kmh: Int, nowMs: Long) {
        onFrame(nowMs)
        val lastAt = lastSpeedAtMs
        if (lastAt != null) {
            val dt = nowMs - lastAt
            if (dt in 1..maxGapMs) distanceKm += (lastSpeedKmh + kmh) / 2.0 * dt / MS_PER_HOUR
        }
        lastSpeedAtMs = nowMs
        lastSpeedKmh = kmh
    }

    fun onStandby(nowMs: Long) {
        standbySinceMs = nowMs
        lastSpeedAtMs = null
    }

    fun onWake(nowMs: Long) {
        val since = standbySinceMs
        standbySinceMs = null
        lastSpeedAtMs = null
        if (since == null || nowMs - since >= resetAfterStandbyMs) {
            startAtMs = nowMs
            distanceKm = 0.0
        }
    }

    /** Whole minutes since the trip started; null before the first frame. */
    fun tripMinutes(nowMs: Long): Int? = startAtMs?.let { ((nowMs - it).coerceAtLeast(0) / 60_000L).toInt() }

    /** Average speed over the trip; null until there is a minute of trip and 100 m of distance. */
    fun averageKmh(nowMs: Long): Int? {
        val start = startAtMs ?: return null
        val elapsed = nowMs - start
        if (elapsed < 60_000L || distanceKm < 0.1) return null
        return (distanceKm / (elapsed / MS_PER_HOUR)).roundToInt()
    }

    companion object {
        const val MAX_GAP_MS = 10_000L
        const val RESET_AFTER_STANDBY_MS = 15 * 60_000L
        private const val MS_PER_HOUR = 3_600_000.0
    }
}
