package app.clahome.car

import app.clahome.core.ButtonState
import app.clahome.core.CarState
import app.clahome.core.Doors
import app.clahome.core.DrivingState
import app.clahome.core.Gear
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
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
        assertTrue(DrivingRules.input(CarState(lights = Lights(low = true)), null).night)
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
    fun everySafetyIssueIsReported() {
        val car = Samples.carParked.copy(
            doors = Doors(frontLeft = true, frontRight = true, rearLeft = true, rearRight = true, boot = true, bonnet = true),
            seatbeltWarning = true,
            handbrake = true,
        )
        assertEquals(SafetyIssue.entries.toList(), CarRules.safetyIssues(car))
        // Right-hand drive: the driver's door is front RIGHT.
        assertEquals(
            listOf(SafetyIssue.DOOR_FRONT_RIGHT),
            CarRules.safetyIssues(Samples.carParked.copy(doors = Doors(frontRight = true), handbrake = false)),
        )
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
    fun lightsLeftOnWhenLeavingTheParkedCar() {
        val parked = Samples.carParked.copy(rpm = null) // handbrake on, low beam on, 0 km/h
        // Driver's door (front right) opens with the lights on: warn at once, whatever the RPM says.
        assertEquals(CarRules.LightsOn.LEAVING, CarRules.lightsOnParked(parked.copy(doors = Doors(frontRight = true)), rpmReported = false))
        // The passenger door doesn't count.
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(parked.copy(doors = Doors(frontLeft = true)), rpmReported = false))
        // Lights off, moving, no handbrake/P, or stale data: nothing.
        val leaving = parked.copy(doors = Doors(frontRight = true))
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(leaving.copy(lights = Lights()), false))
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(leaving.copy(speedKmh = 12), false))
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(leaving.copy(handbrake = false, gear = Gear.UNKNOWN), false))
        assertEquals(CarRules.LightsOn.LEAVING, CarRules.lightsOnParked(leaving.copy(handbrake = false, gear = Gear.P), false))
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(leaving.copy(stale = true), false))
        assertEquals(CarRules.LightsOn.LEAVING, CarRules.lightsOnParked(leaving.copy(lights = Lights(high = true)), false))
        assertEquals("Lights are on", CarRules.lightsWarning(CarRules.LightsOn.LEAVING)!!.title)
        assertEquals(WarningKind.LIGHTS_ON_PARKED, CarRules.lightsWarning(CarRules.LightsOn.LEAVING)!!.kind)
    }

    @Test
    fun lightsOnWithTheEngineOffNeedsACanBoxThatReportsRpm() {
        val parked = Samples.carParked.copy(rpm = null)
        // This car's CAN box reports RPM 0x3FFF (null) in every capture: no RPM says nothing about the engine.
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(parked, rpmReported = false))
        assertEquals(CarRules.LightsOn.ENGINE_OFF, CarRules.lightsOnParked(parked, rpmReported = true))
        assertEquals(CarRules.LightsOn.ENGINE_OFF, CarRules.lightsOnParked(parked.copy(rpm = 0), rpmReported = true))
        assertEquals(CarRules.LightsOn.NO, CarRules.lightsOnParked(parked.copy(rpm = 800), rpmReported = true))
        assertEquals("The engine is off", CarRules.lightsWarning(CarRules.LightsOn.ENGINE_OFF)!!.detail)
        assertNull(CarRules.lightsWarning(CarRules.LightsOn.NO))
    }

    @Test
    fun muteFollowsTheStockLauncher() {
        val m = MuteTracker()
        fun key(k: InputKey, s: ButtonState = ButtonState.UP) = m.onKey(InputEvent(k, s, 0))
        key(InputKey.MUTE)
        assertTrue(m.muted)
        key(InputKey.VOL_ADD, ButtonState.DOWN) // the stock launcher acts on release
        assertTrue(m.muted)
        key(InputKey.VOL_ADD) // MainService.addVolume unmutes
        assertFalse(m.muted)
        key(InputKey.MUTE)
        key(InputKey.MUTE)
        assertFalse(m.muted)
        key(InputKey.MUTE)
        m.reset()
        assertFalse(m.muted)
    }
}
