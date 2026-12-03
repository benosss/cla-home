package app.clahome.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.Doors
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleState
import app.clahome.core.QuickToggles
import app.clahome.ui.Attention
import app.clahome.ui.CarStatus
import app.clahome.ui.Format
import app.clahome.ui.PartNames
import app.clahome.ui.STALE_ALPHA
import app.clahome.ui.carStatus
import app.clahome.ui.components.CarOutline
import app.clahome.ui.components.LocalQuickControls
import app.clahome.ui.components.MobileData
import app.clahome.ui.components.Wifi
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.RollingText
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.swapInPlace
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

/*
 * The Home car card, option C (round 3, owner decision 2026-11-22; docs/DESIGN.md "Home"). Normal: the status badge,
 * the climate and three round toggles (Wi-Fi, mobile data, phone Bluetooth). Anything open (a door, the boot or the
 * bonnet): the whole card becomes the car from above with every open part swung open in amber, and says what is open
 * and where. The odometer, trip time and average speed live on the Car page.
 */

/** Something on the car that can be open. Right-hand drive: the DRIVER's door is front right (REQUIREMENTS B3). */
internal enum class CarPart(val title: String, val location: String, val isDoor: Boolean) {
    DRIVER_DOOR(PartNames.DRIVER_DOOR, "Front right", true),
    PASSENGER_DOOR(PartNames.PASSENGER_DOOR, "Front left", true),
    REAR_LEFT_DOOR("Rear door", "Rear left", true),
    REAR_RIGHT_DOOR("Rear door", "Rear right", true),
    BOOT(PartNames.BOOT, "Rear", false),
    BONNET(PartNames.BONNET, "Front", false),
}

/** The open parts, in [CarPart] order (the driver's door first). */
internal fun openParts(d: Doors): List<CarPart> = buildList {
    if (d.frontRight) add(CarPart.DRIVER_DOOR)
    if (d.frontLeft) add(CarPart.PASSENGER_DOOR)
    if (d.rearLeft) add(CarPart.REAR_LEFT_DOOR)
    if (d.rearRight) add(CarPart.REAR_RIGHT_DOOR)
    if (d.boot) add(CarPart.BOOT)
    if (d.bonnet) add(CarPart.BONNET)
}

/**
 * Which of its two faces the car card shows, with everything that face draws: during the swap the outgoing face keeps
 * drawing its own state (never the incoming one's red badge, or a car whose door has already shut).
 */
@Immutable
internal sealed interface CarCardView {
    /** Everything closed, or nothing live to go on: the [status] badge, the climate and the toggles. */
    data class Normal(val status: CarStatus) : CarCardView

    /**
     * Something is open: the outline with [doors] ([parts]) in amber. The right column reads [title] / "open" /
     * [location] ([location] null: the drawing says it better than a list would).
     */
    data class Open(val parts: List<CarPart>, val title: String, val location: String?, val doors: Doors) : CarCardView {
        /** The sentence, for accessibility and tests: "Driver door open", "2 doors open". */
        val text: String get() = "$title open"
    }
}

/**
 * The card's face for [car]. It shows the open car only on live data: before the first frame, or once the data has
 * gone stale (E6, the doors may have changed since), it stays on the normal face, whose badge says so.
 */
internal fun carCardView(car: CarState, status: CarStatus = carStatus(car)): CarCardView {
    if (!car.hasData || car.stale) return CarCardView.Normal(status)
    val parts = openParts(car.doors)
    return if (parts.isEmpty()) CarCardView.Normal(status) else CarCardView.Open(parts, openTitle(parts), openLocation(parts), car.doors)
}

/**
 * The headline (followed by "open"): one part by name ("Driver door"); several as a count, the lids by name first
 * ("2 doors", "Boot and 1 door", "Boot, bonnet and 2 doors", "Boot and bonnet").
 */
internal fun openTitle(parts: List<CarPart>): String {
    require(parts.isNotEmpty())
    if (parts.size == 1) return parts[0].title
    val doors = parts.count { it.isDoor }
    val items = parts.filter { !it.isDoor }.map { it.title } + listOfNotNull(if (doors == 0) null else if (doors == 1) "1 door" else "$doors doors")
    val words = items.mapIndexed { i, s -> if (i == 0) s else s.lowercase() }
    return if (words.size == 1) words[0] else words.dropLast(1).joinToString(", ") + " and " + words.last()
}

/**
 * Where: one part's place ("Front right"); with several, the open doors' places one per line when there are at most
 * two of them ("Front right" / "Rear left"), else nothing (the drawing shows them all). Two doors with a lid ("Boot
 * and 2 doors", a title on two lines) show no places either, so the column fits the card.
 */
internal fun openLocation(parts: List<CarPart>): String? {
    if (parts.size == 1) return parts[0].location
    val doors = parts.filter { it.isDoor }
    val lids = parts.size - doors.size
    return when {
        doors.size == 1 -> doors[0].location
        doors.size == 2 && lids == 0 -> doors.joinToString("\n") { it.location }
        else -> null
    }
}

/**
 * The climate corner: the mode over the driver's (right, RHD) set point, or "Off" (B7); "—" before any report. Labelled
 * "A/C" when there is no mode to show (owner 2026-11-24; the Car page's row keeps "Climate").
 */
@Immutable
internal data class ClimateReadout(val mode: String, val value: String)

internal const val CLIMATE_LABEL = "A/C"

internal fun climateReadout(c: Climate?): ClimateReadout = when {
    c == null -> ClimateReadout(CLIMATE_LABEL, "—")
    !c.on -> ClimateReadout(CLIMATE_LABEL, "Off")
    else -> ClimateReadout(if (c.auto) "Auto" else "Manual", Format.temp(c.rightC) ?: "—")
}

/** The three toggles' labels (22 px under each circle). */
internal fun toggleLabel(kind: QuickToggleKind): String = when (kind) {
    QuickToggleKind.WIFI -> "Wi-Fi"
    QuickToggleKind.MOBILE_DATA -> "Data"
    QuickToggleKind.PHONE_BLUETOOTH -> "Bluetooth"
}

/**
 * How a toggle reads. [lit]: on (a white disc with a dark icon and a white label) or off (a faint disc with a grey
 * ring, grey icon and label). [alpha]: 1, 0.7 while it switches, [DISABLED_ALPHA] when it can't be used (no SIM,
 * airplane mode, the phone screen while moving...). [tappable]: a tap switches it or opens its stock screen.
 */
@Immutable
internal data class ToggleLook(val lit: Boolean, val alpha: Float, val tappable: Boolean)

internal fun toggleLook(s: QuickToggleState): ToggleLook = ToggleLook(
    lit = s.on == true && s.enabled,
    alpha = when {
        !s.enabled -> DISABLED_ALPHA
        s.busy -> BUSY_ALPHA
        else -> 1f
    },
    tappable = s.enabled && !s.busy,
)

private const val DISABLED_ALPHA = 0.4f
private const val BUSY_ALPHA = 0.7f

/** Car card sizes and colours in px (round 3). */
internal object CarCardSpec {
    const val PAD_V = 28
    const val PAD_H = 28
    const val TOP_ROW_H = 112
    const val BADGE = 44
    const val STATUS_TEXT = 26
    const val MODE_TEXT = 22
    const val TEMP_TEXT = 52
    const val TOGGLE = 88
    const val TOGGLE_ICON = 38
    const val TOGGLE_LABEL = 22
    const val TOGGLE_BORDER = 2

    /**
     * The car from above on the open face: about 290 tall with room on both sides for a door swung open. The doors
     * swing out a little less than on the Car page ([DOOR_SWING]), so an open door keeps 12 px or more from the card's
     * amber border on the left and from the text column on the right.
     */
    const val OUTLINE_W = 132
    const val OUTLINE_H = 276
    const val OUTLINE_X = 10
    const val DOOR_SWING = 0.45f
    const val ALERT_ICON = 30
    const val OPEN_TEXT = 26
    const val LOCATION_TEXT = 22

    /** Where the open face's text column starts: past the outline and a door swung out to its right. */
    const val OPEN_COLUMN_X = 184

    const val OnFill = 0.92f
    val OffFill = Color(0x0DFFFFFF) // white 5 %
    val OffBorder = Color(0x29FFFFFF) // white 16 %

    /** The open face's warm fill, rgba(30,22,8,0.92), with a 2 px amber border. */
    val WarmSurface = Color(0xEB1E1608)
}

/**
 * The car card (400 x 360, bottom of the info column). [status] is the badge (green "All closed", amber warnings,
 * grey before data or when stale). Switching faces is a swap in place (docs/MOTION.md); the warm border and fill
 * cross over 300 ms (a status colour), drawn in the draw phase. The climate corner stays put across both faces.
 */
@Composable
internal fun CarCard(car: CarState, status: CarStatus, modifier: Modifier = Modifier) {
    val s = CarCardSpec
    val motion = LocalMotion.current
    val view = carCardView(car, status)
    // Open parts and kept warnings both warm the card (A6: it turns amber when something needs attention).
    val warm = view is CarCardView.Open || status.attention == Attention.WARNING || status.attention == Attention.CRITICAL
    val attention = animateFloatAsState(if (warm) 1f else 0f, motion.statusColorSpec(), label = "car-card-warm")
    // Stale values (E6) stay readable but dimmed, crossing over 300 ms; read in layers, so the fade never recomposes.
    val live = rememberStaleAlpha(car.stale)
    Box(modifier.testTag(CAR_CARD_TAG).carCardSurface(attention).padding(horizontal = s.PAD_H.px, vertical = s.PAD_V.px)) {
        AnimatedContent(
            targetState = view,
            contentKey = { it is CarCardView.Open },
            transitionSpec = { motion.swapInPlace() },
            label = "car-card-face",
            modifier = Modifier.fillMaxSize(),
        ) { face ->
            // Each face draws only its own state (see CarCardView), never the latest one from outside.
            when (face) {
                is CarCardView.Normal -> NormalFace(face.status, live)
                is CarCardView.Open -> OpenFace(face, live)
            }
        }
        val climate = climateReadout(car.climate)
        Column(
            Modifier
                .align(Alignment.TopEnd)
                .height(s.TOP_ROW_H.px)
                .graphicsLayer { alpha = live.value },
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.Center,
        ) {
            BasicText(climate.mode, style = sub(s.MODE_TEXT))
            RollingText(climate.value, style = text(s.TEMP_TEXT, FontWeight.SemiBold, letterSpacing = -1f))
        }
    }
}

/** The car card's test tag (its close-up goldens). */
internal const val CAR_CARD_TAG = "car-card"

/** The card's fill and border: the plain card at [warm] 0, the warm amber face at 1 (2 px amber border). */
private fun Modifier.carCardSurface(warm: State<Float>): Modifier = drawBehind {
    val f = warm.value.coerceIn(0f, 1f)
    val radius = 28f
    drawRoundRect(lerp(Tokens.Card, CarCardSpec.WarmSurface, f), cornerRadius = CornerRadius(radius))
    val w = 1f + f // 1 px plain, 2 px warm
    val inset = w / 2f
    drawRoundRect(
        lerp(Tokens.CardBorder, Tokens.Warning, f),
        topLeft = Offset(inset, inset),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius(radius - inset),
        style = Stroke(w),
    )
}

@Composable
private fun NormalFace(status: CarStatus, live: State<Float>) {
    val s = CarCardSpec
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        Column(
            Modifier.height(s.TOP_ROW_H.px).graphicsLayer { alpha = live.value },
            verticalArrangement = Arrangement.Center,
        ) {
            StatusBadge(status.attention)
            Spacer(Modifier.height(12.px))
            BasicText(status.text, style = text(s.STATUS_TEXT, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Toggles()
    }
}

/** The 44 px round badge: a green check when all is closed, an amber alert for a warning, grey without live data. */
@Composable
private fun StatusBadge(attention: Attention) {
    val color = attentionColor(attention)
    Box(
        Modifier.size(CarCardSpec.BADGE.px).background(color.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(badgeIcon(attention), 26, color)
    }
}

internal fun badgeIcon(a: Attention): ImageVector = when (a) {
    Attention.OK -> Icons.Check
    Attention.WARNING, Attention.CRITICAL -> Icons.Alert
    Attention.NONE -> Icons.Info
}

/**
 * Wi-Fi, mobile data and the phone's Bluetooth, each a round toggle showing the system's real state. They act through
 * the quick controls ([LocalQuickControls]); without them (previews) they show as unavailable. The phone's Bluetooth
 * opens the stock phone screen (the stock launcher owns that radio), and follows that screen's lockout (A12).
 */
@Composable
private fun Toggles() {
    val toggles = LocalQuickControls.current?.toggles ?: QuickToggles.None
    val state by toggles.state.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        ToggleItem(state.wifi, Wifi) { toggles.toggle(QuickToggleKind.WIFI) }
        ToggleItem(state.mobileData, MobileData) { toggles.toggle(QuickToggleKind.MOBILE_DATA) }
        ToggleItem(state.phoneBluetooth, Icons.Bluetooth) { toggles.toggle(QuickToggleKind.PHONE_BLUETOOTH) }
    }
}

/**
 * One round toggle: an 88 px disc and its label. On and off cross over on the snappy token (a small toggle,
 * docs/MOTION.md), all in the draw phase: the disc's fill and ring, the two icons' alphas and the label's colour.
 */
@Composable
private fun ToggleItem(s: QuickToggleState, icon: ImageVector, onClick: () -> Unit) {
    val ink = LocalInk.current
    val spec = CarCardSpec
    val look = toggleLook(s)
    val label = toggleLabel(s.kind)
    val motion = LocalMotion.current
    val lit = animateFloatAsState(if (look.lit) 1f else 0f, motion.move(Springs.Snappy, Thresholds.PROGRESS), label = "toggle-$label")
    val onFill = ink.primary.copy(alpha = spec.OnFill)
    val onLabel = ink.primary
    Column(
        Modifier
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = s.detail
            }
            .tap(enabled = look.tappable, onClick = onClick)
            .graphicsLayer { alpha = look.alpha },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(spec.TOGGLE.px)
                .drawBehind {
                    val f = lit.value.coerceIn(0f, 1f)
                    drawCircle(lerp(spec.OffFill, onFill, f))
                    val ring = spec.TOGGLE_BORDER.toFloat()
                    if (f < 1f) drawCircle(spec.OffBorder.copy(alpha = spec.OffBorder.alpha * (1f - f)), radius = size.minDimension / 2f - ring / 2f, style = Stroke(ring))
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, spec.TOGGLE_ICON, Tokens.Sub, Modifier.graphicsLayer { alpha = 1f - lit.value.coerceIn(0f, 1f) })
            Icon(icon, spec.TOGGLE_ICON, Tokens.OnMetal, Modifier.graphicsLayer { alpha = lit.value.coerceIn(0f, 1f) })
        }
        Spacer(Modifier.height(8.px))
        BasicText(
            label,
            style = sub(spec.TOGGLE_LABEL),
            maxLines = 1,
            color = { lerp(Tokens.Sub, onLabel, lit.value.coerceIn(0f, 1f)) },
        )
    }
}

/**
 * The open face: the car from above, every open part swung open in amber, and on the right (under the climate) an
 * alert icon, what is open, and where.
 */
@Composable
private fun OpenFace(face: CarCardView.Open, live: State<Float>) {
    val s = CarCardSpec
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = live.value }
            .semantics(mergeDescendants = true) { contentDescription = face.text + (face.location?.let { ", " + it.replace('\n', ' ') } ?: "") },
    ) {
        CarOutline(
            face.doors,
            s.OUTLINE_W.px,
            s.OUTLINE_H.px,
            Modifier.align(Alignment.CenterStart).offset(x = s.OUTLINE_X.px),
            openColor = Tokens.Warning,
            doorSwing = s.DOOR_SWING,
        )
        // Under the climate corner: the column's tallest case (a 2-line title, "open" and 2 places) fits the 192 px
        // between the top row and the card's padding.
        Column(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = s.OPEN_COLUMN_X.px, top = s.TOP_ROW_H.px)
                .fillMaxWidth(),
        ) {
            Icon(Icons.Alert, s.ALERT_ICON, Tokens.Warning)
            Spacer(Modifier.height(8.px))
            BasicText(
                face.title,
                style = text(s.OPEN_TEXT, FontWeight.SemiBold, color = Tokens.Warning),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText("open", style = text(s.OPEN_TEXT, FontWeight.SemiBold, color = Tokens.Warning))
            face.location?.let {
                Spacer(Modifier.height(6.px))
                BasicText(it, style = sub(s.LOCATION_TEXT).copy(textAlign = TextAlign.Start), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Status colour for an attention level (colour is used only for status, A2). */
internal fun attentionColor(a: Attention): Color = when (a) {
    Attention.CRITICAL -> Tokens.Critical
    Attention.WARNING -> Tokens.Warning
    Attention.OK -> Tokens.Ok
    Attention.NONE -> Tokens.Sub
}

/** The car card's values: 1 live, [STALE_ALPHA] stale, crossing over 300 ms either way. Read it in a layer block. */
@Composable
internal fun rememberStaleAlpha(stale: Boolean): State<Float> =
    animateFloatAsState(if (stale) STALE_ALPHA else 1f, LocalMotion.current.statusColorSpec(), label = "car-stale")
