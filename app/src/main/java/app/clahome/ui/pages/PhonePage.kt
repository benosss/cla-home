package app.clahome.ui.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CallLogEntry
import app.clahome.core.CallState
import app.clahome.core.NextTurn
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.Format
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChipEnd
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.is24Hour
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.swapInPlace
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text

internal class PhoneModel(
    val call: CallState,
    val recent: List<CallLogEntry>,
    val phoneName: String?,
    val nowMs: State<Long>,
    val moving: Boolean,
    val nextTurn: NextTurn? = null,
)

internal class PhoneActions(val openPhone: () -> Unit, val answer: () -> Unit, val hangUp: () -> Unit)

private const val LEFT_W = 720

/** The Phone page shows at most this many recent calls (DESIGN: last 6; A12: lists ≤ 6 rows). */
internal const val MAX_LIST_ROWS = 6

/** Knob-focusable call buttons for [call], left to right: Answer is on the right (driver's side, RHD). */
internal fun callButtons(call: CallState): List<String> = when (call) {
    is CallState.Ringing -> listOf("Decline", "Answer")
    is CallState.Dialing, is CallState.Active -> listOf("Hang up")
    CallState.Idle -> emptyList()
}

/**
 * "Open phone" opens the stock BT phone screen full screen, with its dialpad and the whole contacts list: like the
 * other full-screen app UIs only when parked (A12), except during a call, when it is the stock call screen.
 * (Owner question in docs/STATUS.md: keep, or allow it while moving as the car's own phone UI.)
 */
internal fun phoneOpensWhile(moving: Boolean, call: CallState): Boolean = !moving || call.isActive

/**
 * Phone page (DESIGN "Phone page"): the stock BT phone UI behind "Open phone", the call in progress with its
 * buttons (this page replaces the call overlay), and the recent calls of this trip. Knob order: the call
 * buttons, Open phone, then the recent calls. Like the call card it replaces, a ringing or dialing call puts the knob
 * in the page with the ring on Answer / Hang up, so one push answers (a push expecting to answer never declines).
 */
@Composable
internal fun PhonePage(m: PhoneModel, a: PhoneActions) {
    val focus = LocalKnobFocus.current
    val motion = LocalMotion.current
    val calls = m.recent.take(MAX_LIST_ROWS)
    val buttons = callButtons(m.call)
    val canOpen = phoneOpensWhile(m.moving, m.call)
    val entry = buttons.indexOf("Answer").coerceAtLeast(0)
    val callCard = m.call.takeIf { it is CallState.Ringing || it is CallState.Dialing }?.javaClass
    BindKnobFocus(buttons.size + 1 + calls.size, entry = entry, enterFor = callCard) { i ->
        when {
            i < buttons.size -> if (buttons[i] == "Answer") a.answer() else a.hangUp()
            canOpen -> a.openPhone()
        }
    }
    val openIndex = buttons.size

    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(LEFT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(88.px), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        BasicText("Phone", style = text(30, FontWeight.SemiBold))
                        Spacer(Modifier.height(10.px))
                        BasicText(m.phoneName?.let { "Connected: $it" } ?: "No phone connected", style = sub(24), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    NextTurnChipEnd(m.nextTurn, maxWidth = 400)
                }
                Spacer(Modifier.weight(1f))
                // The call fades in where it lives and leaves with a slight shrink (exit token). Its own state changes
                // (ringing, dialing, on call) animate in place inside it and never re-enter (docs/MOTION.md).
                val shown = rememberLast(m.call) { it.isActive }
                AnimatedVisibility(m.call.isActive, enter = motion.fadeIn(Springs.Smooth), exit = motion.scaleOut()) {
                    ActiveCall(shown, m.nowMs, a, live = m.call.isActive)
                }
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier
                        .tap(enabled = canOpen, onClick = a.openPhone)
                        .focusRing(focus.isFocused(openIndex), 28)
                        .fillMaxWidth()
                        .height(120.px)
                        .background(if (canOpen) LocalInk.current.metal else SolidColor(Tokens.Button), RoundedCornerShape(28.px)),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canOpen) {
                        Icon(Icons.Phone, 40, Tokens.OnMetal)
                        Spacer(Modifier.width(18.px))
                        BasicText("Open phone", style = text(34, FontWeight.SemiBold, color = Tokens.OnMetal))
                    } else {
                        Icon(Icons.Lock, 34, LocalInk.current.silver)
                        Spacer(Modifier.width(18.px))
                        BasicText("Open phone when parked", style = text(30, FontWeight.SemiBold, color = Tokens.Sub))
                    }
                }
            }
        }
        val recentX = Tokens.CONTENT_X + LEFT_W + Tokens.GAP
        ClaCard(Modifier.offset(recentX.px, Tokens.PAD.px).size((Tokens.CONTENT_RIGHT - recentX).px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("Recent calls", style = sub(22))
                Spacer(Modifier.height(16.px))
                // iOS drag, fling and rubber band (docs/MOTION.md "Lists and grids").
                Column(Modifier.weight(1f).fillMaxWidth().iosList(rememberScrollState())) {
                    if (calls.isEmpty()) BasicText("No calls since the car started", style = sub(24))
                    calls.forEachIndexed { i, c -> CallRow(c, focus.isFocused(openIndex + 1 + i), canOpen, a.openPhone) }
                }
            }
        }
    }
}

/** Which part of a call is showing; a change of phase animates in place, an update within one never does. */
private fun phaseOf(call: CallState): Int = when (call) {
    is CallState.Ringing -> 1
    is CallState.Dialing -> 2
    is CallState.Active -> 3
    CallState.Idle -> 0
}

/**
 * The call in progress: who, its state and its buttons. [live] is false while it leaves after the call ended (it then
 * still shows the last state, and its buttons no longer act). A change of state (ringing to on call) crossfades the
 * label and the buttons in place as a swap (the old ones are gone before the new ones fade in, so Answer and Hang up
 * never double-expose in the same spot). Call state is information: the swap runs on the snappy token parked (legible
 * in about 180 ms) and on the press curve while moving or with reduce motion (about 120 ms, the alert timing). The
 * timer's seconds snap (docs/MOTION.md rule 9).
 */
@Composable
private fun ActiveCall(call: CallState, nowMs: State<Long>, a: PhoneActions, live: Boolean) {
    val focus = LocalKnobFocus.current
    val motion = LocalMotion.current
    val swap = if (motion.mode == MotionMode.FULL) Springs.Snappy else Springs.Press
    val (name, number) = when (call) {
        is CallState.Ringing -> call.name to call.number
        is CallState.Dialing -> call.name to call.number
        is CallState.Active -> call.name to call.number
        CallState.Idle -> return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(96.px).background(LocalInk.current.metal, CircleShape), contentAlignment = Alignment.Center) {
            BasicText(Format.initials(name ?: number), style = text(36, FontWeight.Bold, color = Tokens.OnMetal))
        }
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            AnimatedContent(call, contentKey = ::phaseOf, transitionSpec = { motion.swapInPlace(swap) }, label = "call-state") { c ->
                CallLabel(c, nowMs)
            }
            BasicText(name ?: number ?: "Unknown", style = text(40, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AnimatedContent(call, contentKey = ::phaseOf, transitionSpec = { motion.swapInPlace(swap) }, contentAlignment = Alignment.CenterEnd, label = "call-buttons") { c ->
            Row {
                callButtons(c).forEachIndexed { i, b ->
                    if (i > 0) Spacer(Modifier.width(16.px))
                    // Only the buttons of the state on screen act (not the ones fading out, nor after the call ended).
                    val acts = live && c == call
                    when (b) {
                        "Answer" -> CallButton("Answer", Icons.Phone, Tokens.Answer, focus.isFocused(i) && acts, acts, a.answer)
                        else -> CallButton(b, Icons.Close, Tokens.Critical, focus.isFocused(i) && acts, acts, a.hangUp)
                    }
                }
            }
        }
    }
}

/** "Incoming call", "Calling…" or "On call · 1:35". The timer recomposes this label once a second, not per tick. */
@Composable
private fun CallLabel(call: CallState, nowMs: State<Long>) {
    val label by remember(call) {
        derivedStateOf {
            when (call) {
                is CallState.Ringing -> "Incoming call"
                is CallState.Dialing -> "Calling…"
                is CallState.Active -> "On call · ${Format.duration(nowMs.value - call.sinceMs)}"
                CallState.Idle -> ""
            }
        }
    }
    BasicText(label, style = sub(22))
}

/** 110 px square with its label under the icon, like the call card's buttons (never colour alone). */
@Composable
private fun CallButton(label: String, icon: ImageVector, color: Color, focused: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.tap(enabled = enabled, onClick = onClick).focusRing(focused, 28).size(110.px).background(color, RoundedCornerShape(28.px)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, 40, LocalInk.current.primary)
        Spacer(Modifier.height(4.px))
        BasicText(label, style = text(20, FontWeight.Bold, color = LocalInk.current.primary), maxLines = 1)
    }
}

@Composable
private fun CallRow(c: CallLogEntry, focused: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val ink = LocalInk.current
    val (icon, color) = when (c.direction) {
        CallLogEntry.Direction.INCOMING -> Icons.PhoneIncoming to ink.silver
        CallLogEntry.Direction.OUTGOING -> Icons.PhoneOutgoing to ink.silver
        CallLogEntry.Direction.MISSED -> Icons.PhoneMissed to Tokens.Critical
    }
    Row(
        Modifier.tap(enabled = enabled, onClick = onClick).focusRing(focused, 20).fillMaxWidth().height(88.px).padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, 32, color)
        Spacer(Modifier.width(20.px))
        BasicText(c.name ?: c.number ?: "Unknown", style = text(26, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        BasicText(Format.time(c.atWallMs, is24Hour()), style = sub(22))
    }
}
