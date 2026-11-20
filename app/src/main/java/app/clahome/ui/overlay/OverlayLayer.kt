package app.clahome.ui.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.ui.text.font.FontWeight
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
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class OverlayActions(val answer: () -> Unit, val hangUp: () -> Unit, val dismiss: (String) -> Unit)

/**
 * Overlay geometry (docs/DESIGN.md "Overlays"), in screen px. Everything sits left of the Waze panel
 * (x < 1168) and only that area is ever dimmed; the volume pill is the one element the approved design
 * (REQUIREMENTS B8, driver's side) places at the right edge.
 */
internal object OverlayGeometry {
    const val BANNER_X = Tokens.CONTENT_X // 160
    const val BANNER_RIGHT = 1144
    const val BANNER_TOP = Tokens.PAD
    const val BANNER_H = 112
    const val CALL_X = 520
    const val CALL_TOP = 48
    const val CALL_W = 640
    const val DIM_RIGHT = Tokens.WAZE_X // 1168
    const val VOLUME_W = 104
    const val VOLUME_MARGIN_V = 110
}

/**
 * The knob-focusable buttons an overlay offers, in display order (left to right). The call card's Answer is
 * on the right, the driver's side in this right-hand-drive car.
 */
internal fun overlayButtons(e: OverlayEvent?): List<OverlayButton> = when (e) {
    is OverlayEvent.Call -> if (e.call is CallState.Ringing) listOf(OverlayButton.DECLINE, OverlayButton.ANSWER) else listOf(OverlayButton.HANG_UP)
    is OverlayEvent.Warning -> listOf(OverlayButton.DISMISS)
    else -> emptyList()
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
    AnimatedContent(
        targetState = event,
        contentKey = { it?.key },
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
        label = "overlay",
        modifier = Modifier.fillMaxSize(),
    ) { e ->
        Box(Modifier.fillMaxSize()) {
            when (e) {
                is OverlayEvent.Call -> CallCard(e.call, nowMs, a, focus, dimRight = callDimRight(wazeOnScreen))
                is OverlayEvent.SafetyAlert -> SafetyBanner(e)
                is OverlayEvent.Warning -> WarningBanner(e, focus.isFocused(0)) { a.dismiss(e.key) }
                is OverlayEvent.ClimateFeedback -> ClimateCard(e.climate)
                is OverlayEvent.VolumeFeedback -> VolumePill(e)
                null -> Unit
            }
        }
    }
    // Lowest priority ("everything else", G1.6): only while no overlay is up, so it never hides an alert.
    AnimatedVisibility(visible = route != null && event == null, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
        route?.let { RouteBanner(it) }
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
    // Dim (and swallow touches on) everything but the Waze panel.
    Box(Modifier.size(dimRight.px, Tokens.SCREEN_H.px).background(Color(0x80000000)).tap { })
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
private fun CallAction(label: String, color: Color, icon: ImageVector, modifier: Modifier, focused: Boolean, onClick: () -> Unit) {
    val ink = LocalInk.current
    Row(
        modifier.focusRing(focused, 28).height(110.px).background(color, RoundedCornerShape(28.px)).tap(onClick = onClick),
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

/** Dark red banner while moving; stays until fixed, never flashes. */
@Composable
private fun SafetyBanner(e: OverlayEvent.SafetyAlert) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(28.px)
    Row(
        Modifier
            .offset(OverlayGeometry.BANNER_X.px, OverlayGeometry.BANNER_TOP.px)
            .size((OverlayGeometry.BANNER_RIGHT - OverlayGeometry.BANNER_X).px, OverlayGeometry.BANNER_H.px)
            .clip(shape)
            .background(Tokens.CriticalSurface)
            .border(2.px, Tokens.Critical, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(10.px).fillMaxHeight().background(Tokens.Critical))
        Spacer(Modifier.width(28.px))
        Icon(Icons.Alert, 56, Tokens.Critical)
        Spacer(Modifier.width(24.px))
        Column {
            BasicText(issueText(e.issues), style = text(40, FontWeight.Bold, color = ink.primary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicText("You're moving at ${e.speedKmh} km/h", style = text(24, color = Color(0xFFF2C4C4)))
        }
    }
}

@Composable
private fun WarningBanner(e: OverlayEvent.Warning, focused: Boolean, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(28.px)
    Row(
        Modifier
            .offset(OverlayGeometry.BANNER_X.px, OverlayGeometry.BANNER_TOP.px)
            .size((OverlayGeometry.BANNER_RIGHT - OverlayGeometry.BANNER_X).px, OverlayGeometry.BANNER_H.px)
            .background(Tokens.WarningSurface, shape)
            .border(2.px, Tokens.Warning, shape)
            .padding(start = 32.px, end = 14.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Alert, 48, Tokens.Warning)
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            BasicText(e.title, style = text(34, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            e.detail?.let { BasicText(it, style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Box(
            Modifier.focusRing(focused, 24).size(84.px).background(Tokens.Button, RoundedCornerShape(24.px)).tap(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Close, 36, LocalInk.current.silver)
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

/** Read-only climate card over the info column, hidden 4 s after the last change. */
@Composable
private fun ClimateCard(c: Climate) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(28.px)
    Column(
        Modifier
            .offset(Tokens.CONTENT_X.px, Tokens.PAD.px)
            .size(Tokens.INFO_W.px, Tokens.USABLE_H.px)
            .background(Color(0xFF18181C), shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(36.px),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        BasicText("Climate", style = text(26, FontWeight.SemiBold))
        Row(Modifier.fillMaxWidth()) {
            listOf("Left" to c.leftC, "Right" to c.rightC).forEach { (side, t) ->
                Column(Modifier.weight(1f)) {
                    BasicText(side, style = sub(22))
                    BasicText(Format.temp(t) ?: "—", style = text(64))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Fan, 40, ink.silver)
            Spacer(Modifier.width(20.px))
            val lit = fanBars(c.fan)
            Row(horizontalArrangement = Arrangement.spacedBy(8.px), verticalAlignment = Alignment.Bottom) {
                repeat(5) { i ->
                    Box(Modifier.size(14.px, (16 + i * 8).px).background(if (i < lit) ink.silver else Color(0x33FFFFFF), RoundedCornerShape(4.px)))
                }
            }
        }
        BasicText(climateLine(c), style = text(26, color = ink.silver))
    }
}

/** Vertical volume pill at the right edge (driver's side), hidden 1.5 s after the last change. */
@Composable
private fun VolumePill(e: OverlayEvent.VolumeFeedback) {
    val ink = LocalInk.current
    val fraction = if (e.muted || e.max <= 0) 0f else e.level.toFloat() / e.max
    val shape = RoundedCornerShape(52.px)
    Column(
        Modifier
            .offset((Tokens.SCREEN_W - Tokens.PAD - OverlayGeometry.VOLUME_W).px, OverlayGeometry.VOLUME_MARGIN_V.px)
            .size(OverlayGeometry.VOLUME_W.px, (Tokens.SCREEN_H - 2 * OverlayGeometry.VOLUME_MARGIN_V).px)
            .background(Color(0xF518181C), shape)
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
 * "Route from iPhone" (REQUIREMENTS C6): a short confirmation that Waze is starting the shared route, in the
 * banner slot (left and middle only, never over the map).
 */
@Composable
private fun RouteBanner(route: SharedRoute) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(28.px)
    Row(
        Modifier
            .offset(OverlayGeometry.BANNER_X.px, OverlayGeometry.BANNER_TOP.px)
            .size((OverlayGeometry.BANNER_RIGHT - OverlayGeometry.BANNER_X).px, OverlayGeometry.BANNER_H.px)
            .background(Color(0xF518181C), shape)
            .border(2.px, Tokens.Ok, shape)
            .padding(horizontal = 32.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(64.px).background(Tokens.Ok.copy(alpha = 0.12f), RoundedCornerShape(20.px)), contentAlignment = Alignment.Center) {
            Icon(Icons.Navigation, 34, Tokens.Ok)
        }
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            BasicText("Route from iPhone", style = text(34, FontWeight.Bold, color = ink.primary))
            BasicText(route.label, style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
