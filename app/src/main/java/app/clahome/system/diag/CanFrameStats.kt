package app.clahome.system.diag

import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.logcat.LogLine
import app.clahome.car.logcat.LogOriginFilter
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Per CAN-frame-type rates for the service dump (docs/CAR-TEST.md): how often the stock launcher logged each frame
 * type (`driverlog_canbox` `canboxParse:[2e <type> ...]`) and how long ago the last one was. Computed on demand from a
 * `logcat -d` of the main buffer, so it costs nothing until someone runs `dumpsys`; the live pipeline only keeps one
 * overall rate. The questions it answers on the car: the 0x36 speed rate while driving, whether 0x37 (ESP/Sport) ever
 * appears, and whether frames flow at all.
 *
 * Pure (no Android): lines in, numbers out. Only lines the stock launcher's uid wrote count (the same
 * [LogOriginFilter] rule as the pipeline, REQUIREMENTS I2). Frame payloads are never kept or printed.
 */
object CanFrameStats {

    const val TAG = "driverlog_canbox"
    const val DEFAULT_WINDOW_MS = 60_000L

    data class TypeStat(val type: Int, val count: Int, val perSecond: Float, val lastAgeMs: Long)

    /**
     * @property windowMs the rates cover min(window, how far back the buffer reaches).
     * @property coveredMs how far back the oldest accepted frame line is (the log buffer may hold less than the window).
     * @property invalid frame lines that failed the stock length/checksum check.
     * @property foreign frame lines with the stock tag written by another uid (dropped).
     */
    data class Result(
        val windowMs: Long,
        val coveredMs: Long,
        val types: List<TypeStat>,
        val invalid: Int,
        val foreign: Long,
    ) {
        val totalPerSecond: Float get() = types.sumOf { it.perSecond.toDouble() }.toFloat()
    }

    /**
     * @param lines `logcat -v time -v uid` lines (any tags; others are skipped).
     * @param nowEpochMs the device's wall clock now; the log times are local times in [zone] without a year.
     */
    fun compute(lines: Sequence<String>, nowEpochMs: Long, zone: ZoneId, windowMs: Long = DEFAULT_WINDOW_MS): Result {
        val origin = LogOriginFilter()
        val counts = HashMap<Int, Int>()
        val last = HashMap<Int, Long>()
        var oldest = Long.MAX_VALUE
        var invalid = 0
        val year = Instant.ofEpochMilli(nowEpochMs).atZone(zone).year
        for (raw in lines) {
            val line = LogLine.parse(raw) ?: continue
            if (line.tag != TAG) continue
            if (!origin.accept(line)) continue
            val type = frameType(line.message)
            if (type == null) {
                if (line.message.contains(MARKER)) invalid++
                continue
            }
            val at = epochMs(line.time, year, nowEpochMs, zone) ?: continue
            if (at < oldest) oldest = at
            if (nowEpochMs - at > windowMs) continue
            counts[type] = (counts[type] ?: 0) + 1
            if (at > (last[type] ?: Long.MIN_VALUE)) last[type] = at
        }
        val covered = if (oldest == Long.MAX_VALUE) 0L else (nowEpochMs - oldest).coerceAtLeast(0L)
        val span = covered.coerceIn(1_000L, windowMs)
        val types = counts.keys.sorted().map { t ->
            val n = counts.getValue(t)
            TypeStat(t, n, n * 1000f / span, (nowEpochMs - last.getValue(t)).coerceAtLeast(0L))
        }
        return Result(windowMs, covered, types, invalid, origin.rejected)
    }

    private const val MARKER = "canboxParse:["

    /** The frame type of a valid stock frame line, or null (no frame, or it fails the stock check). */
    fun frameType(message: String): Int? {
        val start = message.indexOf(MARKER)
        if (start < 0) return null
        val end = message.indexOf(']', start)
        if (end < 0) return null
        val bytes = CanFrameDecoder.hexToBytes(message.substring(start + MARKER.length, end)) ?: return null
        if (!CanFrameDecoder.isValid(bytes)) return null
        return bytes[1].toInt() and 0xFF
    }

    /**
     * `MM-dd HH:mm:ss.SSS` in [zone] to epoch ms, in [year]; a time more than a day in the future belongs to the
     * previous year (a buffer that spans New Year).
     */
    fun epochMs(time: String, year: Int, nowEpochMs: Long, zone: ZoneId): Long? = try {
        val t = LocalDateTime.of(
            year,
            time.substring(0, 2).toInt(),
            time.substring(3, 5).toInt(),
            time.substring(6, 8).toInt(),
            time.substring(9, 11).toInt(),
            time.substring(12, 14).toInt(),
            time.substring(15, 18).toInt() * 1_000_000,
        )
        val ms = t.atZone(zone).toInstant().toEpochMilli()
        if (ms - nowEpochMs > DAY_MS) t.minusYears(1).atZone(zone).toInstant().toEpochMilli() else ms
    } catch (_: RuntimeException) {
        null // NumberFormatException, DateTimeException (e.g. 02-29 in another year), short strings
    }

    private const val DAY_MS = 86_400_000L
}
