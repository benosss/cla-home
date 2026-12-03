package app.clahome.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.CallState
import app.clahome.core.OverlayEvent
import app.clahome.ui.Format
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Our call bar (owner request 2026-11-24: "our own UI for the phone call"). The stock launcher's Bluetooth service
 * shows its own call window (`FloatSystemCallDialog`, TYPE_PHONE, system uid) for every ringing, outgoing and active
 * call unless its own phone screen is in front, and no app can hide another app's system window. So we draw ours on
 * top of it, over its exact place and a little more, in a higher window layer ([CallBarWindow]): the stock window is
 * still there, but nothing of it shows and nothing of it can be touched.
 *
 * Geometry from the decompiled stock `FloatSystemCallDialog.showFloatCallView`: 700 × 100 dp at the stock
 * DPIMultiple 1.5 on this 1920 × 720 unit = 1050 × 150 px, top centre, 20 × 1.5 = 30 px from the top.
 */
internal object CallBarGeometry {
    const val STOCK_W = 1050
    const val STOCK_H = 150
    const val STOCK_TOP = 30
    const val STOCK_X = (1920 - STOCK_W) / 2 // 435

    /** Margin around the stock window: our rounded corners (radius [RADIUS]) still cover its square ones. */
    const val MARGIN = 12
    const val RADIUS = 28

    const val X = STOCK_X - MARGIN // 423
    const val Y = STOCK_TOP - MARGIN // 18
    const val W = STOCK_W + 2 * MARGIN // 1074
    const val H = STOCK_H + 2 * MARGIN // 174
}

/** When the bar shows; pure so the rules are unit-tested. */
internal object CallBarRules {
    /**
     * While the stock call window can be up: any call that isn't idle. Not in reverse (the camera is above everything
     * and the stock window clears itself there), not in standby, and not while the stock launcher is in front: its
     * own phone screen hides the stock window and has its own call controls, which our bar would cover.
     */
    fun shown(call: CallState, reverse: Boolean, standby: Boolean, stockInFront: Boolean): Boolean =
        call !is CallState.Idle && !reverse && !standby && !stockInFront
}

/**
 * Shared between the bar's window and Home. While the bar is up it is the only call UI: Home draws no call card or
 * banner (the bar would cover them anyway), but keeps its knob logic for the call (F4) and publishes the knob's
 * position here so the bar can show the ring.
 */
internal object CallBarState {
    /** The bar's window is on screen. */
    val shown = MutableStateFlow(false)

    /** Index into [overlayButtons] of the call that the knob is on; -1 = none. */
    val focus = MutableStateFlow(-1)
}

/** The bar never shows through: an opaque version of the call card's surface. */
private val BarSurface = Color(0xFF18181C)

/**
 * The bar, [CallBarGeometry.W] × [CallBarGeometry.H]: who is calling, what the call is doing, and its buttons on the
 * right, the driver's side, with Answer last (nearest the driver), like the call card.
 */
@Composable
internal fun CallBarBody(
    call: CallState,
    nowMs: State<Long>,
    focused: Int,
    onAnswer: () -> Unit,
    onHangUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = LocalInk.current
    val (name, number) = when (call) {
        is CallState.Ringing -> call.name to call.number
        is CallState.Dialing -> call.name to call.number
        is CallState.Active -> call.name to call.number
        CallState.Idle -> return
    }
    val shape = RoundedCornerShape(CallBarGeometry.RADIUS.px)
    Row(
        modifier
            .size(CallBarGeometry.W.px, CallBarGeometry.H.px)
            .background(BarSurface, shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(start = 32.px, end = 24.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(96.px).background(ink.metal, CircleShape), contentAlignment = Alignment.Center) {
            BasicText(Format.initials(name ?: number), style = text(38, FontWeight.Bold, color = Tokens.OnMetal))
        }
        Spacer(Modifier.width(24.px))
        Column(Modifier.weight(1f)) {
            CallBarStatus(call, nowMs)
            BasicText(name ?: number ?: "Unknown caller", style = text(40, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (name != null && number != null) BasicText(number, style = sub(22), maxLines = 1)
        }
        Spacer(Modifier.width(24.px))
        Row(horizontalArrangement = Arrangement.spacedBy(16.px)) {
            overlayButtons(OverlayEvent.Call(call)).ifEmpty { listOf(OverlayButton.HANG_UP) }.forEachIndexed { i, b ->
                val m = Modifier.width(BUTTON_W.px)
                when (b) {
                    OverlayButton.DECLINE -> CallAction("Decline", Tokens.Critical, Icons.Close, m, focused == i, onHangUp)
                    OverlayButton.ANSWER -> CallAction("Answer", Tokens.Answer, Icons.Phone, m, focused == i, onAnswer)
                    // An active call has no knob buttons (the knob stays on the page); its Hang up is touch and wheel.
                    OverlayButton.HANG_UP -> CallAction("Hang up", Tokens.Critical, Icons.Close, m, focused == i, onHangUp)
                    OverlayButton.DISMISS -> Unit
                }
            }
        }
    }
}

private const val BUTTON_W = 220

/** "Incoming call", "Calling", or the call's running time: the timer recomposes once a second, not on every tick. */
@Composable
private fun CallBarStatus(call: CallState, nowMs: State<Long>) {
    val label by remember(call) {
        derivedStateOf {
            when (call) {
                is CallState.Ringing -> "Incoming call"
                is CallState.Dialing -> "Calling"
                is CallState.Active -> Format.duration(nowMs.value - call.sinceMs)
                CallState.Idle -> ""
            }
        }
    }
    // The running time in the answer green: the call is live.
    val style = if (call is CallState.Active) text(22, FontWeight.SemiBold, Tokens.Answer) else sub(22, FontWeight.SemiBold)
    BasicText(label, style = style)
}
