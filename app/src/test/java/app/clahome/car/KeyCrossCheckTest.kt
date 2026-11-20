package app.clahome.car

import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CanUpdate
import app.clahome.car.decode.StockLogEvent
import app.clahome.car.decode.StockLogParser
import app.clahome.car.logcat.LogLine
import app.clahome.core.ButtonState
import app.clahome.core.InputKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * raw-can-bt-session.log (raw 0x02 frames) and knob-session.log (the stock launcher's decoded
 * `onHandleIdriver` lines) were captured at the same time. Every logged key must match a raw frame at the
 * same moment, which pins down both decoders and the stock launcher's rule for which keys it logs (and
 * injects): knob turns on BTN_DOWN, every other key once on release, long presses never.
 */
class KeyCrossCheckTest {

    private data class Key(val atMs: Long, val key: InputKey, val state: ButtonState)

    private val raw: List<Key> = Fixtures.lines("raw-can-bt-session.log").mapNotNull { line ->
        val l = LogLine.parse(line) ?: return@mapNotNull null
        if (l.tag != CarLogPipeline.TAG_CANBOX) return@mapNotNull null
        val hex = l.message.substringAfter("canboxParse:[", "").substringBefore(']')
        val k = CanFrameDecoder.decode(hex) as? CanUpdate.Key ?: return@mapNotNull null
        Key(Fixtures.timeMs(line)!!, k.key, k.state)
    }

    private val decoded: List<Key> = Fixtures.lines("knob-session.log").mapNotNull { line ->
        val l = LogLine.parse(line) ?: return@mapNotNull null
        val k = StockLogParser.parse(l.message) as? StockLogEvent.Key ?: return@mapNotNull null
        Key(Fixtures.timeMs(line)!!, k.key, k.state)
    }

    /** The stock MainService.handleKey filter (see docs/car-data.md). */
    private fun stockLogs(k: Key): Boolean = when (k.key) {
        // Exempt from the state filter: every frame is logged.
        InputKey.TURN_LEFT, InputKey.TURN_RIGHT, InputKey.VOL_ADD, InputKey.VOL_DES -> true
        // BTN_LONG_PRESS only arms the long-press flag; BTN_DOWN is dropped; the release is logged.
        else -> k.state == ButtonState.UP
    }

    @Test
    fun everyLoggedKeyMatchesARawFrame() {
        assertEquals(41, raw.size)
        assertEquals(31, decoded.size)
        val expected = raw.filter(::stockLogs)
        assertEquals(expected.map { it.key to it.state }, decoded.map { it.key to it.state })
        expected.zip(decoded).forEach { (r, d) ->
            assertTrue("${d.key} logged ${d.atMs - r.atMs} ms after its frame", abs(d.atMs - r.atMs) <= 5)
        }
    }

    @Test
    fun turnAndSlideAreDistinctInTheLogThoughBothBecomeDpadLeftRight() {
        val keys = decoded.map { it.key }.toSet()
        assertTrue(keys.containsAll(listOf(InputKey.TURN_LEFT, InputKey.TURN_RIGHT, InputKey.LEFT, InputKey.RIGHT)))
        // The slides have a press and a long-press frame before the logged release.
        val slideFrames = raw.filter { it.key == InputKey.LEFT }.map { it.state }
        assertEquals(listOf(ButtonState.DOWN, ButtonState.LONG_PRESS, ButtonState.UP), slideFrames)
    }
}
