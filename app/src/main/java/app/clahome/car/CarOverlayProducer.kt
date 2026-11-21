package app.clahome.car

import android.content.Context
import android.media.AudioManager
import app.clahome.core.AppServices
import app.clahome.core.ButtonState
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.DrivingState
import app.clahome.core.Gear
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.OverlayEvent
import app.clahome.core.SafetyIssue
import app.clahome.core.StockEvent
import app.clahome.core.WarningKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

/** Overlay rules for car data, pure so they can be unit-tested. */
object CarRules {
    /** Below this (raw, 260 = 2.6 bar) a tyre counts as low. Only used when TPMS is really fitted. */
    const val LOW_TYRE_RAW = 200

    /** Lights on, parked, engine known to be off for this long → amber warning. */
    const val LIGHTS_ON_PARKED_MS = 120_000L

    /** A 360° view we opened is closed above this speed (the reverse camera is never touched). */
    const val CAMERA_AUTO_CLOSE_KMH = 20

    fun safetyIssues(car: CarState): List<SafetyIssue> = buildList {
        if (!car.hasData) return@buildList
        val d = car.doors
        if (d.frontLeft) add(SafetyIssue.DOOR_FRONT_LEFT)
        if (d.frontRight) add(SafetyIssue.DOOR_FRONT_RIGHT)
        if (d.rearLeft) add(SafetyIssue.DOOR_REAR_LEFT)
        if (d.rearRight) add(SafetyIssue.DOOR_REAR_RIGHT)
        if (d.boot) add(SafetyIssue.BOOT)
        if (d.bonnet) add(SafetyIssue.BONNET)
        if (car.seatbeltWarning) add(SafetyIssue.SEATBELT)
        if (car.handbrake) add(SafetyIssue.HANDBRAKE)
    }

    /** The safety banner shows only while moving and stays until the issue is fixed (or the car stops). */
    fun safetyAlert(car: CarState, driving: DrivingState): OverlayEvent.SafetyAlert? {
        if (!driving.moving) return null
        val issues = safetyIssues(car)
        return if (issues.isEmpty()) null else OverlayEvent.SafetyAlert(issues, driving.speedKmh)
    }

    fun lowTyre(car: CarState): OverlayEvent.Warning? {
        val t = car.tpms ?: return null
        if (!car.tpmsSupported) return null
        val low = listOf("Front left" to t.frontLeft, "Front right" to t.frontRight, "Rear left" to t.rearLeft, "Rear right" to t.rearRight)
            .filter { it.second in 1 until LOW_TYRE_RAW }
        if (low.isEmpty()) return null
        val detail = low.joinToString(" · ") { (name, raw) -> String.format(Locale.UK, "%s %.1f bar", name, raw / 100f) }
        return OverlayEvent.Warning(TYRE_ID, WarningKind.LOW_TYRE, "Low tyre pressure", detail)
    }

    enum class LightsOn { NO, LEAVING, ENGINE_OFF }

    private fun parked(car: CarState) = (car.speedKmh ?: 0) == 0 && (car.handbrake || car.gear == Gear.P)

    /**
     * Lights left on when parked:
     * - [LightsOn.LEAVING]: parked with the lights on and the driver's door (front RIGHT, RHD) open. Warn now.
     * - [LightsOn.ENGINE_OFF]: parked with the lights on and the engine off. Only once this CAN box has shown
     *   that it reports RPM at all ([rpmReported]); otherwise "no RPM" says nothing about the engine.
     */
    fun lightsOnParked(car: CarState, rpmReported: Boolean): LightsOn {
        if (!car.hasData || car.stale || !parked(car) || !(car.lights.low || car.lights.high)) return LightsOn.NO
        return when {
            car.doors.frontRight -> LightsOn.LEAVING
            rpmReported && (car.rpm == null || car.rpm == 0) -> LightsOn.ENGINE_OFF
            else -> LightsOn.NO
        }
    }

    fun lightsWarning(kind: LightsOn): OverlayEvent.Warning? = when (kind) {
        LightsOn.NO -> null
        LightsOn.LEAVING -> OverlayEvent.Warning(LIGHTS_ID, WarningKind.LIGHTS_ON_PARKED, "Lights are on", "Switch them off before you leave")
        LightsOn.ENGINE_OFF -> OverlayEvent.Warning(LIGHTS_ID, WarningKind.LIGHTS_ON_PARKED, "Lights are on", "The engine is off")
    }

    /** What the driver controls on the climate panel; the fan counts only in manual mode (AUTO steps it itself). */
    fun climateControls(c: Climate): Climate = if (c.auto) c.copy(fan = -1) else c

    const val TYRE_ID = "tyre"
    const val LIGHTS_ID = "lights"
}

/**
 * Mute as the stock launcher tracks it: MUTE toggles, VOL+/- unmute (`MainService.addVolume`). The stock
 * mute switches the amplifier through the MCU, not Android's stream mute, so we mirror it. Not thread-safe.
 */
internal class MuteTracker {
    var muted: Boolean = false
        private set

    fun onKey(event: InputEvent) {
        if (event.btnState != ButtonState.UP) return
        when (event.key) {
            InputKey.MUTE -> muted = !muted
            InputKey.VOL_ADD, InputKey.VOL_DES -> muted = false
            else -> Unit
        }
    }

    fun reset() {
        muted = false
    }
}

/** Posts the car's overlays: safety alerts, warnings, climate and volume feedback (docs/CONTRACTS.md section 5). */
internal class CarOverlayProducer(private val graph: AppServices) {

    fun start(scope: CoroutineScope) {
        val overlays = graph.overlays
        val stock = graph.stockLauncher as? StockControl

        scope.launch {
            combine(graph.carData.state, graph.driving.state, CarRules::safetyAlert)
                .distinctUntilChanged()
                .collect { alert ->
                    if (alert == null) {
                        overlays.resolve(OverlayEvent.SafetyAlert.KEY)
                    } else {
                        overlays.post(alert)
                        stock?.wakeScreen() // A safety alert must be seen, even if the driver switched the screen off.
                    }
                }
        }

        scope.launch {
            graph.carData.state.map(CarRules::lowTyre).distinctUntilChanged().collect { warning ->
                if (warning == null) overlays.resolve(OverlayEvent.Warning.keyFor(CarRules.TYRE_ID)) else overlays.post(warning)
            }
        }

        scope.launch {
            var rpmReported = false
            graph.carData.state
                .map { car ->
                    if ((car.rpm ?: 0) > 0) rpmReported = true
                    CarRules.lightsOnParked(car, rpmReported)
                }
                .distinctUntilChanged()
                .collectLatest { kind ->
                    val key = OverlayEvent.Warning.keyFor(CarRules.LIGHTS_ID)
                    val warning = CarRules.lightsWarning(kind)
                    if (warning == null) {
                        overlays.resolve(key)
                        return@collectLatest
                    }
                    if (kind == CarRules.LightsOn.ENGINE_OFF) delay(CarRules.LIGHTS_ON_PARKED_MS)
                    overlays.post(warning)
                }
        }

        // Climate card when the panel is used (B7): a change of anything the driver sets, after the first report.
        // In AUTO the system steps the fan by itself; that alone never pops the card. A climate restored from storage after
        // a restart (ClimateStore) is the first value and is dropped too: only the car reporting a change pops it.
        scope.launch {
            graph.carData.state.map { it.climate }.filterNotNull()
                .distinctUntilChanged { a, b -> CarRules.climateControls(a) == CarRules.climateControls(b) }
                .drop(1)
                .collect { overlays.post(OverlayEvent.ClimateFeedback(it)) }
        }

        // Incoming call while the screen is off: the stock BT service doesn't wake a screen we switched off.
        scope.launch {
            graph.calls.state.map { it.isActive }.distinctUntilChanged().filter { it }.collect { stock?.wakeScreen() }
        }

        // The stock launcher changes the volume; we only show it. Read it back once the change has landed.
        val mute = MuteTracker()
        scope.launch {
            graph.stockEvents.events.collect { if (it is StockEvent.Wake || it is StockEvent.Standby) mute.reset() }
        }
        scope.launch {
            val audio = graph.env.context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            graph.input.events
                .filter { it.key == InputKey.VOL_ADD || it.key == InputKey.VOL_DES || it.key == InputKey.MUTE }
                .filter { it.btnState == ButtonState.DOWN || it.btnState == ButtonState.UP }
                .collectLatest { event ->
                    mute.onKey(event)
                    delay(VOLUME_SETTLE_MS)
                    val stream = AudioManager.STREAM_MUSIC
                    overlays.post(
                        OverlayEvent.VolumeFeedback(
                            level = audio?.getStreamVolume(stream) ?: 0,
                            max = (audio?.getStreamMaxVolume(stream) ?: 1).coerceAtLeast(1),
                            muted = mute.muted || audio?.isStreamMute(stream) == true,
                        ),
                    )
                }
        }
    }

    private companion object {
        const val VOLUME_SETTLE_MS = 150L
    }
}
