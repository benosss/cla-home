package app.clahome.media.bt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import app.clahome.car.logcat.LogLine
import app.clahome.car.logcat.LogOriginFilter
import app.clahome.core.AppServices
import app.clahome.core.Packages
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bluetooth audio state from the stock BT module's log ([BtAudioTracker]). Runs while the unit is awake.
 *
 * [lines] yields raw log lines; by default a dedicated, tag-filtered `logcat` follower for the BT analyzer only
 * (a few lines per BT event, idle otherwise), seeded with the recent buffer so a restart knows the current track.
 * The car area's log pipeline reads the same tag; if it ever exposes those lines, pass them here instead and the
 * extra process goes away (docs/requests/media.md).
 */
internal class BtAudioSource(
    private val graph: AppServices,
    private val lines: () -> Flow<String> = { logcatLines(graph) },
) {
    private val tracker = BtAudioTracker()
    private val assembler = BtFrameAssembler()
    private val _state = MutableStateFlow(BtAudioState())
    val state: StateFlow<BtAudioState> = _state.asStateFlow()
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        graph.env.scope.launch(graph.env.dispatchers.default) {
            graph.stockEvents.status.map { it.standby }.distinctUntilChanged().collectLatest { standby ->
                if (standby) return@collectLatest
                lines().collect(::onLine)
            }
        }
    }

    /** One raw log line (any format that contains the analyzer's `recv::` marker). Public for tests. */
    fun onLine(line: String) {
        val at = line.indexOf(MARKER)
        if (at < 0) return
        val now = graph.env.clock.nowMs()
        var changed = false
        for (frame in assembler.push(line.substring(at + MARKER.length))) {
            if (tracker.apply(frame, now)) changed = true
        }
        if (changed) _state.value = tracker.state
    }

    companion object {
        const val TAG_BT = "com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2"
        const val MARKER = "tag-bt2 bluetoothprot recv::"
        private const val TAG = "BtAudio"
        private const val SEED_LINES = 1_000

        /**
         * `logcat -T <n>` prints the newest n lines and keeps following, in one process. Restarts with backoff
         * if logcat exits; destroyed when the collector is cancelled (standby).
         */
        fun logcatLines(graph: AppServices): Flow<String> = flow {
            var attempt = 0
            // Any app can log with this tag; only the stock launcher's uid counts (I2, see LogOriginFilter).
            val origin = LogOriginFilter()
            while (currentCoroutineContext().isActive) {
                val cmd = listOf(
                    "/system/bin/logcat", "-b", "main", "-v", "time", "-v", "uid", "-T", SEED_LINES.toString(), "-s", "$TAG_BT:D",
                )
                var emitted = 0
                try {
                    readProcess(cmd) { line ->
                        val parsed = LogLine.parse(line) ?: return@readProcess
                        if (parsed.tag != TAG_BT || !origin.accept(parsed)) return@readProcess
                        emitted++
                        emit(line)
                    }
                } catch (e: IOException) {
                    Log.w(TAG, "BT log reader failed: ${e.javaClass.simpleName}")
                }
                if (emitted > 0) attempt = 0
                attempt++
                delay((1_000L shl (attempt - 1).coerceIn(0, 5)).coerceAtMost(30_000L))
            }
        }.flowOn(graph.env.dispatchers.io)

        /**
         * Runs [cmd] and hands every line to [onLine]. readLine() blocks and ignores cancellation, so a sibling
         * coroutine destroys the process the moment this scope is cancelled, which unblocks the read.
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
                        onLine(line)
                    }
                }
            } finally {
                killer.cancel()
                process.destroy()
            }
        }
    }
}

/**
 * Transport for Bluetooth audio: the stock launcher's exported `MusicControlReceiver` (decompiled) forwards
 * MEDIA_BUTTON key-downs to its BluetoothService while BT music holds the audio focus (`musicType == 2`):
 * 87 next, 88 previous, 126 play, 127 pause (it ignores 85 play/pause). It dereferences the KeyEvent extra, so
 * one is always attached. DEVICE-VERIFY: works while the stock BT music source is active.
 */
internal object StockBtTransport {
    private const val RECEIVER = "com.touchus.benchilauncher.receiver.MusicControlReceiver"

    fun next(context: Context) = send(context, KeyEvent.KEYCODE_MEDIA_NEXT)

    fun previous(context: Context) = send(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    fun playPause(context: Context, playing: Boolean) =
        send(context, if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY)

    private fun send(context: Context, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setComponent(ComponentName(Packages.STOCK_LAUNCHER, RECEIVER))
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        try {
            context.sendBroadcast(intent)
        } catch (e: RuntimeException) {
            Log.w("BtAudio", "BT transport failed: ${e.javaClass.simpleName}")
        }
    }
}
