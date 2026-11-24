package app.clahome.ui.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.ConnectDevice
import app.clahome.core.DataUsage
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.SpotifyAccount
import app.clahome.core.NextTurn
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import app.clahome.core.SharedRoute
import app.clahome.core.SourceHealth
import app.clahome.core.SpeedSource
import app.clahome.core.VisualizerMode
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeStrategy
import app.clahome.ui.BindKnobFocus
import app.clahome.ui.LocalKnobFocus
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChipEnd
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.QrCode
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.glideTo
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.motionAlpha
import app.clahome.ui.motion.motionLayer
import app.clahome.ui.motion.motionScale
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import app.clahome.ui.theme.text
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal class SettingsModel(
    val carHealth: SourceHealth,
    val nowMs: Long,
    val waze: WazeDiagnostics,
    val visualizer: VisualizerMode,
    val handoff: HandoffStatus,
    val canboxVersion: String?,
    val versionName: String,
    val sendToCar: SendToCarModel = SendToCarModel(),
    val nextTurn: NextTurn? = null,
    /** SIM data this month (H9); null = unavailable (no SIM, no stats access, or not read yet). */
    val dataUsage: DataUsage? = null,
    /** Lockouts (A12): rows that open the full-screen stock settings, the Waze strategy and the allowance. */
    val moving: Boolean = false,
    /** Where the speed behind the lockouts comes from (H3 diagnostics). */
    val speedSource: SpeedSource = SpeedSource.NONE,
    /** The stock launcher's MainService seems down and we stopped restarting it (H1 diagnostics). */
    val stockProblem: String? = null,
)

/**
 * The Send to CLA section (REQUIREMENTS C6). [publishUrl] is SECRET (it contains the ntfy topic): it is only
 * ever drawn as the QR code, after the owner asks for it while parked, and never shown as text or logged.
 */
internal class SendToCarModel(
    val status: RelayStatus = RelayStatus(),
    val publishUrl: String? = null,
    val lastRoute: SharedRoute? = null,
    val revealed: Boolean = false,
    val moving: Boolean = false,
)

internal class SettingsActions(
    val onWazeStrategy: (WazeStrategy) -> Unit,
    val revealSetupCode: () -> Unit,
    val hideSetupCode: () -> Unit,
    /** Sets the monthly SIM allowance (null = no limit). */
    val setDataLimit: (Long?) -> Unit = {},
)

/**
 * One settings row. [lockedWhileMoving]: it opens a full-screen app UI (the stock settings, with long lists and
 * keyboards), so like the Apps tiles it only works when parked (A12).
 */
internal class SettingsRow(
    val label: String,
    val subtitle: String,
    val icon: ImageVector,
    val lockedWhileMoving: Boolean = false,
    val onClick: () -> Unit,
)

internal fun SettingsRow.enabled(moving: Boolean) = !(moving && lockedWhileMoving)

private const val SETTINGS_W = 600
private const val SEND_W = 480
private val SEND_X = Tokens.CONTENT_X + SETTINGS_W + Tokens.GAP
private val ABOUT_X = SEND_X + SEND_W + Tokens.GAP
private val ABOUT_W = Tokens.CONTENT_RIGHT - ABOUT_X

/** Relay state as the owner reads it, and its status colour. */
internal fun relayText(s: RelayState): Pair<String, Color> = when (s) {
    RelayState.DISABLED -> "Not set up in this build" to Tokens.Sub
    RelayState.CONNECTING -> "Connecting…" to Tokens.Warning
    RelayState.LISTENING -> "Listening for routes" to Tokens.Ok
    RelayState.OFFLINE -> "Offline, retrying" to Tokens.Warning
    RelayState.PAUSED -> "Paused while the screen is off" to Tokens.Sub
}

private const val GB = 1_000_000_000L

/** The monthly allowances the owner can pick, in order; the button steps through them (H9). null = no limit. */
internal val DATA_LIMIT_STEPS: List<Long?> = listOf(null, 5 * GB, 10 * GB, 20 * GB, 50 * GB)

/** The allowance after [current] in [DATA_LIMIT_STEPS], wrapping round; an unknown value goes back to "no limit". */
internal fun nextDataLimit(current: Long?): Long? {
    val i = DATA_LIMIT_STEPS.indexOf(current)
    return if (i < 0) null else DATA_LIMIT_STEPS[(i + 1) % DATA_LIMIT_STEPS.size]
}

/** "850 MB", "3.2 GB", "10 GB", "10.6 GB", "120 GB" (decimal units, as carriers count; no trailing ".0"). */
internal fun formatBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    if (b < GB) return "${(b + 500_000L) / 1_000_000L} MB"
    if (b >= 100 * GB) return "${(b + GB / 2) / GB} GB"
    val tenths = (b + GB / 20) / (GB / 10)
    return if (tenths % 10 == 0L) "${tenths / 10} GB" else "${tenths / 10}.${tenths % 10} GB"
}

/** The SIM data line and its status colour: amber from 80 % of the allowance, red at or over it (H9). */
internal fun dataUsageText(u: DataUsage?): Pair<String, Color> {
    if (u == null) return "Data usage unavailable" to Tokens.Sub
    val used = formatBytes(u.usedBytes)
    val text = u.limitBytes?.let { "$used of ${formatBytes(it)}" } ?: used
    val color = when {
        u.exceeded -> Tokens.Critical
        u.warning -> Tokens.Warning
        else -> Tokens.Ok
    }
    return text to color
}

/** The car data source line for diagnostics (E6): status, frame rate, age of the last frame, restarts. */
internal fun carDataText(h: SourceHealth, nowMs: Long): String = buildList {
    add("${h.source} ${h.status.name.lowercase()}")
    h.framesPerSecond?.let { add("%.1f frames/s".format(java.util.Locale.UK, it)) }
    add("last frame " + (h.lastFrameAtMs?.let { ago(nowMs, it) } ?: "never"))
    if (h.restarts > 0) add(if (h.restarts == 1) "1 restart" else "${h.restarts} restarts")
}.joinToString(" · ")

/** "just now", "5 min ago", "2 h ago". */
internal fun ago(nowMs: Long, atMs: Long): String {
    val s = ((nowMs - atMs) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        else -> "${s / 3600} h ago"
    }
}

/**
 * Removes the secret topic from a relay error before it is shown: any occurrence of the publish URL or its
 * last path segment (the topic) becomes "…".
 */
internal fun redactTopic(text: String, publishUrl: String?): String {
    if (publishUrl.isNullOrEmpty()) return text
    var out = text.replace(publishUrl, "…")
    val topic = publishUrl.trimEnd('/').substringAfterLast('/')
    if (topic.length >= 8) out = out.replace(topic, "…")
    return out
}

/** Our settings, the Send to CLA setup, and About/diagnostics (data-source health; nothing secret). */
@Composable
internal fun SettingsPage(rows: List<SettingsRow>, m: SettingsModel, a: SettingsActions) {
    val focus = LocalKnobFocus.current
    val strategies = WazeStrategy.entries
    val send = m.sendToCar
    val canReveal = send.publishUrl != null && !send.moving
    // Knob order: settings rows, the setup-code button (when it can be used), the SIM allowance (when the usage
    // is known), the Waze strategies.
    val revealSlot = if (send.publishUrl != null) 1 else 0
    val dataSlot = if (m.dataUsage != null) 1 else 0
    val strategyBase = rows.size + revealSlot + dataSlot
    BindKnobFocus(strategyBase + strategies.size) { i ->
        when {
            i < rows.size -> rows[i].takeIf { it.enabled(m.moving) }?.onClick?.invoke()
            i < rows.size + revealSlot -> if (send.revealed) a.hideSetupCode() else if (canReveal) a.revealSetupCode()
            i < strategyBase -> if (!m.moving) a.setDataLimit(nextDataLimit(m.dataUsage?.limitBytes))
            else -> if (!m.moving) a.onWazeStrategy(strategies[i - strategyBase])
        }
    }
    Box(Modifier.fillMaxSize()) {
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SETTINGS_W.px, Tokens.USABLE_H.px), padding = 24) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(88.px).padding(start = 8.px), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("Settings", style = text(30, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    NextTurnChipEnd(m.nextTurn, maxWidth = 380)
                }
                Spacer(Modifier.height(8.px))
                // iOS drag, fling and rubber band (docs/MOTION.md "Lists and grids").
                Column(Modifier.weight(1f).fillMaxWidth().iosList(rememberScrollState())) {
                    rows.forEachIndexed { i, r -> RowItem(r, focus.isFocused(i), r.enabled(m.moving)) }
                }
            }
        }
        SendToCarCard(send, m.nowMs, focus.isFocused(rows.size), a, Modifier.offset(SEND_X.px, Tokens.PAD.px).size(SEND_W.px, Tokens.USABLE_H.px))
        ClaCard(Modifier.offset(ABOUT_X.px, Tokens.PAD.px).size(ABOUT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("About and diagnostics", style = text(30, FontWeight.SemiBold))
                Spacer(Modifier.height(16.px))
                Diag("Car data", carDataText(m.carHealth, m.nowMs))
                m.stockProblem?.let { Diag("Stock service", it) }
                Diag("CAN box", m.canboxVersion ?: "unknown")
                Diag("Speed from", speedSourceText(m.speedSource))
                Diag("Waze panel", "${m.waze.active?.let(::strategyLabel) ?: "starting"} (preferred ${strategyLabel(m.waze.preferred)})" + (m.waze.lastError?.let { " · $it" } ?: ""))
                Diag("Visualizer", m.visualizer.name.lowercase())
                Diag("Spotify handoff", handoffText(m.handoff))
                Diag("Version", m.versionName)
                Spacer(Modifier.weight(1f))
                SimData(m.dataUsage, focus.isFocused(rows.size + revealSlot), m.moving, a)
                Spacer(Modifier.height(20.px))
                BasicText(if (m.moving) "Waze panel strategy · when parked" else "Waze panel strategy", style = sub(22))
                Spacer(Modifier.height(12.px))
                StrategySegments(strategies, m.waze.preferred, m.moving, { focus.isFocused(strategyBase + it) }, a.onWazeStrategy)
            }
        }
    }
}

/** SIM data used this month, with the allowance button and, when there is one, a bar against it (H9). */
@Composable
private fun SimData(u: DataUsage?, focused: Boolean, moving: Boolean, a: SettingsActions) {
    val (text, color) = dataUsageText(u)
    Row(Modifier.fillMaxWidth().height(80.px), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BasicText("SIM data this month", style = sub(22))
            Spacer(Modifier.height(4.px))
            BasicText(text, style = text(24, FontWeight.SemiBold, color = if (u == null) Tokens.Sub else color), maxLines = 1)
        }
        if (u != null) {
            Box(
                Modifier
                    .tap(enabled = !moving) { a.setDataLimit(nextDataLimit(u.limitBytes)) }
                    .focusRing(focused, 24)
                    .height(80.px)
                    .width(200.px)
                    .background(Tokens.Button, RoundedCornerShape(24.px)),
                contentAlignment = Alignment.Center,
            ) {
                val label = u.limitBytes?.let { "Limit ${formatBytes(it)}" } ?: "No limit"
                BasicText(label, style = text(22, FontWeight.SemiBold, color = if (moving) Tokens.Sub else LocalInk.current.primary))
            }
        }
    }
    val fraction = u?.fraction
    if (fraction != null) {
        Spacer(Modifier.height(10.px))
        ProgressBar({ fraction }, color)
    }
}

@Composable
private fun SendToCarCard(m: SendToCarModel, nowMs: Long, focused: Boolean, a: SettingsActions, modifier: Modifier) {
    val ink = LocalInk.current
    val motion = LocalMotion.current
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.Start) {
            BasicText("Send to CLA", style = text(30, FontWeight.SemiBold))
            Spacer(Modifier.height(16.px))
            val (label, color) = relayText(if (m.publishUrl == null) RelayState.DISABLED else m.status.state)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.px).background(color, CircleShape))
                Spacer(Modifier.width(12.px))
                BasicText(label, style = text(24), maxLines = 1)
            }
            Spacer(Modifier.height(8.px))
            val detail = when {
                m.publishUrl == null -> "Add the ntfy topic file and rebuild to turn it on (docs/SEND-TO-CAR.md)."
                m.status.state == RelayState.OFFLINE && m.status.lastError != null -> redactTopic(m.status.lastError!!, m.publishUrl)
                m.lastRoute != null -> "Last route ${ago(nowMs, m.lastRoute.receivedAtMs)} · ${m.lastRoute.label}"
                m.status.lastMessageAtMs != null -> "Last message ${ago(nowMs, m.status.lastMessageAtMs!!)}"
                else -> "Share a Waze link or a place on the iPhone"
            }
            // While the QR is up (or still leaving) its setup steps need the room; the status line above stays. The
            // detail comes back with a fade once the QR has gone.
            val reveal = rememberRevealProgress(m.revealed)
            val qrUp by remember { derivedStateOf { reveal.value > 0f } }
            AnimatedVisibility(m.publishUrl == null || !(m.revealed || qrUp), enter = motion.fadeIn(Springs.Smooth), exit = ExitTransition.None) {
                BasicText(detail, style = sub(22), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (m.publishUrl == null) return@Column
            Spacer(Modifier.weight(1f))
            // A fade through in place: the button panel fades out, then the QR fades in and settles from 0.96 (smooth);
            // hiding runs it back on the exit token. Both keep their bottom edge where it is, and only the side that
            // is drawn is composed, so the rest state lays out exactly as without the reveal.
            val panelUp by remember { derivedStateOf { reveal.value <= REVEAL_SWAP } }
            val codeUp by remember { derivedStateOf { reveal.value >= REVEAL_SWAP } }
            val scaled = motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING
            Box(Modifier.fillMaxWidth().semantics { this[RevealProgress] = { reveal.value } }, contentAlignment = Alignment.BottomCenter) {
                if (codeUp) {
                    Column(Modifier.revealIn(reveal, scaled), horizontalAlignment = Alignment.CenterHorizontally) {
                        QrCode(m.publishUrl, 280)
                        Spacer(Modifier.height(16.px))
                        SmallPill("Hide", focused && m.revealed, a.hideSetupCode, enabled = m.revealed)
                    }
                }
                if (panelUp) {
                    Column(
                        Modifier.revealOut(reveal).size(280.px, 300.px).background(Tokens.Button, RoundedCornerShape(24.px)).padding(24.px),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.QrCode, 72, ink.silver.copy(alpha = if (m.moving) 0.4f else 0.8f))
                        Spacer(Modifier.height(24.px))
                        Box(
                            Modifier
                                .tap(enabled = !m.moving && !m.revealed, onClick = a.revealSetupCode)
                                .focusRing(focused && !m.revealed, 24)
                                .fillMaxWidth()
                                .height(80.px)
                                .background(if (m.moving) SolidColor(Tokens.Button) else ink.metal, RoundedCornerShape(24.px)),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText("Show setup code", style = text(24, FontWeight.SemiBold, color = if (m.moving) Tokens.Sub else Tokens.OnMetal))
                        }
                        Spacer(Modifier.height(16.px))
                        BasicText(if (m.moving) "When parked" else "Hides after a minute", style = sub(20))
                    }
                }
            }
            Spacer(Modifier.height(16.px))
            // The essential steps, so setup works without the guide. The URL itself is never shown as text.
            SETUP_STEPS.forEach { BasicText(it, style = sub(20), maxLines = 2) }
            Spacer(Modifier.height(6.px))
            BasicText("Full guide: docs/SEND-TO-CAR.md", style = sub(20), maxLines = 1)
        }
    }
}

/** Test hook: where the strategy pill is, in segments (0 = the first; fractional while it slides). Never read by the UI. */
internal val SegmentPosition = SemanticsPropertyKey<() -> Float>("SegmentPosition")

/** The segments' laid-out bounds (px, in the row), for the sliding pill. */
private class SegmentBounds(n: Int) {
    private val left = FloatArray(n)
    private val width = FloatArray(n)

    /** Bumped when a bound changes, so the pill redraws after a relayout. */
    var version by mutableIntStateOf(0)
        private set

    fun set(i: Int, l: Float, w: Float) {
        if (left[i] != l || width[i] != w) {
            left[i] = l
            width[i] = w
            version++
        }
    }

    fun left(i: Int) = left[i]

    /** Left edge and width at fractional segment [p], linear between neighbours (and past the ends, for overshoot). */
    fun leftAt(p: Float) = along(left, p)
    fun widthAt(p: Float) = along(width, p)

    private fun along(a: FloatArray, p: Float): Float {
        if (a.size == 1) return a[0]
        val i = floor(p).toInt().coerceIn(0, a.size - 2)
        return a[i] + (a[i + 1] - a[i]) * (p - i)
    }
}

/**
 * The Waze strategy choice (an iOS segmented control): one metal pill slides from the old choice to the new one on the
 * snappy token, like the rail's pill and the switches (a selection indicator, not a confirmation: critically damped
 * while moving, docs/MOTION.md); each label turns dark as the pill covers it. A quick re-pick glides on with the speed
 * the pill has. The pill and the label tints are drawn from the animated position, so the slide never recomposes. At
 * rest it draws exactly the old per-segment backgrounds: metal for the choice, grey for the others.
 */
@Composable
private fun StrategySegments(strategies: List<WazeStrategy>, preferred: WazeStrategy, moving: Boolean, focusedAt: (Int) -> Boolean, onPick: (WazeStrategy) -> Unit) {
    val motion = LocalMotion.current
    val ink = LocalInk.current
    val target = strategies.indexOf(preferred).coerceAtLeast(0)
    val pos = rememberMotionAnimatable(target.toFloat())
    val latest by rememberUpdatedState(target)
    val policy by rememberUpdatedState(motion)
    // One collector for the control's life: each pick starts its glide in a child after reading the running glide's
    // speed (a cancelled Animatable forgets it), one frame ahead, so a re-pick carries on without a stop.
    LaunchedEffect(pos) {
        snapshotFlow { latest }.collect { t ->
            val v = pos.velocity
            val running = pos.isRunning
            launch { pos.glideTo(t.toFloat(), policy.move(Springs.Snappy, Thresholds.PROGRESS), v, running) }
        }
    }
    val bounds = remember(strategies.size) { SegmentBounds(strategies.size) }
    val probe: () -> Float = remember(pos) { { pos.value } }
    val metal = ink.metal
    val base = if (moving) Tokens.Sub else ink.primary
    Box(
        Modifier
            .semantics { this[SegmentPosition] = probe }
            .drawBehind {
                bounds.version
                val p = pos.value
                val w = bounds.widthAt(p)
                if (w > 0f) drawRoundRect(metal, Offset(bounds.leftAt(p), 0f), Size(w, size.height), CornerRadius(SEGMENT_RADIUS.toFloat()))
            },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.px)) {
            strategies.forEachIndexed { i, s ->
                Box(
                    Modifier
                        .weight(1f)
                        .onPlaced { bounds.set(i, it.positionInParent().x, it.size.width.toFloat()) }
                        .tap(enabled = !moving) { onPick(s) }
                        .focusRing(focusedAt(i), SEGMENT_RADIUS)
                        .height(80.px)
                        .drawBehind {
                            // The grey track, except where the pill is (it shows through from behind).
                            bounds.version
                            val p = pos.value
                            val pl = bounds.leftAt(p) - bounds.left(i)
                            val pr = pl + bounds.widthAt(p)
                            val radius = CornerRadius(SEGMENT_RADIUS.toFloat())
                            if (pr <= 0f || pl >= size.width) {
                                drawRoundRect(Tokens.Button, cornerRadius = radius)
                            } else {
                                clipRect(pl, 0f, pr, size.height, ClipOp.Difference) { drawRoundRect(Tokens.Button, cornerRadius = radius) }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        strategyLabel(s),
                        style = text(22, FontWeight.SemiBold, color = base),
                        color = {
                            bounds.version
                            lerp(base, Tokens.OnMetal, coverage(bounds, i, pos.value))
                        },
                    )
                }
            }
        }
    }
}

private const val SEGMENT_RADIUS = 24

/** How much of segment [i] the pill at [p] covers, 0..1. */
private fun coverage(bounds: SegmentBounds, i: Int, p: Float): Float {
    val w = bounds.widthAt(i.toFloat())
    if (w <= 0f) return if (i == p.roundToInt()) 1f else 0f
    val l = bounds.left(i)
    val pl = bounds.leftAt(p)
    val overlap = minOf(l + w, pl + bounds.widthAt(p)) - maxOf(l, pl)
    return (overlap / w).coerceIn(0f, 1f)
}

/**
 * The picker's check mark: when a device is pinned it pops in (scale 0.8 to 1 on the bouncy token parked, smooth
 * moving) and fades in; unpinned it fades out. Drawn in a layer, so the pop never recomposes.
 */
@Composable
private fun PinCheck(pinned: Boolean, color: Color) {
    val scale = motionScale(if (pinned) 1f else CHECK_FROM_SCALE, Springs.Bouncy, "pin-check-scale")
    val alpha = motionAlpha(if (pinned) 1f else 0f, if (pinned) Springs.Smooth else Springs.Exit, "pin-check-alpha")
    Box(Modifier.size(40.px), contentAlignment = Alignment.Center) {
        Icon(Icons.Check, 30, color, Modifier.motionLayer(alpha = { alpha.value }, scale = { scale.value }))
    }
}

private const val CHECK_FROM_SCALE = 0.8f

/** The iPhone Shortcut setup in three steps (docs/SEND-TO-CAR.md has the full guide). */
internal val SETUP_STEPS = listOf(
    "1. Scan, long-press the link, tap Copy.",
    "2. Paste it in Get Contents of URL (POST).",
    "3. Turn on Show in Share Sheet.",
)

@Composable
private fun SmallPill(label: String, focused: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    Box(
        Modifier.tap(enabled = enabled, onClick = onClick).focusRing(focused, 24).height(80.px).width(160.px).background(Tokens.Button, RoundedCornerShape(24.px)),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = text(24, FontWeight.SemiBold))
    }
}

internal fun strategyLabel(s: WazeStrategy) = when (s) {
    WazeStrategy.ACTIVITY_VIEW -> "Embedded"
    WazeStrategy.FREEFORM -> "Window"
    WazeStrategy.TILE -> "Tile"
}

internal fun handoffText(s: HandoffStatus): String = when (s) {
    HandoffStatus.Idle -> "ready"
    HandoffStatus.NotConfigured -> "not set up in this build"
    HandoffStatus.SignedOut -> "signed out"
    is HandoffStatus.InProgress -> "working (${reasonText(s.reason)})"
    is HandoffStatus.Transferred -> "moved to ${s.deviceName}"
    is HandoffStatus.Skipped -> s.why
    is HandoffStatus.BackingOff -> "rate limited, retrying later"
    is HandoffStatus.Failed -> s.why
}

/** Why a handoff run started, as the owner reads it. */
internal fun reasonText(r: HandoffReason): String = when (r) {
    HandoffReason.BOOT -> "start-up"
    HandoffReason.NETWORK_UP -> "online"
    HandoffReason.IPHONE_USB -> "iPhone cable"
    HandoffReason.IPHONE_BLUETOOTH -> "iPhone Bluetooth"
    HandoffReason.MANUAL -> "manual"
    HandoffReason.CAR_WAKE -> "car on"
    HandoffReason.SCREEN_ON -> "screen on"
}

@Composable
private fun Diag(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.px)) {
        BasicText(label, style = sub(22), modifier = Modifier.width(200.px))
        BasicText(value, style = text(22), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RowItem(r: SettingsRow, focused: Boolean, enabled: Boolean) {
    val ink = LocalInk.current
    Row(
        Modifier.tap(enabled = enabled, onClick = r.onClick).focusRing(focused, 20).fillMaxWidth().height(96.px).padding(horizontal = 8.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(60.px).background(Tokens.Button, RoundedCornerShape(18.px)), contentAlignment = Alignment.Center) {
            Icon(r.icon, 30, ink.silver.copy(alpha = if (enabled) 1f else 0.35f))
        }
        Spacer(Modifier.width(20.px))
        Column(Modifier.weight(1f)) {
            BasicText(r.label, style = text(24, FontWeight.SemiBold, color = if (enabled) ink.primary else Tokens.Sub))
            Spacer(Modifier.height(4.px))
            BasicText(if (enabled) r.subtitle else "When parked", style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!enabled) Icon(Icons.Lock, 28, ink.silver)
    }
}

internal fun speedSourceText(s: SpeedSource): String = when (s) {
    SpeedSource.CAN -> "car (CAN)"
    SpeedSource.GPS -> "GPS"
    SpeedSource.NONE -> "no current speed"
}

internal class SpotifyAccountModel(
    val configured: Boolean,
    val signedIn: Boolean,
    val status: HandoffStatus,
    val moving: Boolean,
    val nextTurn: NextTurn? = null,
    /** The account's Spotify Connect devices for the "this car" picker; null while loading (or not asked for). */
    val devices: List<ConnectDevice>? = null,
    /** Every signed-in account; the connected phone picks the one in use. */
    val accounts: List<SpotifyAccount> = emptyList(),
    /** The phone connected over Bluetooth (its name), if any. */
    val phone: String? = null,
)

internal class SpotifyAccountActions(
    val signIn: () -> Unit,
    val signOut: () -> Unit,
    val handoffNow: () -> Unit,
    /** Pins this car's Connect device; null = automatic matching. */
    val pinDevice: (String?) -> Unit = {},
    val refreshDevices: () -> Unit = {},
    /** Links the connected phone to an account ("Use for <phone>"). */
    val linkPhone: (accountId: String, phone: String) -> Unit = { _, _ -> },
)

/** At most this many account rows (two or three people is the use; A12 caps lists at 6). */
internal const val MAX_ACCOUNT_ROWS = 4

/**
 * What an account row says under the name: its phones, and "other phones" for the first account (the default for a
 * phone linked to none).
 */
internal fun accountDetail(a: SpotifyAccount, isDefault: Boolean): String {
    val phones = a.phones.joinToString(", ")
    return when {
        isDefault && phones.isEmpty() -> "Every phone"
        isDefault -> "$phones · other phones"
        phones.isEmpty() -> "No phone yet: connect theirs, then Use for"
        else -> phones
    }
}

/**
 * True when [phone] is connected but not linked to [a], so the row offers "Use for <phone>". "Phone" is the car
 * area's placeholder until the real name arrives: never offered.
 */
internal fun offersLink(a: SpotifyAccount, phone: String?): Boolean =
    !phone.isNullOrBlank() && phone.trim() != "Phone" && a.phones.none { it.trim().equals(phone.trim(), ignoreCase = true) }

/** At most this many rows in the device picker, "Automatic" included (A12: lists are capped at 6 rows). */
internal const val MAX_DEVICE_ROWS = 6

/**
 * The picker's rows: "Automatic" (id null) first, then the account's devices, this unit's first, capped at
 * [MAX_DEVICE_ROWS]. A pinned device is always kept even if it would fall past the cap.
 */
internal fun deviceRows(devices: List<ConnectDevice>): List<ConnectDevice?> {
    val sorted = devices.sortedWith(compareByDescending<ConnectDevice> { it.isPinned }.thenByDescending { it.isThisUnit }.thenByDescending { it.isActive })
    return listOf<ConnectDevice?>(null) + sorted.take(MAX_DEVICE_ROWS - 1)
}

/** The list after the owner pins [id] (null = automatic), shown at once; the next refresh confirms it. */
internal fun pinnedLocally(devices: List<ConnectDevice>, id: String?): List<ConnectDevice> =
    devices.map { d -> d.copy(isPinned = d.id == id, isThisUnit = if (id != null) d.id == id else d.isThisUnit) }

private const val ACCOUNT_W = 1000
private val PICKER_X = Tokens.CONTENT_X + ACCOUNT_W + Tokens.GAP
private val PICKER_W = Tokens.CONTENT_RIGHT - PICKER_X

/**
 * "This car in Spotify Connect" (D4, SPEC section 5): pin the device the handoff moves playback to, or leave it on
 * automatic matching. Parked only. [focusedAt] 0 is the Refresh button, 1.. the rows.
 */
@Composable
private fun ConnectPicker(m: SpotifyAccountModel, rows: List<ConnectDevice?>, focusedAt: (Int) -> Boolean, a: SpotifyAccountActions, modifier: Modifier) {
    val ink = LocalInk.current
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(80.px), verticalAlignment = Alignment.CenterVertically) {
                BasicText("This car in Spotify Connect", style = text(26, FontWeight.SemiBold), modifier = Modifier.weight(1f), maxLines = 1)
                if (!m.moving) SmallPill("Refresh", focusedAt(0), a.refreshDevices)
            }
            Spacer(Modifier.height(8.px))
            when {
                m.moving -> BasicText("Choose when parked.", style = sub(22))
                m.devices == null -> BasicText("Looking for devices…", style = sub(22))
                else -> Column(Modifier.weight(1f).fillMaxWidth().iosList(rememberScrollState())) {
                    rows.forEachIndexed { i, d ->
                        val pinned = if (d == null) m.devices.none { it.isPinned } else d.isPinned
                        Row(
                            Modifier
                                .tap { a.pinDevice(d?.id) }
                                .focusRing(focusedAt(i + 1), 20)
                                .fillMaxWidth()
                                .height(80.px)
                                .padding(horizontal = 12.px),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PinCheck(pinned, ink.primary)
                            Spacer(Modifier.width(12.px))
                            Column(Modifier.weight(1f)) {
                                BasicText(d?.name ?: "Automatic", style = text(24, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val detail = when {
                                    d == null -> "Find this unit by its name"
                                    d.isThisUnit -> "${d.type} · this car"
                                    d.isActive -> "${d.type} · playing"
                                    else -> d.type
                                }
                                BasicText(detail, style = sub(20), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (m.devices.isEmpty()) {
                        Spacer(Modifier.height(12.px))
                        BasicText("No devices online. Open Spotify here or on the phone, then Refresh.", style = sub(22), maxLines = 2)
                    }
                }
            }
        }
    }
}

/** One signed-in account: a check on the one in use, its phones, and "Use for <phone>" when [phone] is offered. */
@Composable
private fun AccountRow(acc: SpotifyAccount, isDefault: Boolean, phone: String?, focused: Boolean, onLink: () -> Unit) {
    val ink = LocalInk.current
    Row(Modifier.fillMaxWidth().height(84.px), verticalAlignment = Alignment.CenterVertically) {
        PinCheck(acc.isActive, ink.primary)
        Spacer(Modifier.width(12.px))
        Column(Modifier.weight(1f)) {
            BasicText(acc.name, style = text(26, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicText(
                (if (acc.isActive) "In use · " else "") + accountDetail(acc, isDefault),
                style = sub(20),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (phone != null) {
            Spacer(Modifier.width(16.px))
            Box(
                Modifier
                    .tap(onClick = onLink)
                    .focusRing(focused, 24)
                    .height(64.px)
                    .widthIn(max = 380.px)
                    .background(Tokens.Button, RoundedCornerShape(20.px))
                    .padding(horizontal = 24.px),
                contentAlignment = Alignment.Center,
            ) {
                BasicText("Use for $phone", style = text(22, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Spotify sign-in for the handoff (D4). Sign-in needs the keyboard, so it is only offered when parked (A12). */
@Composable
internal fun SpotifyAccountPage(m: SpotifyAccountModel, a: SpotifyAccountActions) {
    val focus = LocalKnobFocus.current
    val buttons = buildList {
        if (m.configured && !m.signedIn) add(Triple("Sign in", !m.moving, a.signIn))
        if (m.signedIn) add(Triple("Continue from phone now", true, a.handoffNow))
        if (m.signedIn) add(Triple("Add account", !m.moving, a.signIn))
        if (m.signedIn) add(Triple("Sign out", true, a.signOut))
    }
    // Linking a phone is a setting: parked only, like the device picker (A12).
    val accountRows = m.accounts.take(MAX_ACCOUNT_ROWS)
    val links = if (m.moving) emptyList() else accountRows.filter { offersLink(it, m.phone) }
    // The device picker is for when parked (A12) and needs the account.
    val picker = m.configured && m.signedIn
    val rows = if (picker && !m.moving) m.devices?.let(::deviceRows).orEmpty() else emptyList()
    val refreshSlot = if (picker && !m.moving) 1 else 0
    // Knob order: the buttons, the "Use for" pills, then the picker (Refresh, rows).
    val beforePicker = buttons.size + links.size
    BindKnobFocus(beforePicker + refreshSlot + rows.size) { i ->
        when {
            i < buttons.size -> buttons[i].takeIf { it.second }?.third?.invoke()
            i < beforePicker -> m.phone?.let { phone -> a.linkPhone(links[i - buttons.size].id, phone) }
            i < beforePicker + refreshSlot -> a.refreshDevices()
            else -> a.pinDevice(rows[i - beforePicker - refreshSlot]?.id)
        }
    }
    // In a Box: the page root gets tight full-screen constraints, which would override the card's size.
    Box(Modifier.fillMaxSize()) {
        if (picker) {
            ConnectPicker(
                m,
                rows,
                focusedAt = { focus.isFocused(beforePicker + it) },
                a,
                Modifier.offset(PICKER_X.px, Tokens.PAD.px).size(PICKER_W.px, Tokens.USABLE_H.px),
            )
        }
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(ACCOUNT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().height(88.px), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Spotify, 56, Tokens.SpotifyGreen)
                    Spacer(Modifier.width(20.px))
                    BasicText(if (m.accounts.size > 1) "Spotify accounts" else "Spotify account", style = text(34, FontWeight.SemiBold), modifier = Modifier.weight(1f))
                    NextTurnChipEnd(m.nextTurn, maxWidth = 420)
                }
                Spacer(Modifier.height(20.px))
                val status = when {
                    !m.configured -> "Spotify isn't set up in this build (no client id)."
                    !m.signedIn -> "Sign in once so music you play on your iPhone moves to the car when you get in."
                    m.accounts.size > 1 -> "The connected phone picks the account. Handoff: ${handoffText(m.status)}"
                    else -> "Signed in. Handoff: ${handoffText(m.status)}"
                }
                BasicText(status, style = text(26), maxLines = if (accountRows.isEmpty()) 3 else 2)
                if (accountRows.isNotEmpty()) {
                    Spacer(Modifier.height(16.px))
                    accountRows.forEachIndexed { i, acc ->
                        val link = links.indexOf(acc).takeIf { it >= 0 }
                        AccountRow(acc, isDefault = i == 0, phone = m.phone.takeIf { link != null }, focused = link != null && focus.isFocused(buttons.size + link)) {
                            m.phone?.let { a.linkPhone(acc.id, it) }
                        }
                    }
                }
                if (m.moving && m.configured && !m.signedIn) {
                    Spacer(Modifier.height(12.px))
                    BasicText("Sign in when parked (it needs the keyboard).", style = sub(22))
                }
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
                    buttons.forEachIndexed { i, (label, enabled, onClick) ->
                        val metal = i == 0 && enabled
                        Box(
                            Modifier
                                .tap(enabled, onClick = onClick)
                                .focusRing(focus.isFocused(i), 24)
                                .height(88.px)
                                .background(if (metal) LocalInk.current.metal else SolidColor(Tokens.Button), RoundedCornerShape(24.px))
                                .padding(horizontal = 36.px),
                            contentAlignment = Alignment.Center,
                        ) {
                            val color = if (metal) Tokens.OnMetal else if (enabled) LocalInk.current.primary else Tokens.Sub
                            BasicText(label, style = text(26, FontWeight.SemiBold, color = color))
                        }
                    }
                }
            }
        }
    }
}
