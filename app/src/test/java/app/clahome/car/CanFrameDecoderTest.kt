package app.clahome.car

import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CanUpdate
import app.clahome.core.ButtonState
import app.clahome.core.InputKey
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
        // Same layout while driving (stock analyzeCarRunningInfoPro2): RPM in bytes 3-4, speed in byte 5.
        val driving = CanFrameDecoder.decode("2e360a083448000000000000003b") as CanUpdate.Running
        assertEquals(72, driving.speedKmh)
        assertEquals(0x0834, driving.rpm)
        // 0xFF is an invalid marker, not 255 km/h.
        assertNull((CanFrameDecoder.decode("2e360a3fffff0000000000000082") as CanUpdate.Running).speedKmh)
    }

    @Test
    fun onlyTheFrameTypesSeenOnThisCarAreDecoded() {
        val types = rawFrames.mapNotNull { CanFrameDecoder.decode(it) }.groupBy { it::class.simpleName }.mapValues { it.value.size }
        // raw-can-bt-session.log: 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x08, 0x0A, 0x12, 0x35, 0x36, 0x7F.
        assertEquals(setOf("Base", "Key", "Air", "RadarUpdate", "Doors", "CarClock", "Unknown", "OriginalView", "Running35", "Running", "Version"), types.keys)
        val unknown = rawFrames.mapNotNull { CanFrameDecoder.decode(it) as? CanUpdate.Unknown }
        assertEquals(listOf(0x0A), unknown.map { it.type }.distinct())
    }

    @Test
    fun frame0x37IsUnverifiedAndReportedAsUnknown() {
        // Stock: SCarPanelInfo (sport/ESP). Never seen in any capture from this car, so not trusted.
        val u = CanFrameDecoder.decode("2e3702044082") as CanUpdate.Unknown
        assertEquals(0x37, u.type)
        assertEquals("2e3702044082", u.hex)
    }

    @Test
    fun keyFrames0x02() {
        fun key(hex: String) = CanFrameDecoder.decode(hex) as CanUpdate.Key
        assertEquals(CanUpdate.Key(0x41, InputKey.TURN_LEFT, ButtonState.DOWN), key("2e02024101b9"))
        assertEquals(CanUpdate.Key(0x40, InputKey.TURN_RIGHT, ButtonState.DOWN), key("2e02024001ba"))
        assertEquals(CanUpdate.Key(0x0d, InputKey.PRESS, ButtonState.UP), key("2e02020d00ee"))
        assertEquals(CanUpdate.Key(0x0b, InputKey.DOWN, ButtonState.LONG_PRESS), key("2e02020b02ee"))
        assertEquals(InputKey.HOME, key("2e02020c00ef").key)
        assertEquals(InputKey.BACK, key("2e02021000eb").key)
    }

    @Test
    fun carClock0x08() {
        // 17:04 on 20 Nov 2026, logged at 17:04:01.924.
        val c = CanFrameDecoder.decode("2e08071a0b1411040000a2") as CanUpdate.CarClock
        assertEquals(CanUpdate.CarClock(2026, 11, 20, 17, 4, twelveHour = false), c)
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
    fun realClimateFramesFromTheCarWithTheEngineRunning() {
        // 2026-11-21, engine running: the owner switched the climate on (stock UI: AUTO, 20/20), then off ("Air OFF").
        val on = (CanFrameDecoder.decode("2e030790400a0a00000011") as CanUpdate.Air).climate
        assertTrue(on.on) // b3 = 0x90: bit7 on
        assertTrue(on.auto) // bit4 auto
        assertFalse(on.ac) // bit6 A/C compressor not reported on
        assertFalse(on.defrost)
        assertTrue(on.recirc) // bit5 = 0: stock iInnerLoop
        assertEquals(20.0f, on.leftC, 0.01f) // b5 = 0x0a: 15 + 10/2
        assertEquals(20.0f, on.rightC, 0.01f)
        assertEquals(0, on.fan) // b4 = 0x40: face vents (not modelled), level 0

        val off = (CanFrameDecoder.decode("2e030710400a0a00000091") as CanUpdate.Air).climate
        assertFalse(off.on) // b3 = 0x10: bit7 clear = "Air OFF"
        assertTrue(off.auto)
        assertEquals(20.0f, off.leftC, 0.01f)
        assertEquals(20.0f, off.rightC, 0.01f)
        assertEquals(on.copy(on = false), off)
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
        // The last field counts minutes and the second follows ACC: only the first is a version.
        val models = rawFrames.mapNotNull { CanFrameDecoder.decode(it) as? CanUpdate.Version }
        assertTrue(models.map { it.text }.distinct().size > 3)
        assertEquals(listOf("LY-Benz-V242"), models.map { it.model }.distinct())

        val front = CanFrameDecoder.decode("2e05061ea62d0f0000f4") as CanUpdate.RadarUpdate
        assertFalse(front.rear)
        assertEquals(listOf(2, 12, 3, 1), front.levels)
    }

    @Test
    fun climateOnOff() {
        // The capture's 0x03 has iAirOpen = false (the decoded line agrees).
        assertFalse((CanFrameDecoder.decode("2e030710000a0a000000d1") as CanUpdate.Air).climate.on)
        val on = (CanFrameDecoder.decode("2e0307d0030d0e00000007") as CanUpdate.Air).climate
        assertTrue(on.on)
        assertTrue(on.ac)
        assertTrue(on.auto)
        assertEquals(21.5f, on.leftC, 0.01f)
        assertEquals(22.0f, on.rightC, 0.01f)
        assertEquals(3, on.fan)
    }

    @Test
    fun reverseBitAndRangeWhenReported() {
        val reverse = CanFrameDecoder.decode("2e0106050000000000f3") as CanUpdate.Base
        assertTrue(reverse.reversing)
        assertTrue(reverse.accOn)
        val r = CanFrameDecoder.decode("2e350b020001f408348a000ab370d5") as CanUpdate.Running35
        assertEquals(500, r.rangeKm)
        assertEquals(0x0834, r.rpm)
        assertFalse(r.handbrake)
    }
}
