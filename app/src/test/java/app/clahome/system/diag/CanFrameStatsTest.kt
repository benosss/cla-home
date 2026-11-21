package app.clahome.system.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class CanFrameStatsTest {

    private val zone: ZoneId = ZoneOffset.UTC
    private val now = LocalDateTime.of(2026, 11, 21, 17, 10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** A valid stock frame: 2e, type, length, payload, inverted additive checksum. */
    private fun frame(type: Int, vararg payload: Int): String {
        val body = intArrayOf(type, payload.size) + payload
        val checksum = (body.sum() and 0xFF) xor 0xFF
        return (intArrayOf(0x2E) + body + checksum).joinToString("") { "%02x".format(it) }
    }

    private fun line(time: String, hex: String, uid: String = " 1000") =
        "11-21 $time D/driverlog_canbox($uid: 2099): canboxParse:[$hex]"

    @Test
    fun countsEachFrameTypeOverTheWindowWithItsLastAge() {
        val speed = frame(0x36, 0x3f, 0xff, 0x00, 0x00, 0x00)
        val base = frame(0x01, 0x10, 0x00)
        val lines = buildList {
            // 0x36 every 2.5 s for the last 60 s (24 frames), 0x01 twice; plus one older 0x36 outside the window.
            add(line("17:08:30.000", speed))
            for (i in 0 until 24) {
                val ms = 60_000 - i * 2_500 // seconds before now
                val t = LocalDateTime.of(2026, 11, 21, 17, 10, 0).minusNanos(ms * 1_000_000L)
                add(line("%02d:%02d:%02d.%03d".format(t.hour, t.minute, t.second, t.nano / 1_000_000), speed))
            }
            add(line("17:09:10.000", base))
            add(line("17:09:58.500", base))
        }
        val r = CanFrameStats.compute(lines.asSequence(), now, zone)
        assertEquals(listOf(0x01, 0x36), r.types.map { it.type })
        val s36 = r.types.single { it.type == 0x36 }
        assertEquals(24, s36.count)
        assertEquals(0.4f, s36.perSecond, 0.001f)
        assertEquals(2_500L, s36.lastAgeMs)
        val s01 = r.types.single { it.type == 0x01 }
        assertEquals(2, s01.count)
        assertEquals(1_500L, s01.lastAgeMs)
        assertEquals(90_000L, r.coveredMs)
        assertEquals(0, r.invalid)
    }

    @Test
    fun aShortBufferIsRatedOverWhatItCoversNotTheWholeWindow() {
        val f = frame(0x35, 1, 2, 3)
        val r = CanFrameStats.compute(sequenceOf(line("17:09:50.000", f), line("17:09:55.000", f)), now, zone)
        assertEquals(10_000L, r.coveredMs)
        assertEquals(0.2f, r.types.single().perSecond, 0.001f)
    }

    @Test
    fun foreignUidsBadChecksumsAndOtherTagsAreNotCounted() {
        val good = frame(0x36, 0, 0, 0, 0, 0)
        val bad = good.dropLast(2) + "00"
        val lines = sequenceOf(
            line("17:09:59.000", good),
            line("17:09:59.100", good, uid = "10123"), // another app logging with the stock tag (I2)
            line("17:09:59.200", bad),
            "11-21 17:09:59.300 D/listenlogread( 1000: 2099): canboxParse:[$good]",
            "garbage",
        )
        val r = CanFrameStats.compute(lines, now, zone)
        assertEquals(1, r.types.single().count)
        assertEquals(1, r.invalid)
        assertEquals(1L, r.foreign)
    }

    @Test
    fun anEmptyLogGivesNoTypes() {
        val r = CanFrameStats.compute(emptySequence(), now, zone)
        assertEquals(emptyList<CanFrameStats.TypeStat>(), r.types)
        assertEquals(0L, r.coveredMs)
        assertEquals(0f, r.totalPerSecond, 0f)
    }

    @Test
    fun logTimesAcrossNewYearBelongToThePreviousYear() {
        val jan1 = LocalDateTime.of(2027, 1, 1, 0, 0, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        val t = CanFrameStats.epochMs("12-31 23:59:50.000", 2027, jan1, zone)
        assertEquals(jan1 - 40_000L, t)
        assertNull(CanFrameStats.epochMs("13-45 99:00:00.000", 2027, jan1, zone))
        assertNull(CanFrameStats.epochMs("short", 2027, jan1, zone))
    }

    @Test
    fun frameTypeNeedsAValidStockFrame() {
        assertEquals(0x7F, CanFrameStats.frameType("canboxParse:[${frame(0x7F, 0x41, 0x42)}]"))
        assertNull(CanFrameStats.frameType("canboxParse:[2e]"))
        assertNull(CanFrameStats.frameType("something else"))
    }
}
