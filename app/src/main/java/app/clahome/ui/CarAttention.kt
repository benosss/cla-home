package app.clahome.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.OverlayEvent
import app.clahome.core.OverlayQueueState
import app.clahome.core.Radar
import app.clahome.core.WarningKind
import app.clahome.ui.components.RADAR_NONE
import app.clahome.ui.components.anyObstacle
import app.clahome.ui.components.frontLevels
import app.clahome.ui.components.rearLevels
import app.clahome.ui.home.attentionColor
import app.clahome.ui.motion.LocalMotion

/** How urgently the car needs attention; drives the Home car card's border and pill (REQUIREMENTS A6, G1). */
enum class Attention { NONE, OK, WARNING, CRITICAL }

/** The car card's status pill and the attention level of the card itself. */
@Immutable
data class CarStatus(val text: String, val attention: Attention)

/**
 * Warnings the car card must keep showing: every [OverlayEvent.Warning] that is on screen, queued, or
 * dismissed by the user but not yet resolved by its producer (G1.4: "the car card stays amber afterwards").
 *
 * The queue forgets a dismissed event's content and keeps only its key, so this folds over the queue's
 * states and remembers the last event seen per key. Pure; used with `scan` on [app.clahome.core.OverlayQueue.state].
 */
internal fun foldWarnings(previous: Map<String, OverlayEvent.Warning>, state: OverlayQueueState): Map<String, OverlayEvent.Warning> {
    val live = buildMap {
        (listOfNotNull(state.visible) + state.waiting).forEach { if (it is OverlayEvent.Warning) put(it.key, it) }
    }
    val dismissed = state.dismissed.mapNotNull { key ->
        if (key in live) null else key to (previous[key] ?: OverlayEvent.Warning(key.removePrefix("warning:"), WarningKind.OTHER, "Check the car"))
    }
    return if (dismissed.isEmpty()) live else live + dismissed
}

/** Pill text for a warning on the car card. */
internal fun warningShort(w: OverlayEvent.Warning): String = when (w.kind) {
    WarningKind.LOW_TYRE -> "Low tyre"
    WarningKind.LIGHTS_ON_PARKED -> "Lights on"
    WarningKind.OTHER -> w.title
}

/**
 * Car card pill: red when a door, the boot or the bonnet is open; amber for a low tyre (only when TPMS is
 * really fitted, B4) or any active or dismissed warning; green "All closed" otherwise; grey until the
 * first CAN frame (never claim "All closed" without data), and grey "No signal" once the car data has gone
 * stale (E6: the values on the card are then the last ones seen, and are dimmed).
 */
internal fun carStatus(car: CarState, warnings: Collection<OverlayEvent.Warning> = emptyList()): CarStatus {
    if (!car.hasData) return CarStatus("No data", Attention.NONE)
    if (car.stale) return CarStatus("No signal", Attention.NONE)
    val d = car.doors
    val open = listOfNotNull(
        PartNames.DRIVER_DOOR.takeIf { d.frontRight },
        PartNames.PASSENGER_DOOR.takeIf { d.frontLeft },
        PartNames.REAR_LEFT_DOOR.takeIf { d.rearLeft },
        PartNames.REAR_RIGHT_DOOR.takeIf { d.rearRight },
        PartNames.BOOT.takeIf { d.boot },
        PartNames.BONNET.takeIf { d.bonnet },
    )
    if (open.size == 1) return CarStatus("${open[0]} open", Attention.CRITICAL)
    if (open.size > 1) return CarStatus("${open.size} open", Attention.CRITICAL)
    if (lowTyre(car)) return CarStatus("Low tyre", Attention.WARNING)
    warnings.firstOrNull()?.let { return CarStatus(warningShort(it), Attention.WARNING) }
    return CarStatus("All closed", Attention.OK)
}

/** A real (supported) TPMS reading below 2.0 bar on any wheel. */
internal fun lowTyre(car: CarState): Boolean {
    val t = car.tpms ?: return false
    return car.tpmsSupported && listOf(t.frontLeft, t.frontRight, t.rearLeft, t.rearRight).any { it in 1 until 200 }
}

/**
 * [attention]'s status colour (ok green, amber, red, grey), changing over 300 ms when the level changes (docs/MOTION.md
 * "Colour": status colours, the car card turning amber or red). Read `.value` in a draw lambda so the crossfade never
 * recomposes; tests snap it.
 */
@Composable
internal fun animatedAttentionColor(attention: Attention): State<Color> = animatedStatusColor(attentionColor(attention))

/** Any status colour (an icon turning amber, a value greying) crossfading to [target] over 300 ms. */
@Composable
internal fun animatedStatusColor(target: Color): State<Color> =
    animateColorAsState(target, LocalMotion.current.statusColorSpec(), label = "status-colour")

/** Opacity of car values that are no longer live (E6). */
internal const val STALE_ALPHA = 0.45f

/** Climate as one short value: "Off" when the system is off (the temperatures are then only set points, B7). */
internal fun climateValue(c: Climate): String {
    if (!c.on) return "Off"
    val temps = if (c.leftC == c.rightC) Format.temp(c.leftC) else "${Format.temp(c.leftC)} · ${Format.temp(c.rightC)}"
    return if (c.auto) "$temps Auto" else "$temps"
}

/**
 * What the open parts are called everywhere (the Home car card, the Car page, the safety alert), right-hand drive: the
 * driver's door is front right, the passenger's front left (REQUIREMENTS B3).
 */
internal object PartNames {
    const val DRIVER_DOOR = "Driver door"
    const val PASSENGER_DOOR = "Passenger door"
    const val REAR_LEFT_DOOR = "Rear left door"
    const val REAR_RIGHT_DOOR = "Rear right door"
    const val BOOT = "Boot"
    const val BONNET = "Bonnet"
}

/** One status line on the Car page: what is open or needs attention. */
@Immutable
internal data class StatusLine(val text: String, val attention: Attention)

internal fun statusLines(car: CarState, warnings: Collection<OverlayEvent.Warning> = emptyList()): List<StatusLine> {
    if (!car.hasData) return listOf(StatusLine("Waiting for car data", Attention.NONE))
    // E6: stale data is shown as stale, never as live "closed" (the doors may have changed since).
    if (car.stale) return listOf(StatusLine("No signal from the car", Attention.NONE), StatusLine("Showing the last values", Attention.NONE))
    val d = car.doors
    val critical = buildList {
        if (d.frontRight) add(StatusLine("${PartNames.DRIVER_DOOR} open", Attention.CRITICAL))
        if (d.frontLeft) add(StatusLine("${PartNames.PASSENGER_DOOR} open", Attention.CRITICAL))
        if (d.rearLeft) add(StatusLine("${PartNames.REAR_LEFT_DOOR} open", Attention.CRITICAL))
        if (d.rearRight) add(StatusLine("${PartNames.REAR_RIGHT_DOOR} open", Attention.CRITICAL))
        if (d.boot) add(StatusLine("${PartNames.BOOT} open", Attention.CRITICAL))
        if (d.bonnet) add(StatusLine("${PartNames.BONNET} open", Attention.CRITICAL))
    }
    val amber = buildList {
        if (car.seatbeltWarning) add(StatusLine("Seatbelt not fastened", Attention.WARNING))
        car.radar?.takeIf { it.anyObstacle() }?.let { add(StatusLine(radarText(it), radarAttention(it))) }
        if (lowTyre(car)) add(StatusLine("Low tyre pressure", Attention.WARNING))
        warnings.filter { it.kind != WarningKind.LOW_TYRE || !lowTyre(car) }.forEach { add(StatusLine(it.title, Attention.WARNING)) }
    }
    val closed = if (critical.isEmpty()) listOf(StatusLine("Doors, boot and bonnet closed", Attention.OK)) else emptyList()
    return critical + closed + amber
}

/** The obstacle line in the same colour as its closest arc (CarOutline.radarColor): red at 0-2, amber otherwise. */
internal fun radarAttention(r: Radar): Attention {
    val closest = (r.frontLevels() + r.rearLevels()).minOrNull() ?: return Attention.NONE
    return if (closest <= 2) Attention.CRITICAL else Attention.WARNING
}

private fun radarText(r: Radar): String {
    val front = r.frontLevels().any { it < RADAR_NONE }
    val rear = r.rearLevels().any { it < RADAR_NONE }
    return when {
        front && rear -> "Obstacles ahead and behind"
        front -> "Obstacle ahead"
        else -> "Obstacle behind"
    }
}
