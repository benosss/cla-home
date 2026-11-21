package app.clahome.car.decode

import app.clahome.core.CarAudioSource
import app.clahome.core.CarState
import app.clahome.core.Doors
import app.clahome.core.Gear
import app.clahome.core.Tpms

/**
 * Folds raw CAN frames and the stock launcher's decoded callback lines into one [CarState].
 * Raw frames win: a decoded line only updates a category that has had no raw frame for [rawPreferenceMs].
 * Not thread-safe; the log pipeline calls it from one coroutine.
 *
 * Original screen and reverse: the MCU's layer callbacks (`onShowOrHideCarLayer`) are authoritative. The
 * CAN box's original-view flag (0x12 / `onOriginalCarView`, repeated every few seconds) only counts when
 * it changes, so a repeated stale "original" can never re-hide the overlays after the layer went back to
 * ANDROID. When unsure we prefer "Android visible": a wrong "covered" would hide safety alerts.
 * The same frame/line carries the car's audio source ([CarState.audioSource]), applied on every report.
 */
class CarStateReducer(private val rawPreferenceMs: Long = 5_000L) {

    private var state = CarState()
    private val lastRawAt = LongArray(CanUpdate.Category.entries.size) { Long.MIN_VALUE / 2 }
    private val trip = TripComputer()

    private var reversingBit = false
    private var inP = false
    private var inPReported = false
    private var layerReverse = false
    private var layerCovered = false
    private var viewOriginal = false
    private var lastRawView: Boolean? = null
    private var lastLogView: Boolean? = null
    private var tpmsSupported = false
    private var tpmsPlausibleReports = 0
    private var reportedAvgSpeed: Int? = null
    private var lastPublishedFrameAtMs: Long? = null

    val current: CarState get() = state

    /** The car's clock from the last 0x08 frame (diagnostics; the stock launcher sets the system time). */
    var carClock: CanUpdate.CarClock? = null
        private set

    /** Distance driven this trip, km (diagnostics and tests). */
    val tripDistanceKm: Double get() = trip.distanceKm

    /** ACC on after standby: a long standby starts a new trip. */
    fun onWake(nowMs: Long) = trip.onWake(nowMs)

    /** ACC off. */
    fun onStandby(nowMs: Long) = trip.onStandby(nowMs)

    /** Marks the data stale (no frames for a while) or live again. Returns true if the state changed. */
    fun setStale(stale: Boolean): Boolean {
        if (state.stale == stale) return false
        state = state.copy(stale = stale)
        return true
    }

    /** Returns true if the published state changed. */
    fun applyRaw(update: CanUpdate, nowMs: Long): Boolean {
        lastRawAt[update.category.ordinal] = nowMs
        trip.onFrame(nowMs)
        var s = state
        when (update) {
            is CanUpdate.Base -> {
                inP = update.inP
                if (update.inP) inPReported = true
                reversingBit = update.reversing
                update.speedKmh?.let { trip.onSpeed(it, nowMs) }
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
            is CanUpdate.Running -> {
                update.speedKmh?.let { trip.onSpeed(it, nowMs) }
                s = s.copy(speedKmh = update.speedKmh ?: s.speedKmh, rpm = update.rpm)
            }
            is CanUpdate.Running35 -> s = s.copy(
                lights = s.lights.copy(low = update.lowBeam, high = update.highBeam, fog = update.fog),
                handbrake = update.handbrake,
                // 0 = not reported in this frame (seen with the engine off): keep the last real range.
                rangeKm = update.rangeKm ?: s.rangeKm,
                rpm = update.rpm,
                outsideTempC = update.outsideTempC ?: s.outsideTempC,
                odometerKm = update.odometerKm ?: s.odometerKm,
            )
            is CanUpdate.Air -> s = s.copy(climate = update.climate)
            is CanUpdate.RadarUpdate -> s = s.copy(radar = s.radar.withLevels(update.rear, update.levels))
            is CanUpdate.OriginalView -> {
                if (update.original != lastRawView) {
                    lastRawView = update.original
                    viewOriginal = update.original
                }
                // The audio source counts on every frame (it isn't a safety signal); an unknown code clears it.
                s = s.copy(audioSource = CarAudioSource.fromCode(update.sourceCode))
            }
            is CanUpdate.Version -> s = s.copy(canboxVersion = update.model.ifEmpty { null } ?: s.canboxVersion)
            is CanUpdate.CarClock -> carClock = update
            is CanUpdate.Key, is CanUpdate.Unknown -> Unit
        }
        return publish(s, nowMs)
    }

    /** Returns true if the published state changed. */
    fun applyLog(event: StockLogEvent, nowMs: Long): Boolean {
        trip.onFrame(nowMs)
        var s = state
        when (event) {
            is StockLogEvent.BaseInfo -> s = applyBaseInfo(s, event.fields, nowMs)
            is StockLogEvent.RunningInfo -> {
                val f = event.fields
                // Smartpie-only fields; on this car they read 0 and stay "not reported".
                reportedAvgSpeed = f.int("averSpeed")?.takeIf { it > 0 } ?: reportedAvgSpeed
                if (fresh(CanUpdate.Category.RUNNING, nowMs)) return publish(s, nowMs)
                val speed = f.int("curSpeed")?.let(CanFrameDecoder::validSpeed)
                speed?.let { trip.onSpeed(it, nowMs) }
                s = s.copy(
                    speedKmh = speed ?: s.speedKmh,
                    rangeKm = f.int("mileage")?.let(CanFrameDecoder::validRange) ?: s.rangeKm,
                    odometerKm = f.long("totalMileage")?.takeIf { it > 0 }?.let { it / 10 } ?: s.odometerKm,
                    outsideTempC = f["outsideTemp"]?.toFloatOrNull()?.let(CanFrameDecoder::validTemp) ?: s.outsideTempC,
                    rpm = f.int("revolutions")?.let(CanFrameDecoder::validRpm),
                    // Unverified scale (0.1 L/100 km); only the Smartpie protocol fills it.
                    fuelL100 = f.int("oilConsumption")?.takeIf { it > 0 }?.let { it / 10f } ?: s.fuelL100,
                )
            }
            is StockLogEvent.AirInfo -> if (!fresh(CanUpdate.Category.AIR, nowMs)) s = s.copy(climate = event.climate)
            is StockLogEvent.OriginalView -> {
                if (event.original != lastLogView) {
                    lastLogView = event.original
                    if (!fresh(CanUpdate.Category.VIEW, nowMs)) viewOriginal = event.original
                }
                // Raw 0x12 frames win; the line names the source the same way (`source--RADIO`).
                if (event.source != null && !fresh(CanUpdate.Category.VIEW, nowMs)) {
                    s = s.copy(audioSource = CarAudioSource.fromLogName(event.source))
                }
            }
            is StockLogEvent.Layer -> applyLayer(event.name)
            is StockLogEvent.CanboxInfo -> s = s.copy(canboxVersion = s.canboxVersion ?: event.model)
            is StockLogEvent.Key, StockLogEvent.Wake, StockLogEvent.Standby -> return false
        }
        return publish(s, nowMs)
    }

    /** `ECarLayer` names from `onShowOrHideCarLayer` (see the stock MainService switch). */
    private fun applyLayer(name: String) {
        when {
            name == "QUERY" -> Unit
            name == "ANDROID" || name == "SCREEN_OFF" -> {
                layerReverse = false
                layerCovered = false
                // Back to Android also means the original screen is gone, whatever 0x12 said last.
                viewOriginal = false
            }
            // REVERSE, REVERSE_AHD1-4, REVERSE_360, REVERSE_360_1, VGA_360_1/2, ADH_360, ORIGINAL_REVERSE.
            "REVERSE" in name || "360" in name -> {
                layerReverse = true
                layerCovered = false
            }
            // ORIGINAL, BT_CONNECT, RECORDER, DV, DTV: another video source covers Android.
            else -> {
                layerReverse = false
                layerCovered = true
            }
        }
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
        // TPMS has no raw frame on this protocol path (only Smartpie's 0x0D fills psi_*).
        val psi = listOf("psi_fl", "psi_fr", "psi_rl", "psi_rr").map { f.int(it) }
        if (psi.all { it != null }) {
            val values = psi.map { it!! }
            val plausible = values.all { it in TPMS_MIN_RAW..TPMS_MAX_RAW }
            val placeholder = values.all { it == TPMS_PLACEHOLDER }
            // Supported once real-looking values (not the fixed placeholder) arrive several times in a row.
            // Sticky: a sensor dropping out later must not hide the tyres again.
            tpmsPlausibleReports = if (plausible && !placeholder) tpmsPlausibleReports + 1 else 0
            if (tpmsPlausibleReports >= TPMS_CONFIRM_REPORTS) tpmsSupported = true
            s = s.copy(tpms = Tpms(values[0], values[1], values[2], values[3]))
        }
        return s
    }

    private fun publish(candidate: CarState, nowMs: Long): Boolean {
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
            originalScreenActive = !reverse && (layerCovered || viewOriginal),
            tpmsSupported = tpmsSupported,
            tripTimeMin = trip.tripMinutes(nowMs),
            avgSpeedKmh = reportedAvgSpeed ?: trip.averageKmh(nowMs),
            lastFrameAtMs = state.lastFrameAtMs,
            stale = false,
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

    companion object {
        /** What every sensor reads on this car, which has no TPMS fitted. */
        const val TPMS_PLACEHOLDER = 260

        /** Plausible raw pressure range (1.2 to 4.5 bar). */
        const val TPMS_MIN_RAW = 120
        const val TPMS_MAX_RAW = 450
        const val TPMS_CONFIRM_REPORTS = 3
        private const val FRAME_TIME_REFRESH_MS = 5_000L
    }
}
