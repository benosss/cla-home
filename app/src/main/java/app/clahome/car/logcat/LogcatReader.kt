package app.clahome.car.logcat

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.IOException

/** What the reader produces: log lines (seeded from the buffer or live) and process restarts. */
sealed interface ReaderItem {
    /** [live] = false for lines replayed from the log buffer at start-up (state only, never actions). */
    data class Line(val text: String, val live: Boolean) : ReaderItem

    data class Restarting(val attempt: Int, val reason: String) : ReaderItem
}

/** Something that produces log lines; the logcat process on the device, fixtures in tests. */
fun interface LineSource {
    fun items(): Flow<ReaderItem>
}

/**
 * Reads the stock launcher's log with a tag-filtered `logcat` child process on [io]. It first dumps the
 * recent buffer (`-t`) to seed state, then follows (`-T 1`) and restarts with backoff if logcat dies.
 * Needs READ_LOGS (privileged). One blocking reader thread, no polling; a few lines per second at most.
 */
class LogcatReader(
    private val io: CoroutineDispatcher,
    private val logcatPath: String = "/system/bin/logcat",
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

        var attempt = 0
        while (true) {
            var first = true
            var emitted = 0
            val reason = try {
                readProcess(command("-T", "1")) { line ->
                    // -T 1 replays the newest buffered line first; skip it if the seed already had it.
                    if (first) {
                        first = false
                        if (line == lastLine) return@readProcess
                    }
                    lastLine = line
                    emitted++
                    emit(ReaderItem.Line(line, live = true))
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
        listOf(logcatPath, "-b", "main", "-v", "time", *extra, "-s", *FILTERS)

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
        /** Lines replayed at start-up to seed doors, lights, climate and the phone connection. */
        const val SEED_LINES = 600

        /**
         * Decoded callbacks (`listenlogread`, and `MainService` which logs most callbacks with that prefix),
         * raw CAN frames (`driverlog_canbox`) and the BT module analyzer.
         */
        val FILTERS = arrayOf(
            "listenlogread:D",
            "com.touchus.benchilauncher.MainService:D",
            "driverlog_canbox:D",
            "com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2:D",
        )

        internal fun backoffMs(attempt: Int): Long = (1_000L shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(30_000L)
    }
}
