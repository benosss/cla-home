package app.clahome.car

import app.clahome.car.decode.CanFrameDecoder
import app.clahome.car.decode.CarStateReducer
import app.clahome.car.decode.StockLogEvent
import app.clahome.car.decode.TripComputer
import app.clahome.core.Gear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarStateReducerTest {

    private val r = CarStateReducer()
    private fun raw(hex: String, at: Long) = r.applyRaw(CanFrameDecoder.decode(hex)!!, at)
    private fun layer(name: String, at: Long) = r.applyLog(StockLogEvent.Layer(name), at)

    private val view0x12Original = "2e1203020100e7"
    private val view0x12Android = "2e1203010100e8"

    @Test
    fun reverseFollowsTheBaseFrameAndTheLayers() {
        raw("2e0106050000000000f3", 0) // ACC + reversing
        assertTrue(r.current.reverseActive)
        assertEquals(Gear.R, r.current.gear)
        raw("2e0106010000000000f7", 1_000)
        assertFalse(r.current.reverseActive)

        for (name in listOf("REVERSE", "REVERSE_360", "VGA_360_1", "ADH_360", "ORIGINAL_REVERSE", "REVERSE_AHD2")) {
            layer(name, 2_000)
            assertTrue(name, r.current.reverseActive)
            assertFalse(name, r.current.originalScreenActive)
            layer("ANDROID", 2_100)
            assertFalse(name, r.current.reverseActive)
        }
    }

    @Test
    fun otherVideoSourcesCoverAndroidLikeTheOriginalScreen() {
        for (name in listOf("ORIGINAL", "BT_CONNECT", "RECORDER", "DV", "DTV")) {
            layer(name, 0)
            assertTrue(name, r.current.originalScreenActive)
            layer("ANDROID", 100)
            assertFalse(name, r.current.originalScreenActive)
        }
        layer("ORIGINAL", 0)
        layer("SCREEN_OFF", 100)
        assertFalse(r.current.originalScreenActive)
        layer("ORIGINAL", 200)
        layer("QUERY", 300) // a query changes nothing
        assertTrue(r.current.originalScreenActive)
    }

    @Test
    fun aRepeatedOriginalViewFlagCannotHideTheOverlaysAgainAfterAndroidCameBack() {
        raw(view0x12Original, 0)
        assertTrue(r.current.originalScreenActive)
        layer("ANDROID", 1_000)
        assertFalse(r.current.originalScreenActive)
        // The CAN box keeps repeating its last view flag every few seconds.
        raw(view0x12Original, 5_000)
        r.applyLog(StockLogEvent.OriginalView("RADIO", original = true), 5_001)
        assertFalse(r.current.originalScreenActive)
        // A real change of the flag still counts.
        raw(view0x12Android, 10_000)
        raw(view0x12Original, 15_000)
        assertTrue(r.current.originalScreenActive)
    }

    @Test
    fun decodedOriginalViewIsAFallbackAndEdgeTriggeredToo() {
        r.applyLog(StockLogEvent.OriginalView("RADIO", original = true), 0)
        assertTrue(r.current.originalScreenActive)
        layer("ANDROID", 100)
        r.applyLog(StockLogEvent.OriginalView("RADIO", original = true), 5_000)
        assertFalse(r.current.originalScreenActive)
        r.applyLog(StockLogEvent.OriginalView("RADIO", original = false), 10_000)
        assertFalse(r.current.originalScreenActive)
    }

    private fun baseInfo(psi: Int) = baseInfo(psi, psi, psi, psi)
    private fun baseInfo(fl: Int, fr: Int, rl: Int, rr: Int) = StockLogEvent.BaseInfo(
        mapOf("psi_fl" to "$fl", "psi_fr" to "$fr", "psi_rl" to "$rl", "psi_rr" to "$rr"),
    )

    @Test
    fun tpmsStaysHiddenWhileFixedAt260AndNeedsPlausibleRepeatedValues() {
        repeat(10) { r.applyLog(baseInfo(260), it * 2_200L) }
        assertFalse(r.current.tpmsSupported)
        assertEquals(260, r.current.tpms!!.frontLeft)
        // Glitches don't count: zero, absurd values.
        r.applyLog(baseInfo(0, 250, 250, 250), 30_000)
        r.applyLog(baseInfo(65_535, 250, 250, 250), 32_000)
        r.applyLog(baseInfo(250, 248, 251, 249), 34_000)
        r.applyLog(baseInfo(260), 36_000) // back to the placeholder: the run restarts
        r.applyLog(baseInfo(250, 248, 251, 249), 38_000)
        r.applyLog(baseInfo(250, 248, 251, 249), 40_000)
        assertFalse(r.current.tpmsSupported)
        r.applyLog(baseInfo(251, 248, 251, 249), 42_000)
        assertTrue(r.current.tpmsSupported)
        // Sticky.
        r.applyLog(baseInfo(0, 0, 0, 0), 44_000)
        assertTrue(r.current.tpmsSupported)
    }

    @Test
    fun staleUntilTheNextFrame() {
        raw("2e360a3fff000000000000000081", 0)
        assertTrue(r.setStale(true))
        assertTrue(r.current.stale)
        assertFalse(r.setStale(true))
        raw("2e360a3fff000000000000000081", 20_000)
        assertFalse(r.current.stale)
    }

    @Test
    fun theCanBoxVersionIsTheStableModelField() {
        raw("2e7f1c4c592d42656e7a2d563234322c42372c38332c46302c41340000000069", 0)
        val first = r.current
        raw("2e7f1c4c592d42656e7a2d563234322c42372c38332c46302c41350000000068", 60_000)
        assertEquals("LY-Benz-V242", r.current.canboxVersion)
        assertEquals(first.canboxVersion, r.current.canboxVersion)
    }

    @Test
    fun theCarClockIsDecodedButNotPublished() {
        raw("2e08071a0b1411040000a2", 0)
        assertEquals(17, r.carClock!!.hour)
        assertEquals(4, r.carClock!!.minute)
    }

    @Test
    fun tripTimeAndAverageSpeedAreComputedFromTheSpeed() {
        // 0x36 frames every 2 s: 10 minutes at 60 km/h.
        var t = 0L
        while (t <= 10 * 60_000L) {
            raw(speedFrame(60), t)
            t += 2_000
        }
        assertEquals(10, r.current.tripTimeMin)
        assertEquals(10.0, r.tripDistanceKm, 0.05)
        assertEquals(60, r.current.avgSpeedKmh)
        // Then 10 minutes parked: the average halves.
        while (t <= 20 * 60_000L) {
            raw(speedFrame(0), t)
            t += 2_000
        }
        assertEquals(30, r.current.avgSpeedKmh)
        assertEquals(20, r.current.tripTimeMin)
    }

    @Test
    fun theTripSurvivesAShortAccDipButNotALongStandby() {
        val trip = TripComputer()
        trip.onSpeed(50, 0)
        trip.onSpeed(50, 72_000) // gap > 10 s: not integrated (reader restart)
        assertEquals(0.0, trip.distanceKm, 0.0001)
        trip.onSpeed(50, 74_000)
        assertTrue(trip.distanceKm > 0)
        val d = trip.distanceKm
        trip.onStandby(80_000)
        trip.onWake(115_000) // 35 s dip, as in raw-can-bt-session.log (engine start)
        assertEquals(d, trip.distanceKm, 0.0001)
        assertEquals(1, trip.tripMinutes(115_000))
        trip.onStandby(200_000)
        trip.onWake(200_000 + TripComputer.RESET_AFTER_STANDBY_MS)
        assertEquals(0.0, trip.distanceKm, 0.0001)
        assertEquals(0, trip.tripMinutes(200_000 + TripComputer.RESET_AFTER_STANDBY_MS))
        // A wake whose standby we never saw starts a new trip too.
        val other = TripComputer()
        other.onFrame(0)
        other.onWake(600_000)
        assertEquals(0, other.tripMinutes(600_000))
        assertNull(TripComputer().tripMinutes(0))
    }

    private fun speedFrame(kmh: Int): String {
        val payload = intArrayOf(0x3F, 0xFF, kmh, 0, 0, 0, 0, 0, 0, 0)
        var sum = 0x36 + payload.size
        payload.forEach { sum += it }
        val bytes = intArrayOf(0x2E, 0x36, payload.size) + payload + intArrayOf((sum and 0xFF) xor 0xFF)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
