package app.clahome.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.OverlayEvent
import app.clahome.core.OverlayPriority
import app.clahome.core.QuickControlsState
import app.clahome.core.QuickToggleAction
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleState
import app.clahome.core.QuickToggles
import app.clahome.ui.home.connectionLabel
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * What the Home status line needs to open the quick-controls panel. UiModule provides it; without it (previews,
 * screenshot fakes that don't set it) the status line is plain text.
 *
 * @property interruptions the overlay on screen: a safety alert, call or warning closes the panel, because the panel
 *   is a window above the page and would cover those banners otherwise (G1).
 */
@Stable
class QuickControlsBinding(val toggles: QuickToggles, val interruptions: StateFlow<OverlayEvent?>)

val LocalQuickControls = staticCompositionLocalOf<QuickControlsBinding?> { null }

/** Panel geometry and timing (px on the 1920x720 screen). */
internal object QuickControlsSpec {
    /** Over the info column, ending in the music card's padding: never over the album art or Waze. */
    const val PANEL_W = 448
    /** Three rows fill the info column's full height (672 px), so the panel covers both cards cleanly. */
    const val ROW_H = 176

    /** The status line's touch height (A8: at least 80). */
    const val TOUCH_H = 96

    /** The status line's touch area relative to the line: x, y (negative = beyond its top-left), width, height. */
    data class Band(val x: Int, val y: Int, val width: Int, val height: Int)

    /**
     * The card's full width ([lineWidth] is the card's content width, [cardInset] its padding) and [TOUCH_H] tall,
     * centred on the line of height [lineHeight] but not above the card's top edge (the screen margin isn't ours).
     */
    fun touchBand(lineWidth: Int, lineHeight: Int, cardInset: IntOffset): Band = Band(
        x = -cardInset.x,
        y = maxOf(-cardInset.y, (lineHeight - TOUCH_H) / 2),
        width = lineWidth + 2 * cardInset.x,
        height = TOUCH_H,
    )

    /** The panel closes after this long without a tap. */
    const val IDLE_CLOSE_MS = 10_000L

    /** Overlays more important than the panel: it closes for them. */
    fun closesPanel(event: OverlayEvent?): Boolean =
        event != null && event.priority.rank >= OverlayPriority.WARNING.rank

    fun label(kind: QuickToggleKind) = when (kind) {
        QuickToggleKind.WIFI -> "Wi-Fi"
        QuickToggleKind.MOBILE_DATA -> "Mobile data"
        QuickToggleKind.PHONE_BLUETOOTH -> "Phone Bluetooth"
    }
}

/**
 * The Home status line (connection and phone, top of the info column, A6). A tap opens the quick-controls panel
 * (Wi-Fi, mobile data, phone Bluetooth) over the time card. The line looks exactly as before; only its touch area
 * is bigger than the text: the whole width of the info column's card and [QuickControlsSpec.TOUCH_H] px tall (at
 * least 80, A8), centred on the line but never above the card's top edge, so it is easy to hit while driving.
 *
 * @param cardInset where the line sits inside its card (the card's left and top padding): the touch area spans the
 *   card's full width, and the panel opens aligned with the card's top-left corner, over the left column only,
 *   never over Waze (G3).
 */
@Composable
fun QuickControlsStatusLine(connectivity: ConnectivityState, cardInset: IntOffset = IntOffset(32, 26)) {
    val binding = LocalQuickControls.current
    var open by remember { mutableStateOf(false) }
    Layout(
        content = {
            StatusRow(connectivity)
            Box(
                if (binding == null) {
                    Modifier
                } else {
                    // An invisible touch area over the line (it draws nothing), so there is nothing to scale.
                    Modifier
                        .semantics { contentDescription = "Quick controls" }
                        .tap(pressFeedback = false) { open = !open }
                },
            )
            if (open && binding != null) {
                QuickControlsPopup(binding, cardInset, onClose = { open = false })
            }
        },
    ) { measurables, constraints ->
        val row = measurables[0].measure(constraints)
        val band = QuickControlsSpec.touchBand(constraints.maxWidth.coerceAtLeast(row.width), row.height, cardInset)
        val touch = measurables[1].measure(Constraints.fixed(band.width, band.height))
        val rest = measurables.drop(2).map { it.measure(Constraints()) }
        // Reports the text's size, so the card's layout is unchanged; the touch area overhangs it on every side.
        layout(row.width, row.height) {
            row.place(0, 0)
            touch.place(band.x, band.y)
            rest.forEach { it.place(0, 0) }
        }
    }
}

@Composable
private fun StatusRow(c: ConnectivityState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SignalBars(if (c.kind == ConnectionKind.OFFLINE) 0 else c.bars, Tokens.Sub)
        Spacer(Modifier.width(10.px))
        BasicText(connectionLabel(c), style = sub(22))
        c.phoneName?.let { phone ->
            BasicText("  ·  $phone", style = sub(22), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun QuickControlsPopup(binding: QuickControlsBinding, cardInset: IntOffset, onClose: () -> Unit) {
    val state by binding.toggles.state.collectAsStateWithLifecycle()
    val interruption by binding.interruptions.collectAsStateWithLifecycle()
    var taps by remember { mutableIntStateOf(0) }
    val animate = LocalAnimate.current
    if (QuickControlsSpec.closesPanel(interruption)) {
        LaunchedEffect(Unit) { onClose() }
    }
    LaunchedEffect(taps, animate) {
        if (!animate) return@LaunchedEffect // screenshot tests keep it open
        delay(QuickControlsSpec.IDLE_CLOSE_MS)
        onClose()
    }
    Popup(
        alignment = Alignment.TopStart,
        offset = IntOffset(-cardInset.x, -cardInset.y),
        onDismissRequest = onClose,
        // Not focusable: the knob keys keep going to Home; a tap outside closes it.
        properties = PopupProperties(focusable = false, dismissOnClickOutside = true),
    ) {
        QuickControlsPanel(
            state = state,
            onToggle = { kind ->
                taps++
                binding.toggles.toggle(kind)
                // A stock screen opens over us: the panel has done its job.
                if (state.all.first { it.kind == kind }.action == QuickToggleAction.OPEN_STOCK_SCREEN) onClose()
            },
            onClose = onClose,
        )
    }
}

/**
 * The panel: three big controls (176 px rows, the full info-column height), each showing its real state, greyed out with the reason when it
 * can't be used. Wi-Fi and mobile data switch in place; the phone's Bluetooth opens the stock phone screen.
 */
@Composable
fun QuickControlsPanel(state: QuickControlsState, onToggle: (QuickToggleKind) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val ink = LocalInk.current
    val shape = RoundedCornerShape(28.px)
    Column(
        modifier
            .width(QuickControlsSpec.PANEL_W.px)
            .background(Color(0xFF111115), shape)
            .border(1.px, Tokens.CardBorder, shape)
            .padding(start = 20.px, end = 12.px, top = 8.px, bottom = 20.px),
        verticalArrangement = Arrangement.spacedBy(12.px),
    ) {
        Row(Modifier.fillMaxWidth().height(80.px), verticalAlignment = Alignment.CenterVertically) {
            BasicText("Quick controls", style = text(26, FontWeight.SemiBold), modifier = Modifier.weight(1f).padding(start = 8.px))
            Box(
                Modifier
                    .semantics { contentDescription = "Close quick controls" }
                    .tap(onClick = onClose)
                    .size(80.px),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Close, 30, ink.silver)
            }
        }
        Column(Modifier.padding(end = 8.px), verticalArrangement = Arrangement.spacedBy(12.px)) {
            state.all.forEach { ToggleRow(it, onToggle) }
        }
    }
}

@Composable
private fun ToggleRow(s: QuickToggleState, onToggle: (QuickToggleKind) -> Unit) {
    val ink = LocalInk.current
    val label = QuickControlsSpec.label(s.kind)
    val lit = s.on == true && s.enabled
    Row(
        Modifier
            .semantics {
                contentDescription = label
                stateDescription = s.detail
            }
            .tap(enabled = s.enabled && !s.busy) { onToggle(s.kind) }
            .fillMaxWidth()
            .height(QuickControlsSpec.ROW_H.px)
            .background(Tokens.Button, RoundedCornerShape(22.px))
            .padding(horizontal = 20.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dim = if (s.enabled) 1f else 0.4f
        Box(
            Modifier
                .size(56.px)
                .alpha(dim)
                .then(if (lit) Modifier.background(ink.metal, RoundedCornerShape(20.px)) else Modifier.background(Tokens.Button, RoundedCornerShape(20.px))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(iconFor(s.kind), 30, if (lit) Tokens.OnMetal else ink.silver)
        }
        Spacer(Modifier.width(16.px))
        Column(Modifier.weight(1f)) {
            BasicText(label, style = text(24, FontWeight.SemiBold, color = if (s.enabled) ink.primary else Tokens.Sub))
            Spacer(Modifier.height(4.px))
            BasicText(s.detail, style = sub(22), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(16.px))
        when {
            s.lockedWhileMoving -> Icon(Icons.Lock, 30, ink.silver)
            s.action == QuickToggleAction.OPEN_STOCK_SCREEN -> Icon(ChevronRight, 30, ink.silver.copy(alpha = dim))
            else -> Switch(on = s.on == true, busy = s.busy, enabled = s.enabled)
        }
    }
}

/**
 * An 88x48 px switch: metal track with a dark knob on the right when on, a grey track with the knob left when off.
 * Like a UISwitch, the track's metal fill and the knob's colour follow the knob across (the same spring), drawn in the
 * draw phase; busy holds the knob in the middle and keeps the fill of the current state.
 */
@Composable
private fun Switch(on: Boolean, busy: Boolean, enabled: Boolean) {
    val ink = LocalInk.current
    val target = when {
        busy -> 0.5f
        on -> 1f
        else -> 0f
    }
    // A small toggle: the snappy token (critically damped while moving, L4), interruptible; tests snap.
    val motion = LocalMotion.current
    val position = animateFloatAsState(targetValue = target, animationSpec = motion.move(Springs.Snappy, Thresholds.PROGRESS), label = "switch")
    val fill = animateFloatAsState(targetValue = if (on) 1f else 0f, animationSpec = motion.move(Springs.Snappy, Thresholds.PROGRESS), label = "switch-fill")
    val trackW = 88
    val knob = 40
    val inset = 4
    val metal = ink.metal
    val silver = ink.silver
    Box(
        Modifier
            .size(trackW.px, 48.px)
            .alpha(if (enabled) (if (busy) 0.7f else 1f) else 0.4f)
            .drawBehind {
                val f = fill.value.coerceIn(0f, 1f)
                val r = CornerRadius(size.minDimension / 2f)
                if (f < 1f) drawRoundRect(SWITCH_OFF_TRACK, cornerRadius = r)
                if (f > 0f) drawRoundRect(metal, cornerRadius = r, alpha = f)
            },
    ) {
        Box(
            Modifier
                .offset { IntOffset((inset + (trackW - knob - 2 * inset) * position.value).toInt(), inset) }
                .size(knob.px)
                .drawBehind {
                    val f = fill.value
                    val color = when {
                        f >= 1f -> Tokens.OnMetal
                        f <= 0f -> silver
                        else -> lerp(silver, Tokens.OnMetal, f)
                    }
                    drawRoundRect(color, cornerRadius = CornerRadius(size.minDimension / 2f))
                },
        )
    }
}

/** The switch's grey track (off). */
private val SWITCH_OFF_TRACK = Color(0x2EFFFFFF)

private fun iconFor(kind: QuickToggleKind): ImageVector = when (kind) {
    QuickToggleKind.WIFI -> Wifi
    QuickToggleKind.MOBILE_DATA -> MobileData
    QuickToggleKind.PHONE_BLUETOOTH -> Icons.Bluetooth
}

/** Line icons in the theme's style (24-unit grid, stroke 2, round caps; Lucide geometry). */
private fun lineIcon(name: String, vararg paths: String): ImageVector {
    val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    val icon = Icons.IconBuilder(b)
    paths.forEach { icon.path(it) }
    return b.build()
}

internal val Wifi = lineIcon("wifi", "M12 20h.01", "M2 8.82a15 15 0 0 1 20 0", "M5 12.86a10 10 0 0 1 14 0", "M8.5 16.43a5 5 0 0 1 7 0")
internal val MobileData = lineIcon("mobile-data", "m3 16 4 4 4-4", "M7 20V4", "m21 8-4-4-4 4", "M17 4v16")
private val ChevronRight = lineIcon("chevron-right", "m9 18 6-6-6-6")
