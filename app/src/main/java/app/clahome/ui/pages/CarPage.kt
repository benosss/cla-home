package app.clahome.ui.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CarState
import app.clahome.core.Gear
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.ui.Attention
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.animatedAttentionColor
import app.clahome.ui.animatedStatusColor
import app.clahome.ui.climateValue
import app.clahome.ui.components.CarOutline
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChipSlot
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.motion.RollingText
import app.clahome.ui.statusLines
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import java.util.Locale

/**
 * What the Car page can open: the car's original Audio 20 screen. This car has no accessible cameras (owner decision
 * 2026-11-21, REQUIREMENTS B2): the page offers no camera views; reverse stays the MCU's hardware layer.
 */
internal class CarActions(val openOriginal: () -> Unit)

private const val LEFT_W = 720
private val RIGHT_X = Tokens.CONTENT_X + LEFT_W + Tokens.GAP
private val RIGHT_W = Tokens.CONTENT_RIGHT - RIGHT_X
private const val HALF_H = 324

/**
 * Car page (DESIGN "Car page"): the car from above with doors, boot, bonnet and parking sensors; what is open
 * or needs attention; the car's original screen; the trip and status cards.
 * Knob order: Original screen (the only action).
 */
@Composable
internal fun CarPage(car: CarState, warnings: List<OverlayEvent.Warning>, nextTurn: NextTurn?, a: CarActions) {
    val focus = LocalKnobFocus.current
    BindKnobFocus(1) { a.openOriginal() }

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(LEFT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f)) {
                    Column(Modifier.width(220.px).fillMaxSize()) {
                        BasicText("CLA 180", style = text(30, FontWeight.SemiBold))
                        // The car with room around it for open doors and the parking-sensor arcs.
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CarOutline(car.doors, 172.px, 360.px, radar = car.radar)
                        }
                    }
                    Spacer(Modifier.width(24.px))
                    // The status list: iOS drag, fling and rubber band (docs/MOTION.md "Lists and grids").
                    Column(Modifier.weight(1f).fillMaxHeight().iosList(rememberScrollState())) {
                        // The chip and the status lines move as one block when a turn starts or ends.
                        NextTurnChipSlot(nextTurn, chipModifier = Modifier.fillMaxWidth(), maxWidth = 412, gap = 20) {
                            Column {
                                statusLines(car, warnings).forEach { line ->
                                    // Keyed by the line, so a line whose level changes (an obstacle getting closer) turns
                                    // amber or red over 300 ms, and a new line arrives in its own colour.
                                    key(line.text) {
                                        Row(Modifier.padding(vertical = 6.px), verticalAlignment = Alignment.CenterVertically) {
                                            TintIcon(if (line.attention == Attention.OK) Icons.Check else Icons.Alert, 28, animatedAttentionColor(line.attention))
                                            Spacer(Modifier.width(12.px))
                                            BasicText(
                                                line.text,
                                                style = text(24, color = if (line.attention == Attention.NONE) Tokens.Sub else LocalInk.current.primary),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                val t = car.tpms
                                if (car.tpmsSupported && t != null) {
                                    Spacer(Modifier.height(12.px))
                                    BasicText(
                                        String.format(Locale.UK, "Tyres  FL %.1f · FR %.1f · RL %.1f · RR %.1f bar", t.frontLeft / 100f, t.frontRight / 100f, t.rearLeft / 100f, t.rearRight / 100f),
                                        style = sub(22),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.px))
                BigButton("Original screen", Icons.Monitor, Modifier.fillMaxWidth(), focus.isFocused(0), a.openOriginal)
            }
        }
        // Stale values (E6) stay readable but dimmed, greying over 300 ms; the status lines say why. (The layer clips
        // to its bounds while faded, so it goes after the offset and size.)
        val live = rememberStaleAlpha(car.stale)
        TripCard(car, Modifier.offset(RIGHT_X.px, Tokens.PAD.px).size(RIGHT_W.px, HALF_H.px).staleLayer(live))
        StatusCard(car, Modifier.offset(RIGHT_X.px, (Tokens.PAD + HALF_H + Tokens.GAP).px).size(RIGHT_W.px, HALF_H.px).staleLayer(live))
    }
}

@Composable
private fun BigButton(label: String, icon: ImageVector, modifier: Modifier, focused: Boolean, onClick: () -> Unit) {
    Row(
        modifier
            .tap(onClick = onClick)
            .focusRing(focused, 24)
            .height(84.px)
            .background(Tokens.Button, RoundedCornerShape(24.px)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 34, LocalInk.current.silver)
        Spacer(Modifier.width(14.px))
        BasicText(label, style = text(26, FontWeight.SemiBold))
    }
}

/**
 * One trip card cell: label, value (null = not reported, shown as "—"), unit, and an optional secondary line that
 * says why a value is missing.
 */
internal data class TripCell(val label: String, val value: String?, val unit: String, val hint: String? = null)

/** A label, a value (null = not reported) and its unit: one stat of the car card or the trip card. */
internal data class CarStat(val label: String, val value: String?, val unit: String)

/**
 * The Home car card's distance slot (B6, owner decision 2026-11-21): this car's CAN box never reports range (0 even
 * with the engine running, docs/car-data.md), so the slot shows the odometer, the stock way (whole km, grouped
 * digits: "70,129 km"). A nonzero range, if one ever arrives, takes the slot back.
 */
internal fun distanceStat(car: CarState): CarStat {
    val range = car.rangeKm?.takeIf { it > 0 }
    return if (range != null) CarStat("Range", range.toString(), "km") else CarStat("Odometer", Format.number(car.odometerKm), "km")
}

/**
 * Why the average speed has no value yet, so it never reads as a bare "—": one short word that fits the Home car
 * card's narrow column. The trip computer needs a minute of trip and 100 m driven (TripComputer.averageKmh); this CAN
 * box reports no average itself. "Parked": not driven yet this trip; "Starting": driving, the first minute. Null when
 * there is a value.
 */
internal fun avgSpeedReason(car: CarState): String? = when {
    car.avgSpeedKmh != null -> null
    !car.hasData -> "No data"
    car.stale -> "No signal"
    (car.speedKmh ?: 0) > 0 -> "Starting"
    else -> "Parked"
}

/** The average speed stat: the value in km/h, or the short reason it has none ([avgSpeedReason], no unit). */
internal fun avgSpeedStat(car: CarState, label: String = "Avg speed"): CarStat =
    car.avgSpeedKmh?.let { CarStat(label, it.toString(), "km/h") } ?: CarStat(label, avgSpeedReason(car), "")

/**
 * A stat that has no value, with the reason in its place (grey: a reason, not a reading). Laid out like the Home car
 * card's stats (22 px label, value line below).
 */
@Composable
internal fun StatReason(label: String, reason: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        BasicText(label, style = sub(22))
        Spacer(Modifier.height(4.px))
        BasicText(
            reason,
            style = text(24, FontWeight.SemiBold, color = Tokens.Sub),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.px),
        )
    }
}

/**
 * Trip card cells (B6). Range and average fuel only appear once a CAN box reports them: this car's never does
 * (docs/car-data.md, owner decision 2026-11-21), and a permanent "—" says nothing. The odometer always shows.
 */
internal fun tripCells(car: CarState): List<TripCell> = listOfNotNull(
    car.rangeKm?.takeIf { it > 0 }?.let { TripCell("Range", it.toString(), "km") },
    TripCell("Odometer", Format.number(car.odometerKm), "km"),
    car.fuelL100?.let { TripCell("Average fuel", String.format(Locale.UK, "%.1f", it), "L/100 km") },
    TripCell("Average speed", car.avgSpeedKmh?.toString(), "km/h", hint = avgSpeedReason(car)),
    TripCell("Outside", car.outsideTempC?.let { String.format(Locale.UK, "%.1f", it) }, "°C"),
    TripCell("Trip time", Format.hoursMinutes(car.tripTimeMin), "h:mm"),
)

@Composable
private fun TripCard(car: CarState, modifier: Modifier) {
    val cells = tripCells(car)
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            cells.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { cell -> key(cell.label) {
                        Column(Modifier.weight(1f)) {
                            BasicText(cell.label, style = sub(22))
                            Spacer(Modifier.height(6.px))
                            Row(verticalAlignment = Alignment.Bottom) {
                                when {
                                    cell.value != null -> {
                                        // Trip values change at most once a second: their changed digits roll
                                        // (docs/MOTION.md "Slow value changes"). Speed is not on this card.
                                        RollingText(cell.value, text(44, FontWeight.SemiBold))
                                        Spacer(Modifier.width(8.px))
                                        BasicText(cell.unit, style = sub(20), modifier = Modifier.padding(bottom = 5.px))
                                    }
                                    // Why there is no value, in place of a bare "—" (grey: a reason, not a reading).
                                    cell.hint != null -> BasicText(
                                        cell.hint,
                                        style = text(30, FontWeight.SemiBold, color = Tokens.Sub),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(bottom = 4.px),
                                    )
                                    else -> BasicText("—", style = text(44, FontWeight.SemiBold))
                                }
                            }
                        }
                    } }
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
            BasicText("Waiting for car data", style = sub(24))
            return@ClaCard
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
            rows.chunked(3).forEach { chunk ->
                Row(Modifier.fillMaxWidth()) {
                    chunk.forEach { r -> key(r.label) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(52.px).background(Color(0x14FFFFFF), RoundedCornerShape(16.px)), contentAlignment = Alignment.Center) {
                                // An alert (seatbelt unfastened, ESP off) turns the icon amber over 300 ms.
                                TintIcon(r.icon, 28, animatedStatusColor(if (r.alert) Tokens.Warning else ink.silver))
                            }
                            Spacer(Modifier.width(16.px))
                            Column {
                                BasicText(r.label, style = sub(22))
                                Spacer(Modifier.height(2.px))
                                BasicText(r.value, style = text(28, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } }
                    repeat(3 - chunk.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
