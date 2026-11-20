package app.clahome.car

import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CanUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanFrameDecoderTest {

    private val rawFrames: List<String> = Fixtures.lines("raw-can-bt-session.log")
        .filter { "D/driverlog_canbox" in it }
        .mapNotNull { Regex("""canboxParse:\[([0-9a-f]+)]""").find(it)?.groupValues?.get(1) }

    @Test
    fun everyFrameInTheCaptureHasAValidChecksum() {
        assertTrue(rawFrames.size > 400)
        rawFrames.forEach { hex ->
            val bytes = CanFrameDecoder.hexToBytes(hex)
            assertNotNull(hex, bytes)
            assertTrue(hex, CanFrameDecoder.isValid(bytes!!))
        }
    }

    @Test
    fun corruptFramesAreRejected() {
        assertNull(CanFrameDecoder.decode("2e350b020100003fff8b000ab370c7")) // checksum off by one
        assertNull(CanFrameDecoder.decode("2e350b020100003fff8b000ab370")) // truncated
        assertNull(CanFrameDecoder.decode("zz"))
        assertNull(CanFrameDecoder.decode(""))
    }

    @Test
    fun runningInfo0x35MatchesTheCluster() {
        // Cluster at 16:37-17:08: 29.0 °C outside, low beam on, handbrake on, engine off.
        val r = CanFrameDecoder.decode("2e350b020100003fff8b000ab370c6") as CanUpdate.Running35
        assertTrue(r.lowBeam)
        assertFalse(r.highBeam)
        assertFalse(r.fog)
        assertTrue(r.handbrake)
        assertEquals(29.5f, r.outsideTempC!!, 0.01f)
        assertEquals(70_129L, r.odometerKm) // 701296 tenths, shown /10 by the stock RunningFrag
        assertNull(r.rpm) // 0x3FFF = engine off
        assertNull(r.rangeKm) // 0 = not reported

        val cooler = CanFrameDecoder.decode("2e350b020100003fff8a000ab370c7") as CanUpdate.Running35
        assertEquals(29.0f, cooler.outsideTempC!!, 0.01f)
    }

    @Test
    fun speedFrame0x36ReportsZero() {
        val r = CanFrameDecoder.decode("2e360a3fff000000000000000081") as CanUpdate.Running
        assertEquals(0, r.speedKmh)
        assertNull(r.rpm)
    }

    @Test
    fun doorFrame0x06HasTheFrontLeftDoorOpen() {
        val d = CanFrameDecoder.decode("2e06024200b5") as CanUpdate.Doors
        assertTrue(d.frontLeft)
        assertFalse(d.frontRight)
        assertFalse(d.rearLeft || d.rearRight || d.boot || d.bonnet)
        assertTrue(d.seatbeltWarning)
    }

    @Test
    fun baseFrame0x01() {
        val off = CanFrameDecoder.decode("2e0106010000000000f7") as CanUpdate.Base
        assertTrue(off.accOn)
        assertFalse(off.lowBeam)
        assertFalse(off.reversing)
        assertEquals(0, off.speedKmh)
        val on = CanFrameDecoder.decode("2e0106030000000000f5") as CanUpdate.Base
        assertTrue(on.lowBeam)
    }

    @Test
    fun climateRadarViewAndVersion() {
        val air = (CanFrameDecoder.decode("2e030710000a0a000000d1") as CanUpdate.Air).climate
        assertEquals(20.0f, air.leftC, 0.01f)
        assertEquals(20.0f, air.rightC, 0.01f)
        assertTrue(air.auto)
        assertFalse(air.ac)
        assertTrue(air.recirc) // stock: iInnerLoop = bit5 == 0, and the decoded line says iInnerLoop=true
        assertEquals(0, air.fan)

        val radar = CanFrameDecoder.decode("2e0406a6a6a6a600005d") as CanUpdate.RadarUpdate
        assertTrue(radar.rear)
        assertEquals(listOf(12, 12, 12, 12), radar.levels)

        val view = CanFrameDecoder.decode("2e1203010100e8") as CanUpdate.OriginalView
        assertFalse(view.original)

        val version = CanFrameDecoder.decode(
            "2e7f1c4c592d42656e7a2d563234322c42372c38332c46302c41380000000065",
        ) as CanUpdate.Version
        assertEquals("LY-Benz-V242,B7,83,F0,A8", version.text)
    }
}
