package app.clahome.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CameraView
import app.clahome.core.CarState
import app.clahome.core.Gear
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.Tpms
import app.clahome.ui.Attention
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.STALE_ALPHA
import app.clahome.ui.climateValue
import app.clahome.ui.components.CarOutline
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.ControlButton
import app.clahome.ui.components.Figures
import app.clahome.ui.components.NextTurnChip
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.home.attentionColor
import app.clahome.ui.statusLines
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bigStyle
import app.clahome.ui.theme.bodyStyle
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.titleStyle
import java.util.Locale

internal class CarActions(val openCamera: (CameraView) -> Unit, val openOriginal: () -> Unit)

private const val LEFT_W = 720
private val RIGHT_X = Tokens.CONTENT_X + LEFT_W + Tokens.GAP
private val RIGHT_W = Tokens.SCREEN_W - Tokens.PAD - RIGHT_X
private const val HALF_H = 324

/** The four camera views offered next to the big Cameras button, in on-screen order. */
internal val CAMERA_VIEWS = listOf(CameraView.FRONT, CameraView.LEFT, CameraView.RIGHT, CameraView.REAR)

internal fun cameraLabel(v: CameraView) = when (v) {
    CameraView.DEFAULT -> "Cameras"
    CameraView.FRONT -> "Front"
    CameraView.LEFT -> "Left"
    CameraView.RIGHT -> "Right"
    CameraView.REAR -> "Rear"
}

/**
 * Car page (DESIGN "Car page"): the car from above with doors, boot, bonnet and parking sensors; what is open
 * or needs attention; the camera views and the car's original screen; the trip and status cards.
 * Knob order: the four camera views, then Cameras and Original screen.
 */
@Composable
internal fun CarPage(car: CarState, warnings: List<OverlayEvent.Warning>, nextTurn: NextTurn?, a: CarActions) {
    val focus = LocalKnobFocus.current
    val actions = CAMERA_VIEWS.map { v -> { a.openCamera(v) } } + listOf({ a.openCamera(CameraView.DEFAULT) }, a.openOriginal)
    BindKnobFocus(actions.size) { actions[it]() }

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(LEFT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f)) {
                    Column(Modifier.width(220.px).fillMaxSize()) {
                        BasicText("CLA 180", style = titleStyle())
                        // The car with room around it for open doors and the parking-sensor arcs.
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CarOutline(car.doors, 172.px, 360.px, radar = car.radar)
                        }
                    }
                    Spacer(Modifier.width(24.px))
                    Column(Modifier.weight(1f)) {
                        if (nextTurn != null) {
                            NextTurnChip(nextTurn, Modifier.fillMaxWidth(), maxWidth = 412)
                            Spacer(Modifier.height(20.px))
                        }
                        statusLines(car, warnings).forEach { line ->
                            Row(Modifier.padding(vertical = 6.px), verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (line.attention == Attention.OK) Icons.Check else Icons.Alert, 30, attentionColor(line.attention))
                                Spacer(Modifier.width(14.px))
                                BasicText(
                                    line.text,
                                    style = bodyStyle(color = if (line.attention == Attention.NONE) Tokens.Sub else LocalInk.current.primary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        val t = car.tpms
                        if (car.tpmsSupported && t != null) {
                            // Shown only if TPMS ever reports real values (B4). Four separate wheel readings, in bar.
                            Spacer(Modifier.height(12.px))
                            Row(horizontalArrangement = Arrangement.spacedBy(20.px)) {
                                tyreReadings(t).forEach { (wheel, bar) ->
                                    Row {
                                        BasicText(wheel, style = secondaryStyle(), modifier = Modifier.alignByBaseline())
                                        Spacer(Modifier.width(6.px))
                                        Figures(bar, bodyStyle(bold = true), Modifier.alignByBaseline())
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        BasicText("Camera views", style = secondaryStyle())
                        Spacer(Modifier.height(12.px))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.px)) {
                            CAMERA_VIEWS.forEachIndexed { i, v -> SmallButton(cameraLabel(v), focus.isFocused(i)) { a.openCamera(v) } }
                        }
                    }
                }
                Spacer(Modifier.height(24.px))
                Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
                    BigButton("Cameras", Icons.Camera, Modifier.weight(1f), focus.isFocused(CAMERA_VIEWS.size)) { a.openCamera(CameraView.DEFAULT) }
                    BigButton("Original screen", Icons.Monitor, Modifier.weight(1f), focus.isFocused(CAMERA_VIEWS.size + 1), a.openOriginal)
                }
            }
        }
        // Stale values (E6) stay readable but dimmed; the status lines say why. (alpha clips to its bounds, so it
        // goes after the offset and size.)
        val live = if (car.stale) Modifier.alpha(STALE_ALPHA) else Modifier
        TripCard(car, Modifier.offset(RIGHT_X.px, Tokens.PAD.px).size(RIGHT_W.px, HALF_H.px).then(live))
        StatusCard(car, Modifier.offset(RIGHT_X.px, (Tokens.PAD + HALF_H + Tokens.GAP).px).size(RIGHT_W.px, HALF_H.px).then(live))
    }
}

@Composable
private fun BigButton(label: String, icon: ImageVector, modifier: Modifier, focused: Boolean, onClick: () -> Unit) {
    ControlButton(label, modifier, icon = icon, height = 84, focused = focused, onClick = onClick)
}

@Composable
private fun SmallButton(label: String, focused: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .focusRing(focused, Radius.CONTROL)
            .size(92.px, 80.px)
            .background(Tokens.Button, RoundedCornerShape(Radius.CONTROL.px))
            .tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = bodyStyle(bold = true), maxLines = 1)
    }
}

/**
 * The four wheels' pressures as ("FL", "2.4") pairs in bar, from the CAN box's raw units (260 = 2.6 bar). B4: only
 * shown when TPMS is really fitted.
 */
internal fun tyreReadings(t: Tpms): List<Pair<String, String>> = listOf(
    "FL" to t.frontLeft,
    "FR" to t.frontRight,
    "RL" to t.rearLeft,
    "RR" to t.rearRight,
).map { (wheel, raw) -> wheel to String.format(Locale.UK, "%.1f", raw / 100f) }

/**
 * Trip card cells: label, value (null = not reported, shown as "—"), unit. B6. Average fuel only appears once a CAN
 * box reports it: this car's never does (docs/car-data.md), and a permanent "—" says nothing.
 */
internal fun tripCells(car: CarState): List<Triple<String, String?, String>> = listOfNotNull(
    Triple("Range", car.rangeKm?.takeIf { it > 0 }?.toString(), "km"),
    car.fuelL100?.let { Triple("Average fuel", String.format(Locale.UK, "%.1f", it), "L/100 km") },
    Triple("Average speed", car.avgSpeedKmh?.toString(), "km/h"),
    Triple("Odometer", Format.number(car.odometerKm), "km"),
    Triple("Outside", car.outsideTempC?.let { String.format(Locale.UK, "%.1f", it) }, "°C"),
    Triple("Trip time", Format.hoursMinutes(car.tripTimeMin), "h:mm"),
)

@Composable
private fun TripCard(car: CarState, modifier: Modifier) {
    val cells = tripCells(car)
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            cells.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { (label, value, unit) ->
                        // Read like the cluster: a big bright number with its small grey unit on the same baseline.
                        Column(Modifier.weight(1f)) {
                            BasicText(label, style = secondaryStyle(), maxLines = 1)
                            Spacer(Modifier.height(4.px))
                            Row {
                                Figures(value ?: "—", bigStyle(), Modifier.alignByBaseline())
                                if (value != null) {
                                    Spacer(Modifier.width(8.px))
                                    BasicText(unit, style = secondaryStyle(), modifier = Modifier.alignByBaseline(), maxLines = 1)
                                }
                            }
                        }
                    }
                    // A short last row keeps the three-column grid.
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** One flat, read-only row of the status card (A10: tiles don't look like buttons). */
internal class StatusRow(val label: String, val value: String, val icon: ImageVector, val alert: Boolean = false)

/**
 * Status card rows (B5, B7). Rows the car doesn't report are hidden: ESP and Sport only with CAN 0x37,
 * Gear only when it is known (this car's CAN box only ever reports R), Climate only once the climate frame
 * has been seen.
 */
internal fun statusRows(car: CarState): List<StatusRow> = buildList {
    if (!car.hasData) return@buildList
    add(StatusRow("Seatbelt", if (car.seatbeltWarning) "Unfastened" else "Fastened", Icons.User, alert = car.seatbeltWarning))
    add(StatusRow("Handbrake", if (car.handbrake) "On" else "Off", Icons.Parking))
    val lights = when {
        car.lights.high -> "High beam"
        car.lights.low -> "Low beam"
        car.lights.fog -> "Fog"
        car.lights.hazard -> "Hazards"
        else -> "Off"
    }
    add(StatusRow("Lights", lights, Icons.Bulb))
    car.climate?.let { add(StatusRow("Climate", climateValue(it), Icons.Fan)) }
    car.espOff?.let { add(StatusRow("ESP", if (it) "Off" else "On", Icons.Shield, alert = it)) }
    if (car.gear != Gear.UNKNOWN) add(StatusRow("Gear", car.gear.name, Icons.Gear))
    car.sport?.let { add(StatusRow("Sport", if (it) "On" else "Off", Icons.Gauge)) }
}

@Composable
private fun StatusCard(car: CarState, modifier: Modifier) {
    val ink = LocalInk.current
    val rows = statusRows(car)
    ClaCard(modifier) {
        if (rows.isEmpty()) {
            BasicText("Waiting for car data", style = bodyStyle(color = Tokens.Sub))
            return@ClaCard
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
            rows.chunked(3).forEach { chunk ->
                Row(Modifier.fillMaxWidth()) {
                    chunk.forEach { r ->
                        // Flat and read-only (A10): a bare icon, no tile behind it, so nothing here looks pressable.
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(40.px), contentAlignment = Alignment.Center) {
                                Icon(r.icon, 32, if (r.alert) Tokens.Warning else ink.silver)
                            }
                            Spacer(Modifier.width(16.px))
                            Column {
                                BasicText(r.label, style = secondaryStyle(), maxLines = 1)
                                Spacer(Modifier.height(2.px))
                                BasicText(r.value, style = titleStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    repeat(3 - chunk.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
