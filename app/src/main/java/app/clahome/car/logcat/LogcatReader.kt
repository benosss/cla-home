package app.clahome.car.logcat

import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone

/** What the reader produces: log lines (seeded from the buffer or live) and process restarts. */
sealed interface ReaderItem {
    /**
     * [live] = false for lines replayed from the log buffer (the start-up seed, or the gap a logcat restart
     * replays): they update state only and never act (no keys, no new calls, no ACC events).
     */
    data class Line(val text: String, val live: Boolean) : ReaderItem

    /** The start-up seed is complete: every line after this one was read while following. */
    data object SeedDone : ReaderItem

    data class Restarting(val attempt: Int, val reason: String) : ReaderItem
}

/** Something that produces log lines; the logcat process on the device, fixtures in tests. */
fun interface LineSource {
    fun items(): Flow<ReaderItem>
}

/**
 * Reads the stock launcher's log with a tag-filtered `logcat` child process on [io]. It first dumps the recent
 * buffer (`-t`) to seed state, then follows from the last seeded line's timestamp, and after a restart resumes
 * from the last line it delivered, so a logcat death loses nothing (the gap is replayed as state-only lines).
 * Needs READ_LOGS (privileged). One blocking reader thread, no polling.
 *
 * `-v uid` makes logcat print the writer's uid, which the pipeline checks ([LogOriginFilter]). On Android 9 the
 * `-s` tag filter runs inside the logcat process (logd filters only by buffer), so logcat still reads the whole
 * main buffer; see docs/PERFORMANCE.md.
 */
class LogcatReader(
    private val io: CoroutineDispatcher,
    private val logcatPath: String = "/system/bin/logcat",
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) : LineSource {

    override fun items(): Flow<ReaderItem> = flow {
        var lastLine: String? = null
        try {
            readProcess(command("-t", SEED_LINES.toString())) { line ->
                lastLine = line
                emit(ReaderItem.Line(line, live = false))
            }
        } catch (e: IOException) {
            emit(ReaderItem.Restarting(0, "seed failed: ${e.javaClass.simpleName}"))
        }
        emit(ReaderItem.SeedDone)

        val ages = LineAgeClassifier(wallClock, elapsed)
        var attempt = 0
        while (true) {
            val resume = ResumeFilter(lastLine)
            var emitted = 0
            val reason = try {
                readProcess(command(*resume.followArgs())) { line ->
                    if (!resume.isNew(line)) return@readProcess
                    lastLine = line
                    emitted++
                    emit(ReaderItem.Line(line, live = ages.isLive(line)))
                }
                "logcat exited"
            } catch (e: IOException) {
                "logcat failed: ${e.javaClass.simpleName}"
            }
            if (emitted > 0) attempt = 0
            attempt++
            emit(ReaderItem.Restarting(attempt, reason))
            delay(backoffMs(attempt))
        }
    }.flowOn(io)

    private fun command(vararg extra: String): List<String> =
        // The stock launcher logs to the main buffer only; skipping system/crash saves logcat work.
        listOf(logcatPath, "-b", "main", "-v", "time", "-v", "uid", *extra, "-s", *FILTERS)

    /**
     * Runs [cmd] and hands every line to [onLine]; the process is destroyed as soon as the collector is cancelled.
     * readLine() blocks and ignores cancellation, and a Job completion handler would only run after it returned
     * (the next log line), so a sibling coroutine destroys the process the moment this scope is cancelled, which
     * unblocks the read.
     */
    private suspend fun readProcess(cmd: List<String>, onLine: suspend (String) -> Unit) = coroutineScope {
        val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val killer = launch {
            try {
                awaitCancellation()
            } finally {
                process.destroy()
            }
        }
        try {
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    // logcat prints "--------- beginning of main" separators; they carry nothing.
                    if (line.startsWith("---------")) continue
                    onLine(line)
                }
            }
        } finally {
            killer.cancel()
            process.destroy()
        }
    }

    companion object {
        /**
         * Lines dumped at start-up to seed doors, lights, climate, ACC and the phone connection. `-t` counts lines
         * of the whole main buffer before the tag filter: on this car only ~20 % are ours (docs/PERFORMANCE.md), so
         * 5000 buffer lines give roughly the last few minutes of stock lines.
         */
        const val SEED_LINES = 5_000

        /**
         * Decoded callbacks (`listenlogread`, and `MainService` which logs most callbacks with that prefix),
         * raw CAN frames (`driverlog_canbox`) and the BT module analyzer.
         */
        val FILTERS = arrayOf(
            "listenlogread:D",
            "com.touchus.benchilauncher.MainService:D",
            "driverlog_canbox:D",
            "com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:D",
            // The stock ACC lines: recoverMedia's `musicType` says it is reopening its last media app.
            "ENTERACC:D",
        )

        internal fun backoffMs(attempt: Int): Long = (1_000L shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(30_000L)
    }
}

/**
 * Where a follower starts and which of its lines are new. With a previous line, logcat is asked for everything
 * since that line's timestamp (`-T '<MM-dd HH:mm:ss.mmm>'`, which includes the line itself and its same-millisecond
 * neighbours), so a restart replays the gap; the lines up to and including the previous one are skipped. Without
 * one, `-T 1` (the newest buffered line, then follow). Pure; one per follower process.
 */
class ResumeFilter(private val previous: String?) {
    private val previousTime: String? = previous?.let(LogLine::parse)?.time
    private var skipping = previousTime != null

    fun followArgs(): Array<String> = if (previousTime != null) arrayOf("-T", previousTime) else arrayOf("-T", "1")

    /** False for lines the previous process already delivered. */
    fun isNew(line: String): Boolean {
        val prevTime = previousTime
        if (!skipping || prevTime == null) {
            // `-T 1` replays the newest buffered line first: skip it if that's the one we already have.
            if (previous != null && prevTime == null && line == previous) return false
            return true
        }
        val time = LogLine.parse(line)?.time ?: return false
        return when {
            time < prevTime -> false
            time > prevTime -> { skipping = false; true }
            line == previous -> { skipping = false; false }
            else -> false // Same millisecond, logged before the previous line.
        }
    }
}

/**
 * Tells live lines from lines a follower replays from the buffer (`-T`): a line whose timestamp is more than
 * [maxAgeMs] behind the wall clock is state-only, so a key pressed while logcat was down never acts seconds later.
 * Log timestamps use the same wall clock and time zone as this process (Android propagates time-zone changes).
 *
 * Safety valve: if the clocks ever disagree (lines arrive steadily over [valveSpanMs] of real time but all look
 * old), the check switches itself off for this reader rather than drop every key. Not thread-safe.
 */
class LineAgeClassifier(
    private val wallClock: () -> Long,
    private val elapsed: () -> Long,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val valveLines: Int = 50,
    private val valveSpanMs: Long = 10_000L,
) {
    private val calendar = Calendar.getInstance()
    private var disabled = false
    private var oldRun = 0
    private var oldRunStartedAt = 0L

    fun isLive(raw: String): Boolean {
        if (disabled) return true
        val time = LogLine.parse(raw)?.time ?: return true
        val at = epochMs(time, wallClock()) ?: return true
        val age = wallClock() - at
        val live = age in -FUTURE_TOLERANCE_MS..maxAgeMs
        if (live) {
            oldRun = 0
            return true
        }
        if (oldRun == 0) oldRunStartedAt = elapsed()
        oldRun++
        if (oldRun >= valveLines && elapsed() - oldRunStartedAt >= valveSpanMs) disabled = true
        return disabled
    }

    /** `MM-dd HH:mm:ss.SSS` in the default time zone, in the year that puts it nearest to [nowMs]. */
    internal fun epochMs(time: String, nowMs: Long): Long? {
        if (time.length < 18) return null
        fun num(from: Int, to: Int) = time.substring(from, to).toIntOrNull()
        val month = num(0, 2) ?: return null
        val day = num(3, 5) ?: return null
        val hour = num(6, 8) ?: return null
        val minute = num(9, 11) ?: return null
        val second = num(12, 14) ?: return null
        val ms = num(15, 18) ?: return null
        calendar.timeZone = TimeZone.getDefault()
        calendar.timeInMillis = nowMs
        val year = calendar.get(Calendar.YEAR)
        calendar.clear()
        calendar.set(year, month - 1, day, hour, minute, second)
        calendar.set(Calendar.MILLISECOND, ms)
        var t = calendar.timeInMillis
        // Around New Year a December line read in January belongs to last year.
        if (t - nowMs > HALF_YEAR_MS) {
            calendar.set(Calendar.YEAR, year - 1)
            t = calendar.timeInMillis
        }
        return t
    }

    companion object {
        const val MAX_AGE_MS = 2_000L
        private const val FUTURE_TOLERANCE_MS = 1_000L
        private const val HALF_YEAR_MS = 183L * 24 * 3_600_000L
    }
}
