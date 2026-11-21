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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import app.clahome.core.ConnectDevice
import app.clahome.core.DataUsage
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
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
import app.clahome.ui.components.ControlButton
import app.clahome.ui.components.Figures
import app.clahome.ui.components.NextTurnChip
import app.clahome.ui.components.ProgressBar
import app.clahome.ui.components.QrCode
import app.clahome.ui.components.SegmentButton
import app.clahome.ui.components.focusRing
import app.clahome.ui.components.tap
import app.clahome.ui.theme.Icon
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Radius
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.bodyStyle
import app.clahome.ui.theme.px
import app.clahome.ui.theme.secondaryStyle
import app.clahome.ui.theme.titleStyle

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
private val ABOUT_W = Tokens.SCREEN_W - Tokens.PAD - ABOUT_X

/** Relay state as the owner reads it, and its status colour. */
internal fun relayText(s: RelayState): Pair<String, Color> = when (s) {
    RelayState.DISABLED -> "Not set up" to Tokens.Sub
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

/**
 * The car data source line for diagnostics (E6): status, frame rate, age of the last frame, restarts, as a plain
 * comma-separated phrase (DESIGN-v3: no middle dots).
 */
internal fun carDataText(h: SourceHealth, nowMs: Long): String = buildList {
    add("${h.source} ${h.status.name.lowercase()}")
    h.framesPerSecond?.let { add("%.1f frames/s".format(java.util.Locale.UK, it)) }
    add("last frame " + (h.lastFrameAtMs?.let { ago(nowMs, it) } ?: "never"))
    if (h.restarts > 0) add(if (h.restarts == 1) "1 restart" else "${h.restarts} restarts")
}.joinToString(", ")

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
        // The title sits level with the other cards' titles (top padding 32); the next-turn chip, when shown, hangs
        // beside it.
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(SETTINGS_W.px, Tokens.USABLE_H.px), padding = 24, paddingTop = 32) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 8.px)) {
                    BasicText("Settings", style = titleStyle(), modifier = Modifier.weight(1f))
                    m.nextTurn?.let { NextTurnChip(it, maxWidth = 380) }
                }
                Spacer(Modifier.height(12.px))
                rows.forEachIndexed { i, r -> RowItem(r, focus.isFocused(i), r.enabled(m.moving)) }
            }
        }
        SendToCarCard(send, m.nowMs, focus.isFocused(rows.size), a, Modifier.offset(SEND_X.px, Tokens.PAD.px).size(SEND_W.px, Tokens.USABLE_H.px))
        ClaCard(Modifier.offset(ABOUT_X.px, Tokens.PAD.px).size(ABOUT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxSize()) {
                BasicText("About and diagnostics", style = titleStyle())
                Spacer(Modifier.height(12.px))
                Diag("Car data", carDataText(m.carHealth, m.nowMs))
                m.stockProblem?.let { Diag("Stock service", it) }
                Diag("CAN box", m.canboxVersion ?: "unknown")
                Diag("Speed from", speedSourceText(m.speedSource))
                Diag("Waze panel", "${m.waze.active?.let(::strategyLabel) ?: "starting"} (preferred ${strategyLabel(m.waze.preferred)})")
                m.waze.lastError?.let { Diag("Waze error", it) }
                Diag("Visualiser", m.visualizer.name.lowercase())
                Diag("Spotify handoff", handoffText(m.handoff))
                Diag("Version", m.versionName)
                Spacer(Modifier.weight(1f))
                SimData(m.dataUsage, focus.isFocused(rows.size + revealSlot), m.moving, a)
                Spacer(Modifier.height(18.px))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText("Waze panel strategy", style = secondaryStyle())
                    if (m.moving) {
                        Spacer(Modifier.width(16.px))
                        Icon(Icons.Lock, 22, Tokens.Sub)
                        Spacer(Modifier.width(8.px))
                        BasicText("When parked", style = secondaryStyle())
                    }
                }
                Spacer(Modifier.height(12.px))
                Row(horizontalArrangement = Arrangement.spacedBy(16.px)) {
                    strategies.forEachIndexed { i, s ->
                        // The chosen strategy: the selected surface, not metal (DESIGN-v3).
                        SegmentButton(
                            strategyLabel(s),
                            selected = m.waze.preferred == s,
                            modifier = Modifier.weight(1f),
                            focused = focus.isFocused(strategyBase + i),
                            enabled = !m.moving,
                        ) { a.onWazeStrategy(s) }
                    }
                }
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
            BasicText("SIM data this month", style = secondaryStyle())
            Spacer(Modifier.height(4.px))
            Figures(text, bodyStyle(bold = true, color = if (u == null) Tokens.Sub else color))
        }
        if (u != null) {
            val label = u.limitBytes?.let { "Limit ${formatBytes(it)}" } ?: "No limit"
            ControlButton(label, Modifier.width(200.px), focused = focused, enabled = !moving) { a.setDataLimit(nextDataLimit(u.limitBytes)) }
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
    ClaCard(modifier) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.Start) {
            BasicText("Send to CLA", style = titleStyle())
            Spacer(Modifier.height(16.px))
            val (label, color) = relayText(if (m.publishUrl == null) RelayState.DISABLED else m.status.state)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.px).background(color, CircleShape))
                Spacer(Modifier.width(12.px))
                BasicText(label, style = bodyStyle(), maxLines = 1)
            }
            // While the QR is up its setup steps need the room; the status line above stays.
            if (!m.revealed || m.publishUrl == null) {
                Spacer(Modifier.height(8.px))
                val lines = sendToCarDetail(m, nowMs)
                lines.forEach { BasicText(it, style = secondaryStyle(), maxLines = if (lines.size == 1) 3 else 1, overflow = TextOverflow.Ellipsis) }
            }
            if (m.publishUrl == null) return@Column
            Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (m.revealed) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        QrCode(m.publishUrl, 280)
                        Spacer(Modifier.height(16.px))
                        SmallPill("Hide", focused, a.hideSetupCode)
                    }
                } else {
                    // No box around it (DESIGN-v3): the code icon, the button and its hint, on the panel.
                    Column(Modifier.width(300.px), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.QrCode, 72, ink.silver.copy(alpha = if (m.moving) 0.4f else 0.8f))
                        Spacer(Modifier.height(24.px))
                        ControlButton(
                            "Show setup code",
                            Modifier.fillMaxWidth(),
                            icon = if (m.moving) Icons.Lock else null,
                            focused = focused,
                            enabled = !m.moving,
                            onClick = a.revealSetupCode,
                        )
                        Spacer(Modifier.height(12.px))
                        BasicText(if (m.moving) "When parked" else "Hides after a minute", style = secondaryStyle())
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            // The essential steps, so setup works without the guide. The URL itself is never shown as text.
            Column(verticalArrangement = Arrangement.spacedBy(6.px)) {
                SETUP_STEPS.forEach { BasicText(it, style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/**
 * The status detail under the relay state, one item per line (DESIGN-v3: no middle dots): while it's off, why (the
 * relay's own reason, with the topic redacted) or how to turn it on; the last error; or the last route and when.
 */
internal fun sendToCarDetail(m: SendToCarModel, nowMs: Long): List<String> = when {
    m.publishUrl == null || m.status.state == RelayState.DISABLED ->
        listOf(m.status.lastError?.let { redactTopic(it, m.publishUrl) } ?: RELAY_SETUP_HINT)
    m.status.state == RelayState.OFFLINE && m.status.lastError != null -> listOf(redactTopic(m.status.lastError, m.publishUrl))
    m.lastRoute != null -> listOf("Last route ${ago(nowMs, m.lastRoute.receivedAtMs)}", m.lastRoute.label)
    m.status.lastMessageAtMs != null -> listOf("Last message ${ago(nowMs, m.status.lastMessageAtMs)}")
    else -> listOf("Share a Waze link or a place on the iPhone")
}

/** How to turn the relay on (REQUIREMENTS C6: the topic is provisioned on the unit, never built into the APK). */
internal const val RELAY_SETUP_HINT = "Run deploy/provision-ntfy.sh to turn it on (docs/SEND-TO-CAR.md)"

/** The iPhone Shortcut setup in three steps, one line each (docs/SEND-TO-CAR.md has the full guide). */
internal val SETUP_STEPS = listOf(
    "1. Scan the code and copy the link.",
    "2. Paste it in Get Contents of URL.",
    "3. Turn on Show in Share Sheet.",
)

@Composable
private fun SmallPill(label: String, focused: Boolean, onClick: () -> Unit) {
    ControlButton(label, Modifier.width(160.px), focused = focused, onClick = onClick)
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

/** One diagnostics line: a graphite label and its value, both secondary size, so the card holds them all. */
@Composable
private fun Diag(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.px)) {
        BasicText(label, style = secondaryStyle(), modifier = Modifier.width(196.px), maxLines = 1)
        BasicText(value, style = secondaryStyle(color = LocalInk.current.primary), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A settings row: a bare icon and two lines, like the Media sources (no tile behind the icon). */
@Composable
private fun RowItem(r: SettingsRow, focused: Boolean, enabled: Boolean) {
    val ink = LocalInk.current
    Row(
        Modifier.tap(enabled = enabled, onClick = r.onClick).focusRing(focused, Radius.CONTROL).fillMaxWidth().height(96.px).padding(horizontal = 14.px),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(r.icon, 34, ink.silver.copy(alpha = if (enabled) 1f else 0.4f))
        Spacer(Modifier.width(16.px))
        Column(Modifier.weight(1f)) {
            BasicText(r.label, style = bodyStyle(bold = true, color = if (enabled) ink.primary else Tokens.Sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.px))
            BasicText(if (enabled) r.subtitle else "When parked", style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
)

internal class SpotifyAccountActions(
    val signIn: () -> Unit,
    val signOut: () -> Unit,
    val handoffNow: () -> Unit,
    /** Pins this car's Connect device; null = automatic matching. */
    val pinDevice: (String?) -> Unit = {},
    val refreshDevices: () -> Unit = {},
)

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

/** A picker row's second line: what the device is, or that it's this car or the one playing. */
internal fun deviceDetail(d: ConnectDevice?): String = when {
    d == null -> "Finds this car by its name"
    d.isThisUnit -> "This car"
    d.isActive -> "Playing now"
    else -> d.type
}

/** The list after the owner pins [id] (null = automatic), shown at once; the next refresh confirms it. */
internal fun pinnedLocally(devices: List<ConnectDevice>, id: String?): List<ConnectDevice> =
    devices.map { d -> d.copy(isPinned = d.id == id, isThisUnit = if (id != null) d.id == id else d.isThisUnit) }

private const val ACCOUNT_W = 1000
private val PICKER_X = Tokens.CONTENT_X + ACCOUNT_W + Tokens.GAP
private val PICKER_W = Tokens.SCREEN_W - Tokens.PAD - PICKER_X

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
                BasicText("This car in Spotify Connect", style = titleStyle(), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!m.moving) SmallPill("Refresh", focusedAt(0), a.refreshDevices)
            }
            Spacer(Modifier.height(8.px))
            when {
                m.moving -> BasicText("Choose when parked.", style = bodyStyle(color = Tokens.Sub))
                m.devices == null -> BasicText("Looking for devices…", style = bodyStyle(color = Tokens.Sub))
                else -> {
                    rows.forEachIndexed { i, d ->
                        val pinned = if (d == null) m.devices.none { it.isPinned } else d.isPinned
                        Row(
                            Modifier
                                .tap { a.pinDevice(d?.id) }
                                .focusRing(focusedAt(i + 1), Radius.CONTROL)
                                .fillMaxWidth()
                                .height(80.px)
                                .padding(horizontal = 12.px),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(40.px), contentAlignment = Alignment.Center) {
                                if (pinned) Icon(Icons.Check, 30, ink.primary)
                            }
                            Spacer(Modifier.width(12.px))
                            Column(Modifier.weight(1f)) {
                                BasicText(d?.name ?: "Automatic", style = bodyStyle(bold = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                BasicText(deviceDetail(d), style = secondaryStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (m.devices.isEmpty()) {
                        Spacer(Modifier.height(12.px))
                        BasicText("No devices online. Open Spotify here or on your iPhone, then tap Refresh.", style = secondaryStyle(), maxLines = 2)
                    }
                }
            }
        }
    }
}

/** Spotify sign-in for the handoff (D4). Sign-in needs the keyboard, so it is only offered when parked (A12). */
@Composable
internal fun SpotifyAccountPage(m: SpotifyAccountModel, a: SpotifyAccountActions) {
    val focus = LocalKnobFocus.current
    val buttons = buildList {
        if (m.configured && !m.signedIn) add(Triple("Sign in to Spotify", !m.moving, a.signIn))
        if (m.signedIn) add(Triple("Continue from iPhone now", true, a.handoffNow))
        if (m.signedIn) add(Triple("Sign out", true, a.signOut))
    }
    // The device picker is for when parked (A12) and needs the account.
    val picker = m.configured && m.signedIn
    val rows = if (picker && !m.moving) m.devices?.let(::deviceRows).orEmpty() else emptyList()
    val refreshSlot = if (picker && !m.moving) 1 else 0
    BindKnobFocus(buttons.size + refreshSlot + rows.size) { i ->
        when {
            i < buttons.size -> buttons[i].takeIf { it.second }?.third?.invoke()
            i < buttons.size + refreshSlot -> a.refreshDevices()
            else -> a.pinDevice(rows[i - buttons.size - refreshSlot]?.id)
        }
    }
    // In a Box: the page root gets tight full-screen constraints, which would override the card's size.
    Box(Modifier.fillMaxSize()) {
        if (picker) {
            ConnectPicker(
                m,
                rows,
                focusedAt = { focus.isFocused(buttons.size + it) },
                a,
                Modifier.offset(PICKER_X.px, Tokens.PAD.px).size(PICKER_W.px, Tokens.USABLE_H.px),
            )
        }
        ClaCard(Modifier.offset(Tokens.CONTENT_X.px, Tokens.PAD.px).size(ACCOUNT_W.px, Tokens.USABLE_H.px)) {
            Column(Modifier.fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().height(88.px), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Spotify, 56, Tokens.SpotifyGreen)
                    Spacer(Modifier.width(20.px))
                    BasicText("Spotify account", style = titleStyle(), modifier = Modifier.weight(1f))
                    m.nextTurn?.let { NextTurnChip(it, maxWidth = 420) }
                }
                Spacer(Modifier.height(20.px))
                val status = when {
                    !m.configured -> "Spotify isn't set up in this build. Add the Spotify client ID on the Mac and rebuild."
                    !m.signedIn -> "Sign in once so music you play on your iPhone moves to the car when you get in."
                    else -> "Signed in. Handoff: ${handoffText(m.status)}"
                }
                BasicText(status, style = bodyStyle(), maxLines = 3)
                if (m.moving && m.configured && !m.signedIn) {
                    Spacer(Modifier.height(12.px))
                    BasicText("Sign in when parked: it needs the keyboard.", style = secondaryStyle())
                }
                Spacer(Modifier.weight(1f))
                // Plain controls, none metal (DESIGN-v3: metal only on play and the active rail item).
                Row(horizontalArrangement = Arrangement.spacedBy(24.px)) {
                    buttons.forEachIndexed { i, (label, enabled, onClick) ->
                        // Locked (sign-in while moving) shows the lock like the other locked primary actions.
                        ControlButton(label, icon = if (enabled) null else Icons.Lock, height = 88, focused = focus.isFocused(i), enabled = enabled, onClick = onClick)
                    }
                }
            }
        }
    }
}
