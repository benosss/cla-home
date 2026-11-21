package app.clahome.ui.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.SafetyIssue
import app.clahome.core.SharedRoute
import app.clahome.ui.Format
import app.clahome.ui.KnobFocus
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class OverlayActions(val answer: () -> Unit, val hangUp: () -> Unit, val dismiss: (String) -> Unit)

/**
 * Overlay geometry (docs/DESIGN.md "Overlays"), in screen px.
 *
 * Alerts (safety, warning, "Route from iPhone") and the climate card are one compact pill at the top, centred in the
 * part of the screen that isn't the map (owner, 2026-11-21: "centered on the screen but not in the way of anything
 * important"): on Home between the left screen padding and the Waze panel, on the other pages across the whole
 * screen. The pill ends above the Home clock's digits, so the time stays readable under an alert, and on Home it
 * never reaches the Waze panel (G3). The call card and the active-call banner are centred in that same map-free part
 * of Home (one slot on every page). The volume pill covers the rail at the right edge (driver's side, B8), so it
 * never touches the map.
 */
internal object OverlayGeometry {
    /** The part of Home without the map: from the left screen padding to one gap before the Waze panel. */
    const val HOME_AREA_LEFT = Tokens.CONTENT_X // 24
    const val HOME_AREA_RIGHT = Tokens.WAZE_X - Tokens.GAP // 1008

    const val BANNER_W = 760
    const val BANNER_H = 80
    const val BANNER_TOP = 16

    /** Top of the Home clock's digits (88 px SemiBold in the info card, measured on the golden: y 104-167). */
    const val HOME_CLOCK_DIGITS_TOP = 104

    /** The answered-call banner spans the map-free part of Home exactly (x 24-1008). */
    const val CALL_BANNER_X = HOME_AREA_LEFT
    const val CALL_BANNER_TOP = Tokens.PAD
    const val CALL_BANNER_W = HOME_AREA_RIGHT - HOME_AREA_LEFT // 984
    const val CALL_BANNER_H = 112

    /** The call card, centred in the map-free part of Home (x 196-836), over the info column and the music card. */
    const val CALL_W = 640
    const val CALL_X = (HOME_AREA_LEFT + HOME_AREA_RIGHT - CALL_W) / 2 // 196
    const val CALL_TOP = 48
    const val DIM_RIGHT = Tokens.WAZE_X // 1032

    /**
     * The volume pill slides in over the rail at the right edge (the driver's side, B8): 104 wide, centred on the
     * 112 px rail (x 1788-1892) and 16 px inside its card at the top and bottom, so it hides every rail item while it
     * shows and never touches the Waze map (G3 needs no exception). It doesn't take touches: the rail stays usable.
     */
    const val VOLUME_W = 104
    const val VOLUME_X = Tokens.RAIL_X + (Tokens.RAIL_W - VOLUME_W) / 2 // 1788
    const val VOLUME_TOP = Tokens.PAD + 16 // 40
    const val VOLUME_BOTTOM_MARGIN = Tokens.PAD + 16
    const val VOLUME_H = Tokens.SCREEN_H - VOLUME_TOP - VOLUME_BOTTOM_MARGIN // 640

    /** Left edge of the alert pill: centred in the map-free part of Home (136), on the screen elsewhere (580). */
    fun bannerX(wazeOnScreen: Boolean): Int =
        if (wazeOnScreen) (HOME_AREA_LEFT + HOME_AREA_RIGHT - BANNER_W) / 2 else (Tokens.SCREEN_W - BANNER_W) / 2
}

/** The safety banner's second line: a pink that follows the night whites (A11), never brighter than them. */
internal fun safetySubline(primary: Color): Color = Color(
    red = primary.red * 0.95f,
    green = primary.green * 0.77f,
    blue = primary.blue * 0.77f,
    alpha = 1f,
)

/**
 * The knob-focusable buttons an overlay offers, in display order (left to right). The call card's Answer is
 * on the right, the driver's side in this right-hand-drive car. An active call is a compact, non-modal banner: the
 * knob stays on the page and the wheel's Hang up ends the call (its banner button is touch only).
 */
internal fun overlayButtons(e: OverlayEvent?): List<OverlayButton> = when (e) {
    is OverlayEvent.Call -> when (e.call) {
        is CallState.Ringing -> listOf(OverlayButton.DECLINE, OverlayButton.ANSWER)
        is CallState.Dialing -> listOf(OverlayButton.HANG_UP)
        else -> emptyList()
    }
    is OverlayEvent.Warning -> listOf(OverlayButton.DISMISS)
    else -> emptyList()
}

/**
 * Where the knob focus starts on an overlay: on Answer for a ringing call, on Hang up while dialing, so the ring is
 * visible at once and the first push acts (a push expecting to answer must never decline). -1 = nothing yet.
 */
internal fun initialOverlayFocus(e: OverlayEvent?): Int {
    val buttons = overlayButtons(e)
    return when (e) {
        is OverlayEvent.Call -> buttons.indexOf(OverlayButton.ANSWER).takeIf { it >= 0 } ?: buttons.indexOf(OverlayButton.HANG_UP)
        else -> -1
    }
}

internal enum class OverlayButton { DECLINE, ANSWER, HANG_UP, DISMISS }

/**
 * What the overlay layer shows on [page]: the queue's one visible overlay, except the call card on the Phone
 * page, which shows the call itself with the same buttons (the card would only cover it).
 */
internal fun overlayFor(event: OverlayEvent?, page: Page): OverlayEvent? =
    if (event is OverlayEvent.Call && page == Page.PHONE) null else event

/** The one visible overlay, plus the brief "Route from iPhone" banner when nothing more important is up. */
@Composable
internal fun OverlayLayer(
    event: OverlayEvent?,
    nowMs: State<Long>,
    a: OverlayActions,
    focus: KnobFocus,
    route: SharedRoute? = null,
    wazeOnScreen: Boolean = true,
) {
    val bannerX = OverlayGeometry.bannerX(wazeOnScreen)
    val motion = LocalMotion.current
    AnimatedContent(
        targetState = event,
        contentKey = { it?.key },
        // Alerts are legible within 150 ms, moving or parked (docs/MOTION.md "Driving rules").
        transitionSpec = { motion.alertFadeThrough() },
        label = "overlay",
        modifier = Modifier.fillMaxSize(),
    ) { e ->
        Box(Modifier.fillMaxSize()) {
            when (e) {
                is OverlayEvent.Call -> if (e.call is CallState.Active) {
                    ActiveCallBanner(e.call, nowMs, a)
                } else {
                    CallCard(e.call, nowMs, a, focus, dimRight = callDimRight(wazeOnScreen))
                }
                is OverlayEvent.SafetyAlert -> SafetyBanner(e, bannerX)
                is OverlayEvent.Warning -> WarningBanner(e, bannerX, focus.isFocused(0)) { a.dismiss(e.key) }
                is OverlayEvent.ClimateFeedback -> ClimateCard(e.climate, bannerX)
                is OverlayEvent.VolumeFeedback -> VolumePill(e)
                null -> Unit
            }
        }
    }
    // Lowest priority ("everything else", G1.6): only while no overlay is up, so it never hides an alert.
    AnimatedVisibility(visible = route != null && event == null, enter = motion.alertFadeIn(), exit = motion.fadeOut()) {
        route?.let { RouteBanner(it, bannerX) }
    }
}

/**
 * Right edge of the call card's dim: on Home it stops at the Waze panel (G3: never dim the map); on the other
 * pages there is no map, so the whole page dims.
 */
internal fun callDimRight(wazeOnScreen: Boolean): Int = if (wazeOnScreen) OverlayGeometry.DIM_RIGHT else Tokens.SCREEN_W

@Composable
private fun CallCard(call: CallState, nowMs: State<Long>, a: OverlayActions, focus: KnobFocus, dimRight: Int) {
    val ink = LocalInk.current
    // Dim (and swallow touches on) everything but the Waze panel. A backdrop: it never scales when pressed.
    Box(Modifier.size(dimRight.px, Tokens.SCREEN_H.px).background(Color(0x80000000)).tap(pressFeedback = false) { })
    val (name, number) = when (call) {
        is CallState.Ringing -> call.name to call.number
        is CallState.Dialing -> call.name to call.number
        is CallState.Active -> call.name to call.number
        CallState.Idle -> return
    }
    Column(
        Modifier
            .offset(OverlayGeometry.CALL_X.px, OverlayGeometry.CALL_TOP.px)
            .width(OverlayGeometry.CALL_W.px)
            .background(Color(0xF718181C), RoundedCornerShape(32.px))
            .border(1.px, Tokens.CardBorder, RoundedCornerShape(32.px))
            .padding(40.px),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(112.px).background(ink.metal, CircleShape), contentAlignment = Alignment.Center) {
            BasicText(Format.initials(name ?: number), style = text(44, FontWeight.Bold, color = Tokens.OnMetal))
        }
        Spacer(Modifier.height(24.px))
        CallLabel(call, nowMs)
        Spacer(Modifier.height(8.px))
        BasicText(name ?: number ?: "Unknown caller", style = text(48, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (name != null && number != null) {
            Spacer(Modifier.height(6.px))
            BasicText(number, style = sub(24))
        }
        Spacer(Modifier.height(36.px))
        Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
            overlayButtons(OverlayEvent.Call(call)).forEachIndexed { i, b ->
                when (b) {
                    OverlayButton.DECLINE -> CallAction("Decline", Tokens.Critical, Icons.Close, Modifier.weight(1f), focus.isFocused(i), a.hangUp)
                    OverlayButton.ANSWER -> CallAction("Answer", Tokens.Answer, Icons.Phone, Modifier.weight(1f), focus.isFocused(i), a.answer)
                    OverlayButton.HANG_UP -> CallAction("Hang up", Tokens.Critical, Icons.Close, Modifier.weight(1f), focus.isFocused(i), a.hangUp)
                    OverlayButton.DISMISS -> Unit
                }
            }
        }
    }
}

/**
 * An answered call (G1/G3): a compact banner across the map-free part of Home, with no dim and no touch swallowing, so the rail,
 * the pages and the music transport stay usable for the whole call. Hang up is a touch target here and on the wheel.
 */
@Composable
private fun ActiveCallBanner(call: CallState.Active, nowMs: State<Long>, a: OverlayActions) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(28.px)
    Row(
        Modifier
            .offset(OverlayGeometry.CALL_BANNER_X.px, OverlayGeometry.CALL_BANNER_TOP.px)
            .size(OverlayGeometry.CALL_BANNER_W.px, OverlayGeometry.CALL_BANNER_H.px)
            .background(Color(0xF718181C), shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(start = 20.px, end = 12.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(72.px).background(ink.metal, CircleShape), contentAlignment = Alignment.Center) {
            BasicText(Format.initials(call.name ?: call.number), style = text(30, FontWeight.Bold, color = Tokens.OnMetal))
        }
        Spacer(Modifier.width(20.px))
        Column(Modifier.weight(1f)) {
            BasicText(call.name ?: call.number ?: "Unknown caller", style = text(34, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            CallLabel(call, nowMs)
        }
        Row(
            Modifier.tap(onClick = a.hangUp).height(88.px).width(220.px).background(Tokens.Critical, RoundedCornerShape(24.px)),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Close, 34, ink.primary)
            Spacer(Modifier.width(12.px))
            BasicText("Hang up", style = text(26, FontWeight.Bold, color = ink.primary))
        }
    }
}

/** "Incoming call · Mobile" / "On call · 1:35": the timer recomposes once a second, not on every tick. */
@Composable
private fun CallLabel(call: CallState, nowMs: State<Long>) {
    val label by remember(call) {
        derivedStateOf {
            when (call) {
                is CallState.Ringing -> "Incoming call · Mobile"
                is CallState.Dialing -> "Calling · Mobile"
                is CallState.Active -> "On call · ${Format.duration(nowMs.value - call.sinceMs)}"
                CallState.Idle -> ""
            }
        }
    }
    BasicText(label, style = sub(22))
}

@Composable
internal fun CallAction(label: String, color: Color, icon: ImageVector, modifier: Modifier, focused: Boolean, onClick: () -> Unit) {
    val ink = LocalInk.current
    Row(
        modifier.tap(onClick = onClick).focusRing(focused, 28).height(110.px).background(color, RoundedCornerShape(28.px)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 40, ink.primary)
        Spacer(Modifier.width(14.px))
        BasicText(label, style = text(30, FontWeight.Bold, color = ink.primary))
    }
}

internal fun issueText(issues: List<SafetyIssue>): String {
    val names = issues.map {
        when (it) {
            SafetyIssue.DOOR_FRONT_LEFT -> "Front left door open"
            SafetyIssue.DOOR_FRONT_RIGHT -> "Driver's door open"
            SafetyIssue.DOOR_REAR_LEFT -> "Rear left door open"
            SafetyIssue.DOOR_REAR_RIGHT -> "Rear right door open"
            SafetyIssue.BOOT -> "Boot open"
            SafetyIssue.BONNET -> "Bonnet open"
            SafetyIssue.SEATBELT -> "Seatbelt not fastened"
            SafetyIssue.HANDBRAKE -> "Handbrake on"
        }
    }
    return if (names.size <= 1) names.firstOrNull().orEmpty() else "${names[0]} + ${names.size - 1} more"
}

/** The pill shape every alert shares: fully rounded ends. */
private val PillShape = RoundedCornerShape(percent = 50)

/** "Title · detail" on one line: the title bold and bright, the detail in the secondary style. Ellipsised at the end. */
@Composable
private fun TitleAndDetail(title: String, detail: String?, titleStyle: TextStyle, detailStyle: TextStyle, modifier: Modifier = Modifier) {
    val line = buildAnnotatedString {
        withStyle(titleStyle.toSpanStyle()) { append(title) }
        if (!detail.isNullOrEmpty()) withStyle(detailStyle.toSpanStyle()) { append("  ·  "); append(detail) }
    }
    BasicText(line, modifier = modifier, style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Dark red pill while moving; stays until fixed, never flashes. */
@Composable
private fun SafetyBanner(e: OverlayEvent.SafetyAlert, x: Int) {
    SafetyBannerBody(e, Modifier.offset(x.px, OverlayGeometry.BANNER_TOP.px))
}

/** The safety pill itself, [OverlayGeometry.BANNER_W] × [OverlayGeometry.BANNER_H] (also drawn outside Home). */
@Composable
internal fun SafetyBannerBody(e: OverlayEvent.SafetyAlert, modifier: Modifier = Modifier) {
    val ink = LocalInk.current
    Row(
        modifier
            .size(OverlayGeometry.BANNER_W.px, OverlayGeometry.BANNER_H.px)
            .clip(PillShape)
            .background(Tokens.CriticalSurface)
            .border(3.px, Tokens.Critical, PillShape)
            .padding(start = 28.px, end = 32.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Alert, 44, Tokens.Critical)
        Spacer(Modifier.width(18.px))
        BasicText(
            issueText(e.issues),
            modifier = Modifier.weight(1f),
            style = text(32, FontWeight.Bold, color = ink.primary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(16.px))
        BasicText("${e.speedKmh} km/h", style = text(26, FontWeight.SemiBold, color = safetySubline(ink.primary)), maxLines = 1)
    }
}

@Composable
private fun WarningBanner(e: OverlayEvent.Warning, x: Int, focused: Boolean, onDismiss: () -> Unit) {
    Row(
        Modifier
            .offset(x.px, OverlayGeometry.BANNER_TOP.px)
            .size(OverlayGeometry.BANNER_W.px, OverlayGeometry.BANNER_H.px)
            .background(Tokens.WarningSurface, PillShape)
            .border(2.px, Tokens.Warning, PillShape)
            .padding(start = 28.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Alert, 40, Tokens.Warning)
        Spacer(Modifier.width(18.px))
        TitleAndDetail(e.title, e.detail, text(30, FontWeight.Bold), sub(24), Modifier.weight(1f))
        // The whole 80 × 80 end of the pill is the dismiss target (A8); the visible button sits inside it.
        Box(Modifier.tap(onClick = onDismiss).size(OverlayGeometry.BANNER_H.px), contentAlignment = Alignment.Center) {
            Box(
                Modifier.focusRing(focused, 28).size(56.px).background(Tokens.Button, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Close, 30, LocalInk.current.silver)
            }
        }
    }
}

internal fun climateLine(c: Climate): String = if (!c.on) "Climate off" else listOf(
    if (c.auto) "AUTO" else "Manual",
    if (c.ac) "A/C on" else "A/C off",
    if (c.recirc) "Recirc on" else "Recirc off",
).joinToString(" · ")

/** 7 fan steps (0 = off) shown as 5 bars. */
internal fun fanBars(fan: Int): Int = ((fan.coerceIn(0, 7) * 5 + 6) / 7).coerceIn(0, 5)

/** Read-only climate pill in the alert slot, hidden 4 s after the last change. */
@Composable
private fun ClimateCard(c: Climate, x: Int) {
    val ink = LocalInk.current
    // With the system off the temperatures are only set points: grey, not live white (B7).
    val tempColor = if (c.on) ink.primary else Tokens.Sub
    Row(
        Modifier
            .offset(x.px, OverlayGeometry.BANNER_TOP.px)
            .size(OverlayGeometry.BANNER_W.px, OverlayGeometry.BANNER_H.px)
            .background(Color(0xF718181C), PillShape)
            .border(1.px, Tokens.CardBorder, PillShape)
            .padding(horizontal = 32.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Fan, 34, ink.silver)
        Spacer(Modifier.width(14.px))
        val lit = fanBars(c.fan)
        Row(horizontalArrangement = Arrangement.spacedBy(6.px), verticalAlignment = Alignment.Bottom) {
            repeat(5) { i ->
                Box(Modifier.size(10.px, (12 + i * 6).px).background(if (i < lit) ink.silver else Color(0x33FFFFFF), RoundedCornerShape(3.px)))
            }
        }
        Spacer(Modifier.width(28.px))
        listOf("L" to c.leftC, "R" to c.rightC).forEach { (side, t) ->
            BasicText(side, style = sub(22))
            Spacer(Modifier.width(8.px))
            BasicText(Format.temp(t) ?: "—", style = text(36, FontWeight.SemiBold, color = tempColor))
            Spacer(Modifier.width(24.px))
        }
        BasicText(climateLine(c), modifier = Modifier.weight(1f), style = text(24, color = ink.silver), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Vertical volume pill over the rail at the right edge (driver's side), hidden 1.5 s after the last change. */
@Composable
private fun VolumePill(e: OverlayEvent.VolumeFeedback) {
    VolumePillBody(e, Modifier.offset(OverlayGeometry.VOLUME_X.px, OverlayGeometry.VOLUME_TOP.px))
}

/** The volume pill itself, [OverlayGeometry.VOLUME_W] × [OverlayGeometry.VOLUME_H] (also drawn outside Home). */
@Composable
internal fun VolumePillBody(e: OverlayEvent.VolumeFeedback, modifier: Modifier = Modifier) {
    val ink = LocalInk.current
    val fraction = if (e.muted || e.max <= 0) 0f else e.level.toFloat() / e.max
    val shape = RoundedCornerShape(52.px)
    Column(
        modifier
            .size(OverlayGeometry.VOLUME_W.px, OverlayGeometry.VOLUME_H.px)
            // Opaque: it sits over the rail, whose metal item and icons would otherwise ghost through.
            .background(Color(0xFF18181C), shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(vertical = 28.px),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(if (e.muted) "0" else e.level.toString(), style = text(34, FontWeight.Bold))
        Spacer(Modifier.height(20.px))
        Box(Modifier.width(16.px).weight(1f).clip(RoundedCornerShape(8.px)).background(Color(0x29FFFFFF)), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(fraction.coerceIn(0f, 1f)).background(ink.metal))
        }
        Spacer(Modifier.height(20.px))
        Icon(if (e.muted) Icons.VolumeMute else Icons.Volume, 36, ink.silver)
    }
}

/**
 * "Route from iPhone" (REQUIREMENTS C6): a short confirmation that Waze is starting the shared route, in the alert
 * slot (never over the map).
 */
@Composable
private fun RouteBanner(route: SharedRoute, x: Int) {
    val ink = LocalInk.current
    Row(
        Modifier
            .offset(x.px, OverlayGeometry.BANNER_TOP.px)
            .size(OverlayGeometry.BANNER_W.px, OverlayGeometry.BANNER_H.px)
            .background(Color(0xF518181C), PillShape)
            .border(2.px, Tokens.Ok, PillShape)
            .padding(start = 14.px, end = 32.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.px).background(Tokens.Ok.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Navigation, 30, Tokens.Ok)
        }
        Spacer(Modifier.width(18.px))
        TitleAndDetail("Route from iPhone", route.label, text(30, FontWeight.Bold, color = ink.primary), sub(24), Modifier.weight(1f))
    }
}
