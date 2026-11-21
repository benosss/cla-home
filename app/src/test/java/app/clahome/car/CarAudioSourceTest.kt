package app.clahome.car

import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CanUpdate
import app.clahome.car.decode.CarStateReducer
import app.clahome.car.decode.StockLogEvent
import app.clahome.car.decode.StockLogParser
import app.clahome.core.CarAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The car's own audio source (Audio 20): CAN 0x12 byte 4 (stock `analyzeOriginalCarPro`, `EControlSource` codes) or
 * the stock `onOriginalCarView: source--NAME` line, folded into `CarState.audioSource`.
 */
class CarAudioSourceTest {

    private val r = CarStateReducer()

    /** A valid 0x12 frame: b3 = 1 Android / 2 original screen, b4 = source code. */
    private fun frame0x12(view: Int, source: Int): String {
        val body = byteArrayOf(0x2E, 0x12, 0x03, view.toByte(), source.toByte(), 0x00)
        var sum = body[1].toInt()
        for (i in 2 until body.size) sum += body[i]
        val check = ((sum and 0xFF) xor 0xFF).toByte()
        return (body + check).joinToString("") { "%02x".format(it) }
    }

    private fun raw(hex: String, at: Long) = r.applyRaw(CanFrameDecoder.decode(hex)!!, at)

    /** The line the owner's unit logged while the car played the radio (device evidence, 2026-11-21). */
    private val radioLine = "listenlogread: <<<onOriginalCarView: source--RADIO; iOriginal--false, source == EControlSource.AUX = false"
    private val auxLine = "listenlogread<<<onOriginalCarView:\tsource--AUX;\tiOriginal--false,source == EControlSource.AUX = true"

    @Test
    fun theFrameHelperMatchesTheCapturedFrame() {
        // raw-can-bt-session.log: every 0x12 on this car reads Android + RADIO.
        assertEquals("2e1203010100e8", frame0x12(1, 1))
        val view = CanFrameDecoder.decode("2e1203010100e8") as CanUpdate.OriginalView
        assertEquals(1, view.sourceCode)
    }

    @Test
    fun codesAndLogNamesFollowTheStockEnum() {
        assertEquals(CarAudioSource.RADIO, CarAudioSource.fromCode(1))
        assertEquals(CarAudioSource.AUX, CarAudioSource.fromCode(7))
        assertEquals(CarAudioSource.FM, CarAudioSource.fromCode(15))
        assertEquals(CarAudioSource.AM, CarAudioSource.fromCode(16))
        assertNull(CarAudioSource.fromCode(17))
        assertNull(CarAudioSource.fromCode(-1))
        assertEquals(CarAudioSource.entries.size, CarAudioSource.entries.map { it.code }.toSet().size)

        assertEquals(CarAudioSource.RADIO, CarAudioSource.fromLogName("RADIO"))
        assertEquals(CarAudioSource.IPOD, CarAudioSource.fromLogName("iPod"))
        assertEquals(CarAudioSource.MOBILE_WEB, CarAudioSource.fromLogName("MOBLIE_WEB"))
        assertNull(CarAudioSource.fromLogName("radio"))
        assertNull(CarAudioSource.fromLogName(null))
    }

    @Test
    fun theStockLineNamesTheSource() {
        val radio = StockLogParser.parse(radioLine) as StockLogEvent.OriginalView
        assertEquals("RADIO", radio.source)
        assertFalse(radio.original)
        assertEquals("AUX", (StockLogParser.parse(auxLine) as StockLogEvent.OriginalView).source)
    }

    @Test
    fun rawFramesSetTheSourceOnEveryReport() {
        assertNull(r.current.audioSource)
        assertTrue(raw(frame0x12(1, 1), 0))
        assertEquals(CarAudioSource.RADIO, r.current.audioSource)
        raw(frame0x12(1, 1), 5_000) // repeated every ~5 s: stays
        assertEquals(CarAudioSource.RADIO, r.current.audioSource)
        raw(frame0x12(1, 7), 10_000)
        assertEquals(CarAudioSource.AUX, r.current.audioSource)
        raw(frame0x12(2, 1), 15_000)
        assertEquals(CarAudioSource.RADIO, r.current.audioSource)
        assertTrue("the original-screen flag still works", r.current.originalScreenActive)
    }

    @Test
    fun anUnknownCodeClearsTheSourceInsteadOfGuessingRadio() {
        raw(frame0x12(1, 7), 0)
        raw(frame0x12(1, 0x40), 1_000)
        assertNull(r.current.audioSource)
    }

    @Test
    fun theStockLineCountsOnlyWithoutFreshRawFrames() {
        // No raw frames (only the decoded lines are logged): the line sets the source.
        assertTrue(r.applyLog(StockLogParser.parse(radioLine)!!, 0))
        assertEquals(CarAudioSource.RADIO, r.current.audioSource)
        r.applyLog(StockLogParser.parse(auxLine)!!, 1_000)
        assertEquals(CarAudioSource.AUX, r.current.audioSource)

        // A raw frame arrives: it wins over the line for a while.
        raw(frame0x12(1, 1), 2_000)
        r.applyLog(StockLogParser.parse(auxLine)!!, 3_000)
        assertEquals(CarAudioSource.RADIO, r.current.audioSource)

        // The raw frames stopped: the line counts again.
        r.applyLog(StockLogParser.parse(auxLine)!!, 20_000)
        assertEquals(CarAudioSource.AUX, r.current.audioSource)
    }

    @Test
    fun aLineWithoutASourceKeepsTheLastOne() {
        r.applyLog(StockLogParser.parse(radioLine)!!, 0)
        r.applyLog(StockLogEvent.OriginalView(source = null, original = false), 1_000)
        assertEquals(CarAudioSource.RADIO, r.current.audioSource)
    }

    @Test
    fun theCapturedSessionsReportRadio() {
        // Both fixtures were recorded with the car on the radio (the owner heard the radio, not the unit).
        val reducer = CarStateReducer()
        Fixtures.lines("raw-can-bt-session.log").forEachIndexed { i, line ->
            val hex = line.substringAfter("canboxParse:[", "").substringBefore("]", "")
            if (hex.isNotEmpty()) CanFrameDecoder.decode(hex)?.let { reducer.applyRaw(it, i * 10L) }
        }
        assertEquals(CarAudioSource.RADIO, reducer.current.audioSource)

        val fromLines = CarStateReducer()
        Fixtures.lines("wheel-doors-session.log").forEachIndexed { i, line ->
            StockLogParser.parse(line)?.let { fromLines.applyLog(it, i * 10L) }
        }
        assertEquals(CarAudioSource.RADIO, fromLines.current.audioSource)
    }
}
