package app.clahome.car

import android.content.Context
import android.media.AudioManager
import app.clahome.core.AppServices
import app.clahome.core.ButtonState
import app.clahome.core.CarState
import app.clahome.core.DrivingState
import app.clahome.core.InputKey
import app.clahome.core.OverlayEvent
import app.clahome.core.SafetyIssue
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

    /** Lights on with the engine off and the handbrake on for this long → amber warning. */
    const val LIGHTS_ON_PARKED_MS = 120_000L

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

    /** The safety banner shows only while moving. */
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

    /** Engine off is what the CAN box reports as RPM 0x3FFF (decoded to null). */
    fun lightsOnParked(car: CarState): Boolean =
        car.hasData && car.lights.low && car.handbrake && car.rpm == null && (car.speedKmh ?: 0) == 0

    const val TYRE_ID = "tyre"
    const val LIGHTS_ID = "lights"
}

/** Posts the car's overlays: safety alerts, warnings, climate and volume feedback (docs/CONTRACTS.md section 5). */
internal class CarOverlayProducer(private val graph: AppServices) {

    fun start(scope: CoroutineScope) {
        val overlays = graph.overlays

        scope.launch {
            combine(graph.carData.state, graph.driving.state, CarRules::safetyAlert)
                .distinctUntilChanged()
                .collect { alert ->
                    if (alert == null) overlays.resolve(OverlayEvent.SafetyAlert.KEY) else overlays.post(alert)
                }
        }

        scope.launch {
            graph.carData.state.map(CarRules::lowTyre).distinctUntilChanged().collect { warning ->
                if (warning == null) overlays.resolve(OverlayEvent.Warning.keyFor(CarRules.TYRE_ID)) else overlays.post(warning)
            }
        }

        scope.launch {
            graph.carData.state.map(CarRules::lightsOnParked).distinctUntilChanged().collectLatest { on ->
                val key = OverlayEvent.Warning.keyFor(CarRules.LIGHTS_ID)
                if (!on) {
                    overlays.resolve(key)
                    return@collectLatest
                }
                delay(CarRules.LIGHTS_ON_PARKED_MS)
                overlays.post(OverlayEvent.Warning(CarRules.LIGHTS_ID, WarningKind.LIGHTS_ON_PARKED, "Lights are on", "The engine is off"))
            }
        }

        // Climate card on every change after the first report.
        scope.launch {
            graph.carData.state.map { it.climate }.filterNotNull().distinctUntilChanged().drop(1).collect {
                overlays.post(OverlayEvent.ClimateFeedback(it))
            }
        }

        // The stock launcher changes the volume; we only show it. Read it back once the change has landed.
        scope.launch {
            val audio = graph.env.context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@launch
            graph.input.events
                .filter { it.key == InputKey.VOL_ADD || it.key == InputKey.VOL_DES || it.key == InputKey.MUTE }
                .filter { it.btnState == ButtonState.DOWN || it.btnState == ButtonState.UP }
                .collectLatest {
                    delay(VOLUME_SETTLE_MS)
                    val stream = AudioManager.STREAM_MUSIC
                    overlays.post(
                        OverlayEvent.VolumeFeedback(
                            level = audio.getStreamVolume(stream),
                            max = audio.getStreamMaxVolume(stream).coerceAtLeast(1),
                            muted = audio.isStreamMute(stream),
                        ),
                    )
                }
        }
    }

    private companion object {
        const val VOLUME_SETTLE_MS = 150L
    }
}
