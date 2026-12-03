package app.clahome.system.diag

import app.clahome.core.CallState
import app.clahome.core.ConnectionKind
import app.clahome.core.HandoffStatus
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.RelayState
import app.clahome.core.SourceHealth
import app.clahome.core.SpeedSource
import app.clahome.core.VisualizerMode
import app.clahome.core.WazeStrategy
import java.util.Locale

/**
 * Whether the secret Send-to-CLA setup QR may be on screen (docs/CAR-TEST.md: deploy/collect.sh refuses a screenshot
 * unless this is [HIDDEN]).
 */
enum class SetupCodeExposure {
    /** Not on screen: Settings isn't in front, or the relay has no topic (no QR exists), or the UI reported it hidden. */
    HIDDEN,

    /** Settings is in front with a QR available, and the UI doesn't report whether it is revealed: assume it may be. */
    POSSIBLE,

    /** The UI reported the setup QR on screen. */
    REVEALED,
}

/**
 * Everything the service dump prints (`adb shell dumpsys activity service app.clahome/.system.CarCoreService`).
 * Only enums, numbers, package names and our own fixed texts: never a name, a phone number, a location, a street, a
 * track title, the Send-to-CLA topic or URL. Free texts that come from other code ([wazeLastError], [wazeEvents],
 * [stockServiceProblem], [carDetail]) pass through [DiagnosticsDump.scrub] before they are printed.
 */
data class DiagnosticsSnapshot(
    val versionName: String,
    val versionCode: Long,
    val buildType: String,
    /** "system", "system+update" (a /data update of the /system app), "data" (not a system app) or "unknown". */
    val install: String,
    val sdk: Int,
    /** Package versions by short name (waze, spotify, zlink, stock, webview); null = not installed. */
    val otherVersions: Map<String, String?>,
    val canboxVersion: String?,
    val deviceUptimeMs: Long,
    val processUptimeMs: Long,
    val car: SourceHealth,
    val carStale: Boolean,
    val carHasData: Boolean,
    val nowMs: Long,
    /** null = not computed (`--no-frames`) or the log couldn't be read; see [framesError]. */
    val frames: CanFrameStats.Result?,
    val framesError: String? = null,
    val speedSource: SpeedSource,
    val speedKmh: Int,
    val moving: Boolean,
    val night: Boolean,
    val standby: Boolean,
    val standbyRestored: Boolean,
    val homeVisible: Boolean,
    val page: Page?,
    val overlayVisible: OverlayEvent?,
    val overlayWaiting: List<OverlayEvent>,
    val overlaySuppressed: Boolean,
    val wazePreferred: WazeStrategy,
    val wazeActive: WazeStrategy?,
    val wazeStrategy: WazeStrategy,
    val wazeLastError: String?,
    val wazeEvents: List<String>,
    val nextTurnShown: Boolean,
    val relayState: RelayState,
    val mediaPackage: String?,
    val mediaPlaying: Boolean?,
    val visualizer: VisualizerMode,
    val handoff: HandoffStatus,
    val call: CallState,
    val phoneConnected: Boolean,
    val connection: ConnectionKind,
    val internet: Boolean,
    val crashCount: Int,
    val safeMode: Boolean,
    val stockServiceProblem: String?,
    val setupCode: SetupCodeExposure,
)

/**
 * The service dump's text (docs/CAR-TEST.md "What the dump says"). One `key: value` per line, so deploy/collect.sh can
 * grep it; keys are stable. Pure: tested on the JVM (`DiagnosticsDumpTest`), including that no PII or secret can get
 * through.
 */
object DiagnosticsDump {

    const val HEADER = "CLA Home diagnostics v1 (no PII, no secrets)"

    /**
     * @param secrets exact strings that must never be printed (the publish URL); each and its last path segment (the
     *   topic) are cut from every free text before the generic rules run.
     */
    fun format(s: DiagnosticsSnapshot, secrets: List<String> = emptyList()): String = buildString {
        fun line(key: String, value: Any?) {
            append(key).append(": ").append(value?.toString() ?: "-").append('\n')
        }
        fun free(text: String?) = scrub(text, secrets)

        append(HEADER).append('\n')
        line("app.version", "${s.versionName} (${s.versionCode})")
        line("app.build", s.buildType)
        line("app.install", s.install)
        line("app.sdk", s.sdk)
        line("versions", s.otherVersions.entries.joinToString(" ") { (k, v) -> "$k=${v?.let(::cleanVersion) ?: "none"}" })
        line("canbox.version", s.canboxVersion?.let(::cleanVersion))
        line("uptime.device", duration(s.deviceUptimeMs))
        line("uptime.process", duration(s.processUptimeMs))

        line("car.source", "${s.car.source} ${s.car.status.name.lowercase(Locale.ROOT)}")
        line("car.fps", s.car.framesPerSecond?.let { fmt1(it) })
        line("car.lastFrameAge", s.car.lastFrameAtMs?.let { seconds(s.nowMs - it) })
        line("car.restarts", s.car.restarts)
        line("car.detail", free(s.car.detail))
        line("car.hasData", s.carHasData)
        line("car.stale", s.carStale)
        val f = s.frames
        if (f == null) {
            line("car.frames", "unavailable" + (s.framesError?.let { " (${free(it)})" } ?: ""))
        } else {
            line(
                "car.frames",
                "window ${f.windowMs / 1000} s, log covers ${f.coveredMs / 1000} s, total ${fmt2(f.totalPerSecond)}/s, " +
                    "invalid ${f.invalid}, foreign ${f.foreign}",
            )
            for (t in f.types) {
                line("car.frame.${hex(t.type)}", "${fmt2(t.perSecond)}/s, last ${seconds(t.lastAgeMs)} ago, n=${t.count}")
            }
        }

        line("speed.source", s.speedSource)
        line("speed.kmh", s.speedKmh)
        line("speed.moving", s.moving)
        line("lockouts", if (s.moving) "on" else "off")
        line("night", s.night)
        line("power.standby", "${s.standby}${if (s.standbyRestored) "" else " (not restored yet)"}")
        line("home.visible", s.homeVisible)
        line("home.page", s.page)

        line("overlay.visible", s.overlayVisible?.let(::overlayType))
        line("overlay.waiting", s.overlayWaiting.joinToString(", ") { overlayType(it) }.ifEmpty { "-" })
        line("overlay.suppressed", s.overlaySuppressed)

        line("waze.strategy", s.wazeStrategy)
        line("waze.preferred", s.wazePreferred)
        line("waze.active", s.wazeActive ?: "none")
        line("waze.lastError", free(s.wazeLastError))
        s.wazeEvents.takeLast(MAX_WAZE_EVENTS).forEach { line("waze.event", free(it)) }
        line("nextTurn", if (s.nextTurnShown) "shown" else "none")

        line("relay.state", s.relayState)
        line("media.package", s.mediaPackage?.takeIf(::isPackageName))
        line("media.playing", s.mediaPlaying)
        line("visualizer", s.visualizer)
        line("handoff", handoffType(s.handoff))
        line("call", callType(s.call))
        line("phone.connected", s.phoneConnected)
        line("connectivity", "${s.connection} internet=${s.internet}")

        line("crashGuard.count", s.crashCount)
        line("crashGuard.safeMode", s.safeMode)
        line("stockService", s.stockServiceProblem?.let { "problem: ${free(it)}" } ?: "ok")
        line("setupCode", s.setupCode.name.lowercase(Locale.ROOT))
    }

    private const val MAX_WAZE_EVENTS = 10
    private const val MAX_FREE = 160

    private val URL = Regex("""[A-Za-z][A-Za-z0-9+.-]*://\S*""")
    private val NUMBER = Regex("""\+?\d[\d ().-]{5,}\d""")

    /** Long mixed letter-and-digit tokens: ids, keys, topics. */
    private val TOKEN = Regex("""(?=[A-Za-z0-9_-]*\d)(?=[A-Za-z0-9_-]*[A-Za-z])[A-Za-z0-9_-]{20,}""")
    private val EMAIL = Regex("""\S+@\S+""")

    /**
     * Makes a free text from other code safe to print: one line, at most 160 chars, the [secrets] (and each one's last
     * path segment) cut out exactly, then URLs, e-mail addresses, phone-number-like digit runs (7+ digits) and long
     * id-like tokens replaced. null becomes "-".
     */
    fun scrub(text: String?, secrets: List<String> = emptyList()): String {
        if (text == null) return "-"
        var out = text.replace('\n', ' ').replace('\r', ' ')
        for (secret in secrets) {
            if (secret.length < 8) continue
            out = out.replace(secret, "<secret>")
            val tail = secret.trimEnd('/').substringAfterLast('/')
            if (tail.length >= 8) out = out.replace(tail, "<secret>")
        }
        out = URL.replace(out, "<url>")
        out = EMAIL.replace(out, "<email>")
        out = NUMBER.replace(out, "<num>")
        out = TOKEN.replace(out, "<id>")
        return if (out.length > MAX_FREE) out.take(MAX_FREE) + "…" else out
    }

    /** The overlay's type only: never its content (a call's name or number, a warning text). R8-proof (no class names). */
    fun overlayType(e: OverlayEvent): String = when (e) {
        is OverlayEvent.SafetyAlert -> "SAFETY_ALERT(" + e.issues.joinToString("+") { it.name } + ")"
        is OverlayEvent.Call -> "CALL(" + callType(e.call) + ")"
        is OverlayEvent.Warning -> "WARNING(" + e.kind.name + ")"
        is OverlayEvent.ClimateFeedback -> "CLIMATE"
        is OverlayEvent.VolumeFeedback -> "VOLUME"
    }

    fun callType(c: CallState): String = when (c) {
        CallState.Idle -> "idle"
        is CallState.Ringing -> "ringing"
        is CallState.Dialing -> "dialing"
        is CallState.Active -> "active"
    }

    /** The handoff state only (a device name or a reason text from Spotify is not printed). */
    fun handoffType(h: HandoffStatus): String = when (h) {
        HandoffStatus.Idle -> "idle"
        HandoffStatus.NotConfigured -> "not-configured"
        HandoffStatus.SignedOut -> "signed-out"
        is HandoffStatus.InProgress -> "in-progress(${h.reason.name})"
        is HandoffStatus.Transferred -> "transferred"
        is HandoffStatus.Skipped -> "skipped"
        is HandoffStatus.BackingOff -> "backing-off"
        is HandoffStatus.Failed -> "failed"
    }

    private val PACKAGE = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    private fun isPackageName(p: String) = p.length <= 100 && PACKAGE.matches(p)

    /** Version strings are short and plain; anything else is cut down to its safe characters. */
    private fun cleanVersion(v: String): String = v.filter { it.isLetterOrDigit() || it in "._-+ " }.take(40).trim()

    fun hex(type: Int): String = String.format(Locale.ROOT, "0x%02x", type)

    private fun fmt1(v: Float) = String.format(Locale.ROOT, "%.1f", v)

    private fun fmt2(v: Float) = String.format(Locale.ROOT, "%.2f", v)

    /** "0.4 s", "12.0 s", "3 min", "2 h". */
    fun seconds(ms: Long): String {
        val m = ms.coerceAtLeast(0L)
        return when {
            m < 60_000L -> String.format(Locale.ROOT, "%.1f s", m / 1000f)
            m < 3_600_000L -> "${m / 60_000L} min"
            else -> "${m / 3_600_000L} h"
        }
    }

    /** "1h 02m 03s". */
    fun duration(ms: Long): String {
        val s = (ms.coerceAtLeast(0L)) / 1000L
        return String.format(Locale.ROOT, "%dh %02dm %02ds", s / 3600, (s % 3600) / 60, s % 60)
    }
}
