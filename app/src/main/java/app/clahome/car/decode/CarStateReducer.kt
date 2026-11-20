package app.clahome.car.decode

import app.clahome.core.CarState
import app.clahome.core.Doors
import app.clahome.core.Gear
import app.clahome.core.Tpms

/**
 * Folds raw CAN frames and the stock launcher's decoded callback lines into one [CarState].
 * Raw frames win: a decoded line only updates a category that has had no raw frame for [rawPreferenceMs].
 * Not thread-safe; the log pipeline calls it from one coroutine.
 */
class CarStateReducer(private val rawPreferenceMs: Long = 5_000L) {

    private var state = CarState()
    private val lastRawAt = LongArray(CanUpdate.Category.entries.size) { Long.MIN_VALUE / 2 }

    private var reversingBit = false
    private var inP = false
    private var inPReported = false
    private var layerReverse = false
    private var layerOriginal = false
    private var viewOriginal = false
    private var tpmsSupported = false
    private var tripStartAtMs: Long? = null
    private var lastPublishedFrameAtMs: Long? = null

    val current: CarState get() = state

    /** ACC on after standby: the trip timer restarts. */
    fun onWake(nowMs: Long) {
        tripStartAtMs = nowMs
    }

    /** Returns true if the published state changed. */
    fun applyRaw(update: CanUpdate, nowMs: Long): Boolean {
        lastRawAt[update.category.ordinal] = nowMs
        var s = state
        when (update) {
            is CanUpdate.Base -> {
                inP = update.inP
                if (update.inP) inPReported = true
                reversingBit = update.reversing
                s = s.copy(lights = s.lights.copy(low = update.lowBeam), speedKmh = update.speedKmh ?: s.speedKmh)
            }
            is CanUpdate.Doors -> s = s.copy(
                doors = Doors(
                    frontLeft = update.frontLeft,
                    frontRight = update.frontRight,
                    rearLeft = update.rearLeft,
                    rearRight = update.rearRight,
                    boot = update.boot,
                    bonnet = update.bonnet,
                ),
                seatbeltWarning = update.seatbeltWarning,
            )
            is CanUpdate.Running -> s = s.copy(speedKmh = update.speedKmh ?: s.speedKmh, rpm = update.rpm)
            is CanUpdate.Running35 -> s = s.copy(
                lights = s.lights.copy(low = update.lowBeam, high = update.highBeam, fog = update.fog),
                handbrake = update.handbrake,
                rangeKm = update.rangeKm ?: s.rangeKm,
                rpm = update.rpm,
                outsideTempC = update.outsideTempC ?: s.outsideTempC,
                odometerKm = update.odometerKm ?: s.odometerKm,
            )
            is CanUpdate.Air -> s = s.copy(climate = update.climate)
            is CanUpdate.RadarUpdate -> s = s.copy(radar = s.radar.withLevels(update.rear, update.levels))
            is CanUpdate.OriginalView -> viewOriginal = update.original
            is CanUpdate.Panel -> s = s.copy(espOff = update.espOff, sport = update.sport)
            is CanUpdate.Version -> s = s.copy(canboxVersion = update.text)
        }
        return publish(s, nowMs)
    }

    /** Returns true if the published state changed. */
    fun applyLog(event: StockLogEvent, nowMs: Long): Boolean {
        var s = state
        when (event) {
            is StockLogEvent.BaseInfo -> s = applyBaseInfo(s, event.fields, nowMs)
            is StockLogEvent.RunningInfo -> {
                if (fresh(CanUpdate.Category.RUNNING, nowMs)) return publish(s, nowMs)
                val f = event.fields
                s = s.copy(
                    speedKmh = f.int("curSpeed") ?: s.speedKmh,
                    avgSpeedKmh = f.int("averSpeed")?.takeIf { it > 0 } ?: s.avgSpeedKmh,
                    rangeKm = f.int("mileage")?.let(CanFrameDecoder::validRange) ?: s.rangeKm,
                    odometerKm = f.long("totalMileage")?.takeIf { it > 0 }?.let { it / 10 } ?: s.odometerKm,
                    outsideTempC = f["outsideTemp"]?.toFloatOrNull()?.let(CanFrameDecoder::validTemp) ?: s.outsideTempC,
                    rpm = f.int("revolutions")?.let(CanFrameDecoder::validRpm),
                    // Only the Smartpie protocol fills this (unverified scale: 0.1 L/100 km).
                    fuelL100 = f.int("oilConsumption")?.takeIf { it > 0 }?.let { it / 10f } ?: s.fuelL100,
                )
            }
            is StockLogEvent.AirInfo -> if (!fresh(CanUpdate.Category.AIR, nowMs)) s = s.copy(climate = event.climate)
            is StockLogEvent.OriginalView -> if (!fresh(CanUpdate.Category.VIEW, nowMs)) viewOriginal = event.original
            is StockLogEvent.Layer -> {
                val name = event.name
                layerReverse = "REVERSE" in name || "360" in name
                layerOriginal = !layerReverse && (name == "ORIGINAL" || name == "BT_CONNECT")
                // Back to Android also means the original screen is gone, whatever the last 0x12 frame said.
                if (name == "ANDROID") viewOriginal = false
            }
            is StockLogEvent.CanboxInfo -> s = s.copy(canboxVersion = s.canboxVersion ?: event.text)
            is StockLogEvent.Key, StockLogEvent.Wake, StockLogEvent.Standby -> return false
        }
        return publish(s, nowMs)
    }

    private fun applyBaseInfo(start: CarState, f: Map<String, String>, nowMs: Long): CarState {
        var s = start
        if (!fresh(CanUpdate.Category.BASE, nowMs)) {
            f.bool("iInP")?.let { inP = it; if (it) inPReported = true }
            f.bool("iInRevering")?.let { reversingBit = it }
        }
        if (!fresh(CanUpdate.Category.DOORS, nowMs)) {
            s = s.copy(
                doors = Doors(
                    frontLeft = f.bool("iLeftFrontOpen") ?: s.doors.frontLeft,
                    frontRight = f.bool("iRightFrontOpen") ?: s.doors.frontRight,
                    rearLeft = f.bool("iLeftBackOpen") ?: s.doors.rearLeft,
                    rearRight = f.bool("iRightBackOpen") ?: s.doors.rearRight,
                    boot = f.bool("iBack") ?: s.doors.boot,
                    bonnet = f.bool("iFront") ?: s.doors.bonnet,
                ),
                seatbeltWarning = f.bool("iSafetyBelt") ?: s.seatbeltWarning,
            )
        }
        if (!fresh(CanUpdate.Category.RUNNING, nowMs) && !fresh(CanUpdate.Category.BASE, nowMs)) {
            s = s.copy(
                lights = s.lights.copy(
                    low = f.bool("iNearLightOpen") ?: s.lights.low,
                    high = f.bool("iDistantLightOpen") ?: s.lights.high,
                    fog = f.bool("foglight") ?: s.lights.fog,
                ),
                handbrake = f.bool("iBrake") ?: s.handbrake,
            )
        }
        // TPMS has no raw frame on this protocol path.
        val psi = listOf("psi_fl", "psi_fr", "psi_rl", "psi_rr").map { f.int(it) }
        if (psi.all { it != null }) {
            val (fl, fr, rl, rr) = psi.map { it!! }
            val values = listOf(fl, fr, rl, rr)
            // Unsupported while every sensor reports the fixed placeholder (260 on this car). Sticky once real.
            if (values.all { it > 0 } && values.any { it != TPMS_PLACEHOLDER }) tpmsSupported = true
            s = s.copy(tpms = Tpms(fl, fr, rl, rr))
        }
        return s
    }

    private fun publish(candidate: CarState, nowMs: Long): Boolean {
        if (tripStartAtMs == null) tripStartAtMs = nowMs
        val reverse = reversingBit || layerReverse
        val gear = when {
            reversingBit -> Gear.R
            inP -> Gear.P
            // Only infer D on a car whose CAN box has ever reported P (this one doesn't).
            inPReported -> Gear.D
            else -> Gear.UNKNOWN
        }
        var next = candidate.copy(
            gear = gear,
            reverseActive = reverse,
            originalScreenActive = !reverse && (layerOriginal || viewOriginal),
            tpmsSupported = tpmsSupported,
            tripTimeMin = ((nowMs - (tripStartAtMs ?: nowMs)) / 60_000L).toInt(),
            lastFrameAtMs = state.lastFrameAtMs,
        )
        // Refresh lastFrameAtMs on real changes, else at most every few seconds, so a steady stream of
        // identical frames doesn't re-emit the state several times a second.
        val last = lastPublishedFrameAtMs
        val changed = next != state
        if (changed || last == null || nowMs - last >= FRAME_TIME_REFRESH_MS) {
            next = next.copy(lastFrameAtMs = nowMs)
            lastPublishedFrameAtMs = nowMs
        }
        if (next == state) return false
        state = next
        return true
    }

    private fun fresh(category: CanUpdate.Category, nowMs: Long) =
        nowMs - lastRawAt[category.ordinal] < rawPreferenceMs

    private fun Map<String, String>.bool(key: String): Boolean? = when (this[key]) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun Map<String, String>.int(key: String): Int? = this[key]?.toIntOrNull()
    private fun Map<String, String>.long(key: String): Long? = this[key]?.toLongOrNull()

    private companion object {
        const val TPMS_PLACEHOLDER = 260
        const val FRAME_TIME_REFRESH_MS = 5_000L
    }
}
