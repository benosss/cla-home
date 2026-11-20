package app.clahome.core

import androidx.compose.ui.graphics.Color

/**
 * Realistic sample values for previews, screenshot tests and stubs. Car values match the ground truth
 * captured on the car (docs/SPEC.md section 3): parked in P, handbrake on, low beam on, 29 °C outside.
 */
object Samples {
    val carParked = CarState(
        lights = Lights(low = true),
        handbrake = true,
        gear = Gear.P,
        speedKmh = 0,
        avgSpeedKmh = 34,
        outsideTempC = 29.0f,
        rangeKm = 512,
        // This car's CAN box never reports fuel (docs/car-data.md): the UI must look right without it.
        fuelL100 = null,
        odometerKm = 48_213,
        rpm = 0,
        tripTimeMin = 42,
        tpmsSupported = false,
        climate = Climate(leftC = 21.5f, rightC = 21.5f, fan = 3, auto = true, ac = true, recirc = false, defrost = false),
        canboxVersion = "sample",
        lastFrameAtMs = 0L,
    )

    val carDoorOpen = carParked.copy(doors = Doors(rearLeft = true))

    val media = MediaState(
        appPackage = Packages.SPOTIFY,
        appLabel = "Spotify",
        title = "Midnight City",
        artist = "M83",
        album = "Hurry Up, We're Dreaming",
        art = null,
        durationMs = 243_000L,
        positionMs = 81_000L,
        positionUpdatedAtMs = 0L,
        isPlaying = true,
        // Card tint as ArtColors clamps it (dark behind text); glow colours kept bright enough to see (A3).
        colors = MediaColors(c1 = Color(0xFF4A1C94), c2 = Color(0xFF173DA8), glow1 = Color(0xFF6D28D9), glow2 = Color(0xFF1D4ED8)),
    )

    val connectivity = ConnectivityState(
        kind = ConnectionKind.SIM,
        generation = "4G",
        bars = 3,
        phoneName = "iPhone",
        internet = true,
    )

    val weather = WeatherState(
        tempC = 28.4f,
        condition = WeatherCondition.PARTLY_CLOUDY,
        label = "Partly cloudy",
        updatedAtWallMs = 0L,
    )

    val incomingCall = CallState.Ringing(name = "Alex Morgan", number = "+44 7700 900123")
}
