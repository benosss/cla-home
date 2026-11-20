package app.clahome.media.bt

/**
 * Bluetooth audio from the phone as the stock BT module reports it (REQUIREMENTS B10/D5). The phone's audio
 * plays through the module and the stock launcher, not through an Android media session, so its track and
 * play state come from the module's serial traffic, which the stock launcher logs in hex:
 *
 * `D/com.backaudio.android.driver.bluetooth.BluetoothProtocolAnalyzer2( 2099): tag-bt2 bluetoothprot recv::0d0a4d420d0a`
 *
 * [BtFrameAssembler] turns those chunks back into module frames (`\r\n`-terminated), exactly as the stock
 * `BluetoothProtocolAnalyzer2` does; [BtAudioTracker] follows the media frames (decompiled `handleStartM`):
 *
 * | Frame | Meaning |
 * | --- | --- |
 * | `MB` | A2DP playing |
 * | `MA` | A2DP paused (or just connected) |
 * | `MU<n>` | A2DP status: 3 playing, 2 paused, anything else stopped |
 * | `MY` | A2DP disconnected |
 * | `MI<title>␊<artist>␊<time>␊<n>␊<total>` | track info (fields separated by `\n`, or 0xFF on the wire) |
 * | `MG<n>` | module status: 0 initialising or 1 unconnected means the phone is gone |
 * | `IS` | module initialised (it restarted) |
 *
 * Everything else (calls, phonebook) is ignored and never stored: names and numbers stay out of this class.
 */
data class BtAudioState(
    val connected: Boolean = false,
    val playing: Boolean = false,
    val title: String? = null,
    val artist: String? = null,
    /** When this source was last seen playing (clock ms), for choosing between sources. */
    val lastPlayingAtMs: Long? = null,
) {
    val hasTrack: Boolean get() = !title.isNullOrBlank()
}

/** Reassembles the module's `\r\n`-terminated frames from the logged hex chunks. Bounded; not thread-safe. */
class BtFrameAssembler(private val maxFrameBytes: Int = 2_048) {
    private val buffer = java.io.ByteArrayOutputStream()
    private var lastWasCr = false

    /** An oversized frame is dropped up to its CRLF, so its tail never parses as a frame of its own. */
    private var discarding = false

    /** Feeds one chunk (the hex after `recv::`); returns the frames it completed, without the trailing CRLF. */
    fun push(hex: String): List<ByteArray> {
        val bytes = decodeHex(hex.trim()) ?: run {
            reset() // a garbled or truncated line: don't glue the next frame onto it
            return emptyList()
        }
        val frames = ArrayList<ByteArray>(2)
        for (b in bytes) {
            if (b == CR) {
                lastWasCr = true
                continue
            }
            if (b == LF && lastWasCr) {
                lastWasCr = false
                if (!discarding && buffer.size() > 0) frames += buffer.toByteArray()
                buffer.reset()
                discarding = false
                continue
            }
            if (discarding) {
                lastWasCr = false
                continue
            }
            if (lastWasCr) buffer.write(CR.toInt()) // a lone CR is data
            lastWasCr = false
            buffer.write(b.toInt())
            if (buffer.size() > maxFrameBytes) {
                buffer.reset()
                discarding = true
            }
        }
        return frames
    }

    fun reset() {
        buffer.reset()
        lastWasCr = false
        discarding = false
    }

    private fun decodeHex(s: String): ByteArray? {
        if (s.isEmpty() || s.length % 2 != 0) return null
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(s[2 * i], 16)
            val lo = Character.digit(s[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private companion object {
        const val CR: Byte = 13
        const val LF: Byte = 10
    }
}

/** Folds module frames into [BtAudioState]. Pure apart from its own state; not thread-safe (one caller). */
class BtAudioTracker {
    var state = BtAudioState()
        private set

    /** Applies one frame at [nowMs]; returns true if [state] changed. */
    fun apply(frame: ByteArray, nowMs: Long): Boolean {
        if (frame.size < 2) return false
        val before = state
        val c1 = frame[0].toInt().toChar()
        val c2 = frame[1].toInt().toChar()
        when {
            c1 == 'M' && c2 == 'B' -> play(nowMs)
            c1 == 'M' && c2 == 'A' -> pause(nowMs)
            c1 == 'M' && c2 == 'U' -> when (frame.getOrNull(2)?.toInt()?.toChar()) {
                '3' -> play(nowMs)
                '2' -> pause(nowMs)
                else -> stop(nowMs)
            }
            c1 == 'M' && c2 == 'Y' -> disconnect(nowMs)
            c1 == 'M' && c2 == 'I' -> info(frame)
            c1 == 'M' && c2 == 'G' -> if (frame.getOrNull(2)?.toInt()?.toChar() in GONE_STATUSES) disconnect(nowMs)
            c1 == 'I' && c2 == 'S' -> disconnect(nowMs)
        }
        return state != before
    }

    private fun play(nowMs: Long) {
        state = state.copy(connected = true, playing = true, lastPlayingAtMs = nowMs)
    }

    /** "Played most recently" compares end times: stopping stamps the time once more. */
    private fun endedAt(nowMs: Long) = if (state.playing) nowMs else state.lastPlayingAtMs

    private fun pause(nowMs: Long) {
        state = state.copy(connected = true, playing = false, lastPlayingAtMs = endedAt(nowMs))
    }

    /** Stopped: the stock launcher clears the track then too. */
    private fun stop(nowMs: Long) {
        state = state.copy(playing = false, title = null, artist = null, lastPlayingAtMs = endedAt(nowMs))
    }

    private fun disconnect(nowMs: Long) {
        state = state.copy(connected = false, playing = false, title = null, artist = null, lastPlayingAtMs = endedAt(nowMs))
    }

    private fun info(frame: ByteArray) {
        val fields = split(frame, from = 2)
        val title = fields.getOrNull(0)?.clean()
        val artist = fields.getOrNull(1)?.clean()
        state = state.copy(connected = true, title = title, artist = artist)
    }

    /** Splits on `\n` or 0xFF (the stock analyzer maps 0xFF to `\n` before splitting); decodes UTF-8. */
    private fun split(frame: ByteArray, from: Int): List<String> {
        val out = ArrayList<String>(5)
        var start = from
        for (i in from..frame.size) {
            if (i == frame.size || frame[i] == LF || frame[i] == FF) {
                out += String(frame, start, i - start, Charsets.UTF_8)
                start = i + 1
            }
        }
        return out
    }

    private fun String.clean(): String? {
        val s = filter { it >= ' ' }.trim().take(MAX_TEXT)
        return s.takeIf { it.isNotEmpty() && !it.equals("UNKNOWN", ignoreCase = true) }
    }

    private companion object {
        const val LF: Byte = 10
        const val FF: Byte = -1
        const val MAX_TEXT = 200
        val GONE_STATUSES = setOf('0', '1')
    }
}
