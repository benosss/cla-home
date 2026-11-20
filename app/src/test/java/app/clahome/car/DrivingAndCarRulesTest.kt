package app.clahome.car

import app.clahome.core.CarState
import app.clahome.core.Doors
import app.clahome.core.DrivingState
import app.clahome.core.Lights
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.SpeedSource
import app.clahome.core.Tpms
import app.clahome.core.WarningKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingAndCarRulesTest {

    @Test
    fun movingIsAboveFiveKmhFromCanThenGps() {
        assertFalse(DrivingRules.of(CarState(speedKmh = 5), null).moving)
        val can = DrivingRules.of(CarState(speedKmh = 6), gpsSpeedKmh = 80)
        assertTrue(can.moving)
        assertEquals(6, can.speedKmh)
        assertEquals(SpeedSource.CAN, can.speedSource)
        val gps = DrivingRules.of(CarState(speedKmh = null), gpsSpeedKmh = 32)
        assertEquals(SpeedSource.GPS, gps.speedSource)
        assertTrue(gps.moving)
        val none = DrivingRules.of(CarState(), null)
        assertEquals(DrivingState(), none)
    }

    @Test
    fun nightIsLowBeam() {
        assertTrue(DrivingRules.of(CarState(lights = Lights(low = true)), null).night)
        assertFalse(DrivingRules.of(CarState(lights = Lights(high = true)), null).night)
    }

    @Test
    fun safetyAlertOnlyWhileMovingAndOnlyWithData() {
        val car = Samples.carParked.copy(doors = Doors(rearLeft = true, boot = true), handbrake = false, seatbeltWarning = true)
        assertNull(CarRules.safetyAlert(car, DrivingState(speedKmh = 3, moving = false)))
        val alert = CarRules.safetyAlert(car, DrivingState(speedKmh = 32, moving = true))!!
        assertEquals(listOf(SafetyIssue.DOOR_REAR_LEFT, SafetyIssue.BOOT, SafetyIssue.SEATBELT), alert.issues)
        assertEquals(32, alert.speedKmh)
        assertNull(CarRules.safetyAlert(car.copy(lastFrameAtMs = null), DrivingState(speedKmh = 32, moving = true)))
        assertNull(CarRules.safetyAlert(Samples.carParked.copy(handbrake = false), DrivingState(speedKmh = 50, moving = true)))
    }

    @Test
    fun lowTyreNeedsRealTpms() {
        val fixed = Samples.carParked.copy(tpms = Tpms(260, 260, 260, 260), tpmsSupported = false)
        assertNull(CarRules.lowTyre(fixed))
        val low = Samples.carParked.copy(tpms = Tpms(250, 180, 250, 250), tpmsSupported = true)
        val w = CarRules.lowTyre(low)!!
        assertEquals(WarningKind.LOW_TYRE, w.kind)
        assertEquals("Front right 1.8 bar", w.detail)
        assertNull(CarRules.lowTyre(low.copy(tpms = Tpms(250, 250, 250, 250))))
    }

    @Test
    fun lightsOnParkedNeedsEngineOff() {
        assertTrue(CarRules.lightsOnParked(Samples.carParked.copy(rpm = null)))
        assertFalse(CarRules.lightsOnParked(Samples.carParked.copy(rpm = 800)))
        assertFalse(CarRules.lightsOnParked(Samples.carParked.copy(rpm = null, lights = Lights())))
    }
}
