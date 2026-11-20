package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow

/**
 * Decoded car state. Numeric values are null until the CAN box reports them (or if this car never does).
 * Left/right are the car's physical sides: in this right-hand-drive car, front RIGHT is the driver.
 */
@Immutable
data class CarState(
    val doors: Doors = Doors(),
    val lights: Lights = Lights(),
    val handbrake: Boolean = false,
    val seatbeltWarning: Boolean = false,
    val gear: Gear = Gear.UNKNOWN,
    val speedKmh: Int? = null,
    val avgSpeedKmh: Int? = null,
    val outsideTempC: Float? = null,
    val rangeKm: Int? = null,
    val fuelL100: Float? = null,
    val odometerKm: Long? = null,
    val rpm: Int? = null,
    val tripTimeMin: Int? = null,
    /** False while all four sensors report the same fixed value (260 on this car): TPMS is then not fitted. */
    val tpmsSupported: Boolean = false,
    val tpms: Tpms? = null,
    val climate: Climate? = null,
    val radar: Radar? = null,
    /** ESP switched off / sport mode, from CAN 0x37. null = this car doesn't report it (hide the row). */
    val espOff: Boolean? = null,
    val sport: Boolean? = null,
    /** The car's original Audio 20 screen is shown instead of Android. */
    val originalScreenActive: Boolean = false,
    /** Reverse gear / reverse camera layer is up (drawn by hardware above Android). */
    val reverseActive: Boolean = false,
    val canboxVersion: String? = null,
    /** [Clock] time of the last decoded frame; null = no data yet (don't show "All closed" before this). */
    val lastFrameAtMs: Long? = null,
    /**
     * The source has gone quiet (no frame for 15 s while it was running, see [SourceHealth.Status.STALE]): every value
     * above is the last one seen, not live. Show the data as stale (e.g. grey pill "No signal").
     */
    val stale: Boolean = false,
) {
    val hasData: Boolean get() = lastFrameAtMs != null
}

@Immutable
data class Doors(
    val frontLeft: Boolean = false,
    val frontRight: Boolean = false,
    val rearLeft: Boolean = false,
    val rearRight: Boolean = false,
    val boot: Boolean = false,
    val bonnet: Boolean = false,
) {
    val anyOpen: Boolean get() = frontLeft || frontRight || rearLeft || rearRight || boot || bonnet
}

@Immutable
data class Lights(
    val low: Boolean = false,
    val high: Boolean = false,
    val fog: Boolean = false,
    val hazard: Boolean = false,
)

enum class Gear { P, R, N, D, UNKNOWN }

/** Tyre pressures as reported by the CAN box (raw units; 260 = 2.6 bar). */
@Immutable
data class Tpms(
    val frontLeft: Int,
    val frontRight: Int,
    val rearLeft: Int,
    val rearRight: Int,
)

@Immutable
data class Climate(
    val leftC: Float,
    val rightC: Float,
    /** 0 (off) to 7. Decoders clamp; models never throw on odd CAN data. */
    val fan: Int,
    val auto: Boolean,
    val ac: Boolean,
    val recirc: Boolean,
    val defrost: Boolean,
    /** The climate system is switched on (stock `iAirOpen`). false = "Off": the temperatures are only set points. */
    val on: Boolean = true,
)

/** Parking radar, one raw distance level per sensor as decoded (the stock driver's idle value is 12). */
@Immutable
data class Radar(
    val frontLeft: Int,
    val frontLeftMid: Int,
    val frontRightMid: Int,
    val frontRight: Int,
    val rearLeft: Int,
    val rearLeftMid: Int,
    val rearRightMid: Int,
    val rearRight: Int,
)

/** Health of a data source, for the About/diagnostics screen. [detail] must never contain secrets. */
@Immutable
data class SourceHealth(
    val source: String = "none",
    val status: Status = Status.STOPPED,
    val lastFrameAtMs: Long? = null,
    val restarts: Int = 0,
    val detail: String? = null,
    /** Decoded frames per second over the last few seconds; null before the first frame. */
    val framesPerSecond: Float? = null,
) {
    enum class Status { STOPPED, STARTING, OK, STALE, ERROR }
}

/**
 * Source of [CarState]. One implementation per data source (logcat reader today, a "data bridge"
 * later), so a second source can be swapped in without touching consumers.
 */
interface CarDataSource {
    val state: StateFlow<CarState>
    val health: StateFlow<SourceHealth>
}
