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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import app.clahome.core.CameraView
import app.clahome.core.CarState
import app.clahome.core.Gear
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.CarOutline
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import java.util.Locale

internal class CarActions(val openCamera: (CameraView) -> Unit, val openOriginal: () -> Unit)

private const val LEFT_W = 720
private val RIGHT_X = Tokens.CONTENT_X + LEFT_W + Tokens.GAP
private val RIGHT_W = Tokens.SCREEN_W - Tokens.PAD - RIGHT_X
private const val HALF_H = 324

/** One status line on the Car page: what is open or needs attention. */
internal data class StatusLine(val text: String, val color: Color)

internal fun statusLines(car: CarState): List<StatusLine> {
    if (!car.hasData) return listOf(StatusLine("Waiting for car data", Tokens.Sub))
    val d = car.doors
    val lines = buildList {
        if (d.frontRight) add(StatusLine("Driver's door open", Tokens.Critical))
        if (d.frontLeft) add(StatusLine("Front left door open", Tokens.Critical))
        if (d.rearLeft) add(StatusLine("Rear left door open", Tokens.Critical))
        if (d.rearRight) add(StatusLine("Rear right door open", Tokens.Critical))
        if (d.boot) add(StatusLine("Boot open", Tokens.Critical))
        if (d.bonnet) add(StatusLine("Bonnet open", Tokens.Critical))
        if (car.seatbeltWarning) add(StatusLine("Seatbelt not fastened", Tokens.Warning))
    }
    return if (lines.none { it.color == Tokens.Critical }) listOf(StatusLine("Doors, boot and bonnet closed", Tokens.Ok)) + lines else lines
}

@Composable
internal fun CarPage(car: CarState, a: CarActions) {
    val focus = LocalKnobFocus.current
    val views = listOf(CameraView.FRONT, CameraView.LEFT, CameraView.RIGHT, CameraView.REAR)
    val actions = listOf({ a.openCamera(CameraView.DEFAULT) }, a.openOriginal) + views.map { v -> { a.openCamera(v) } }
    BindKnobFocus(actions.size) { actions[it]() }

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(LEFT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("CLA 180", style = text(30, FontWeight.SemiBold))
                Spacer(Modifier.height(20.px))
                Row(Modifier.weight(1f)) {
                    CarOutline(car.doors, 172.px, 360.px)
                    Spacer(Modifier.width(40.px))
                    Column(Modifier.weight(1f)) {
                        statusLines(car).forEach { line ->
                            Row(Modifier.padding(vertical = 6.px), verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (line.color == Tokens.Ok) Icons.Check else Icons.Alert, 28, line.color)
                                Spacer(Modifier.width(12.px))
                                BasicText(line.text, style = text(24, color = if (line.color == Tokens.Sub) Tokens.Sub else LocalInk.current.primary))
                            }
                        }
                        val t = car.tpms
                        if (car.tpmsSupported && t != null) {
                            Spacer(Modifier.height(16.px))
                            BasicText(
                                String.format(Locale.UK, "Tyres  FL %.1f · FR %.1f · RL %.1f · RR %.1f bar", t.frontLeft / 100f, t.frontRight / 100f, t.rearLeft / 100f, t.rearRight / 100f),
                                style = sub(22),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        BasicText("Camera views", style = sub(22))
                        Spacer(Modifier.height(12.px))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.px)) {
                            views.forEachIndexed { i, v ->
                                SmallButton(v.name.lowercase().replaceFirstChar { it.uppercase() }, focus.isFocused(2 + i)) { a.openCamera(v) }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.px))
                Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
                    BigButton("Cameras", Icons.Camera, Modifier.weight(1f), focus.isFocused(0)) { a.openCamera(CameraView.DEFAULT) }
                    BigButton("Original screen", Icons.Monitor, Modifier.weight(1f), focus.isFocused(1), a.openOriginal)
                }
            }
        }
        TripCard(car, Modifier.offset(RIGHT_X.px, Tokens.PAD.px).size(RIGHT_W.px, HALF_H.px))
        StatusCard(car, Modifier.offset(RIGHT_X.px, (Tokens.PAD + HALF_H + Tokens.GAP).px).size(RIGHT_W.px, HALF_H.px))
    }
}

@Composable
private fun BigButton(label: String, icon: ImageVector, modifier: Modifier, focused: Boolean, onClick: () -> Unit) {
    Row(
        modifier
            .focusRing(focused, 24)
            .height(84.px)
            .background(Tokens.Button, RoundedCornerShape(24.px))
            .tap(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 34, LocalInk.current.silver)
        Spacer(Modifier.width(14.px))
        BasicText(label, style = text(26, FontWeight.SemiBold))
    }
}

@Composable
private fun SmallButton(label: String, focused: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .focusRing(focused, 20)
            .size(96.px, 80.px)
            .background(Tokens.Button, RoundedCornerShape(20.px))
            .tap(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = text(22, FontWeight.SemiBold))
    }
}

@Composable
private fun TripCard(car: CarState, modifier: Modifier) {
    val cells = listOf(
        Triple("Range", car.rangeKm?.toString(), "km"),
        Triple("Average fuel", car.fuelL100?.let { "%.1f".format(it) }, "L/100 km"),
        Triple("Average speed", car.avgSpeedKmh?.toString(), "km/h"),
        Triple("Odometer", Format.number(car.odometerKm), "km"),
        Triple("Outside", car.outsideTempC?.let { "%.1f".format(it) }, "°C"),
        Triple("Trip time", Format.hoursMinutes(car.tripTimeMin), "h:mm"),
    )
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            cells.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { (label, value, unit) ->
                        Column(Modifier.weight(1f)) {
                            BasicText(label, style = sub(22))
                            Spacer(Modifier.height(6.px))
                            Row(verticalAlignment = Alignment.Bottom) {
                                BasicText(value ?: "—", style = text(44, FontWeight.SemiBold))
                                if (value != null) {
                                    Spacer(Modifier.width(8.px))
                                    BasicText(unit, style = sub(20), modifier = Modifier.padding(bottom = 5.px))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private class StatusRow(val label: String, val value: String, val icon: ImageVector, val alert: Boolean = false)

private fun statusRows(car: CarState): List<StatusRow> = buildList {
    if (!car.hasData) return@buildList
    add(StatusRow("Seatbelt", if (car.seatbeltWarning) "Unfastened" else "Fastened", Icons.User, alert = car.seatbeltWarning))
    add(StatusRow("Handbrake", if (car.handbrake) "On" else "Off", Icons.Parking))
    val lights = when {
        car.lights.high -> "High beam"
        car.lights.low -> "Low beam"
        car.lights.fog -> "Fog"
        else -> "Off"
    }
    add(StatusRow("Lights", lights, Icons.Bulb))
    // Hidden when the car doesn't report them.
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
            BasicText("Waiting for car data", style = sub(24))
            return@ClaCard
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
            rows.chunked(3).forEach { chunk ->
                Row(Modifier.fillMaxWidth()) {
                    chunk.forEach { r ->
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(52.px).background(Color(0x14FFFFFF), RoundedCornerShape(16.px)), contentAlignment = Alignment.Center) {
                                Icon(r.icon, 28, if (r.alert) Tokens.Warning else ink.silver)
                            }
                            Spacer(Modifier.width(16.px))
                            Column {
                                BasicText(r.label, style = sub(22))
                                Spacer(Modifier.height(2.px))
                                BasicText(r.value, style = text(28, FontWeight.SemiBold))
                            }
                        }
                    }
                    repeat(3 - chunk.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
