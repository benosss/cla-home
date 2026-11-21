package app.clahome.system.diag

import app.clahome.core.CallState
import app.clahome.core.ConnectionKind
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.RelayState
import app.clahome.core.SafetyIssue
import app.clahome.core.SourceHealth
import app.clahome.core.SpeedSource
import app.clahome.core.VisualizerMode
import app.clahome.core.WarningKind
import app.clahome.core.WazeStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The service dump's text (docs/CAR-TEST.md): stable keys for deploy/collect.sh, and never any PII or secret. */
class DiagnosticsDumpTest {

    // Fakes only: never the real topic or anyone's real details.
    private val topic = "fake_topic_for_tests_0123456789a"
    private val url = "https://ntfy.sh/$topic"
    private val name = "Jane Fakename"
    private val number = "+44 7700 900999"
    private val street = "Fake Street"
    private val title = "Fake Song Title"

    private fun snapshot(
        call: CallState = CallState.Active(name, number, 1_000L),
        wazeLastError: String? = "ACTIVITY_VIEW: no display",
        wazeEvents: List<String> = listOf("ACTIVITY_VIEW is working"),
        stockProblem: String? = null,
        carDetail: String? = "CAN box 2.31 · 3.1 frames/s",
        frames: CanFrameStats.Result? = CanFrameStats.Result(
            windowMs = 60_000,
            coveredMs = 58_000,
            types = listOf(CanFrameStats.TypeStat(0x01, 6, 0.1f, 3_200), CanFrameStats.TypeStat(0x36, 24, 0.41f, 1_200)),
            invalid = 0,
            foreign = 0,
        ),
        setupCode: SetupCodeExposure = SetupCodeExposure.HIDDEN,
        moving: Boolean = false,
    ) = DiagnosticsSnapshot(
        versionName = "0.1.25-1a2b3c4d",
        versionCode = 1025,
        buildType = "release",
        install = "system+update",
        sdk = 28,
        otherVersions = linkedMapOf("waze" to "4.105.0.1", "spotify" to null, "webview" to "119.0.6045.193"),
        canboxVersion = "2.31",
        deviceUptimeMs = 3_723_000,
        processUptimeMs = 310_000,
        car = SourceHealth("logcat", SourceHealth.Status.OK, lastFrameAtMs = 99_600, restarts = 1, detail = carDetail, framesPerSecond = 3.14f),
        carStale = false,
        carHasData = true,
        nowMs = 100_000,
        frames = frames,
        speedSource = SpeedSource.CAN,
        speedKmh = if (moving) 42 else 0,
        moving = moving,
        night = false,
        standby = false,
        standbyRestored = true,
        homeVisible = true,
        page = Page.HOME,
        overlayVisible = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_FRONT_RIGHT), 12),
        overlayWaiting = listOf(OverlayEvent.Call(call), OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights on $name", number)),
        overlaySuppressed = false,
        wazePreferred = WazeStrategy.ACTIVITY_VIEW,
        wazeActive = WazeStrategy.ACTIVITY_VIEW,
        wazeStrategy = WazeStrategy.ACTIVITY_VIEW,
        wazeLastError = wazeLastError,
        wazeEvents = wazeEvents,
        nextTurnShown = true,
        relayState = RelayState.LISTENING,
        mediaPackage = "com.spotify.music",
        mediaPlaying = true,
        visualizer = VisualizerMode.SYNTHETIC,
        handoff = HandoffStatus.Transferred("$name's iPhone", 1),
        call = call,
        phoneConnected = true,
        connection = ConnectionKind.SIM,
        internet = true,
        crashCount = 0,
        safeMode = false,
        stockServiceProblem = stockProblem,
        setupCode = setupCode,
    )

    private fun String.value(key: String): String? = lines().firstOrNull { it.startsWith("$key: ") }?.removePrefix("$key: ")

    @Test
    fun printsOneStableKeyPerLineForCollectSh() {
        val out = DiagnosticsDump.format(snapshot())
        assertTrue(out.startsWith(DiagnosticsDump.HEADER + "\n"))
        assertEquals("0.1.25-1a2b3c4d (1025)", out.value("app.version"))
        assertEquals("system+update", out.value("app.install"))
        assertEquals("waze=4.105.0.1 spotify=none webview=119.0.6045.193", out.value("versions"))
        assertEquals("1h 02m 03s", out.value("uptime.device"))
        assertEquals("0h 05m 10s", out.value("uptime.process"))
        assertEquals("logcat ok", out.value("car.source"))
        assertEquals("3.1", out.value("car.fps"))
        assertEquals("0.4 s", out.value("car.lastFrameAge"))
        assertEquals("0.41/s, last 1.2 s ago, n=24", out.value("car.frame.0x36"))
        assertEquals("0.10/s, last 3.2 s ago, n=6", out.value("car.frame.0x01"))
        assertTrue(out.value("car.frames")!!.startsWith("window 60 s, log covers 58 s, total 0.51/s"))
        assertEquals("CAN", out.value("speed.source"))
        assertEquals("off", out.value("lockouts"))
        assertEquals("SAFETY_ALERT(DOOR_FRONT_RIGHT)", out.value("overlay.visible"))
        assertEquals("CALL(active), WARNING(LIGHTS_ON_PARKED)", out.value("overlay.waiting"))
        assertEquals("ACTIVITY_VIEW", out.value("waze.active"))
        assertEquals("LISTENING", out.value("relay.state"))
        assertEquals("com.spotify.music", out.value("media.package"))
        assertEquals("true", out.value("media.playing"))
        assertEquals("SYNTHETIC", out.value("visualizer"))
        assertEquals("transferred", out.value("handoff"))
        assertEquals("active", out.value("call"))
        assertEquals("SIM internet=true", out.value("connectivity"))
        assertEquals("0", out.value("crashGuard.count"))
        assertEquals("ok", out.value("stockService"))
        assertEquals("hidden", out.value("setupCode"))
        assertEquals("on", DiagnosticsDump.format(snapshot(moving = true)).value("lockouts"))
        assertEquals("revealed", DiagnosticsDump.format(snapshot(setupCode = SetupCodeExposure.REVEALED)).value("setupCode"))
    }

    @Test
    fun aFakeTopicPhoneNumberAndNameNeverAppear() {
        // Every free text carries PII or the topic; every structured field that could hold PII holds some.
        val leaky = snapshot(
            call = CallState.Ringing(name, number),
            wazeLastError = "FREEFORM: failed for $url and $number",
            wazeEvents = listOf("called $number", "topic $topic", "mail jane.fakename@example.com", "url $url/json?since=30m"),
            stockProblem = "No car data ($number) $topic",
            carDetail = "CAN box 2.31 · $topic · $url",
        )
        for (secrets in listOf(listOf(url), emptyList())) {
            val out = DiagnosticsDump.format(leaky, secrets)
            for (bad in listOf(topic, url, number, "7700 900999", "900999", name, "Fakename", street, title, "jane.fakename@example.com", "ntfy.sh")) {
                assertFalse("'$bad' leaked into the dump (secrets=$secrets)", out.contains(bad))
            }
            assertEquals("ringing", out.value("call"))
        }
    }

    @Test
    fun scrubKeepsOurOwnPlainTextsReadable() {
        assertEquals("ACTIVITY_VIEW is working", DiagnosticsDump.scrub("ACTIVITY_VIEW is working"))
        assertEquals("FREEFORM failed: ActivityNotFoundException", DiagnosticsDump.scrub("FREEFORM failed: ActivityNotFoundException"))
        assertEquals("CAN box 2.31.1 · 3.1 frames/s · 2 foreign lines dropped", DiagnosticsDump.scrub("CAN box 2.31.1 · 3.1 frames/s · 2 foreign lines dropped"))
        assertEquals("-", DiagnosticsDump.scrub(null))
        assertEquals("a b", DiagnosticsDump.scrub("a\nb"))
        assertEquals(161, DiagnosticsDump.scrub("x ".repeat(200)).length)
        // An all-letter topic (no digits) is still cut when it is a known secret.
        val lettersOnly = "abcdefghijklmnopqrstuvwxyzABCDEF"
        assertEquals("topic <secret>", DiagnosticsDump.scrub("topic $lettersOnly", listOf("https://ntfy.sh/$lettersOnly")))
    }

    @Test
    fun framesUnavailableSaysWhy() {
        val out = DiagnosticsDump.format(snapshot(frames = null).copy(framesError = "skipped (--no-frames)"))
        assertEquals("unavailable (skipped (--no-frames))", out.value("car.frames"))
        assertFalse(out.contains("car.frame.0x"))
    }

    @Test
    fun overlayHandoffAndCallTypesNeverCarryContent() {
        assertEquals("CALL(dialing)", DiagnosticsDump.overlayType(OverlayEvent.Call(CallState.Dialing(name, number))))
        assertEquals("in-progress(CAR_WAKE)", DiagnosticsDump.handoffType(HandoffStatus.InProgress(HandoffReason.CAR_WAKE)))
        assertEquals("failed", DiagnosticsDump.handoffType(HandoffStatus.Failed("HTTP 401 for $name", 1)))
        assertEquals("idle", DiagnosticsDump.callType(CallState.Idle))
    }

    @Test
    fun aMediaPackageThatIsNotAPackageNameIsDropped() {
        val out = DiagnosticsDump.format(snapshot().copy(mediaPackage = "$title by $name"))
        assertEquals("-", out.value("media.package"))
    }

    @Test
    fun setupCodeExposureFailsSafeWithoutAReportFromTheUi() {
        val c = DiagnosticsCollector
        assertEquals(SetupCodeExposure.POSSIBLE, c.setupCodeExposure(null, homeVisible = true, page = Page.SETTINGS, qrAvailable = true))
        assertEquals(SetupCodeExposure.HIDDEN, c.setupCodeExposure(false, homeVisible = true, page = Page.SETTINGS, qrAvailable = true))
        assertEquals(SetupCodeExposure.REVEALED, c.setupCodeExposure(true, homeVisible = true, page = Page.SETTINGS, qrAvailable = true))
        assertEquals(SetupCodeExposure.HIDDEN, c.setupCodeExposure(null, homeVisible = true, page = Page.HOME, qrAvailable = true))
        assertEquals(SetupCodeExposure.HIDDEN, c.setupCodeExposure(null, homeVisible = false, page = Page.SETTINGS, qrAvailable = true))
        assertEquals(SetupCodeExposure.HIDDEN, c.setupCodeExposure(null, homeVisible = true, page = Page.SETTINGS, qrAvailable = false))
        // A report of "revealed" always wins, whatever else the dump believes.
        assertEquals(SetupCodeExposure.REVEALED, c.setupCodeExposure(true, homeVisible = false, page = Page.HOME, qrAvailable = false))
    }

    @Test
    fun installKindFollowsTheSystemAndUpdateFlags() {
        assertEquals("system", DiagnosticsCollector.installKind(android.content.pm.ApplicationInfo.FLAG_SYSTEM))
        assertEquals(
            "system+update",
            DiagnosticsCollector.installKind(android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP),
        )
        assertEquals("data", DiagnosticsCollector.installKind(0))
    }

    @Test
    fun durationsAndAges() {
        assertEquals("0h 00m 00s", DiagnosticsDump.duration(-5))
        assertEquals("26h 00m 01s", DiagnosticsDump.duration(93_601_000))
        assertEquals("59.9 s", DiagnosticsDump.seconds(59_900))
        assertEquals("3 min", DiagnosticsDump.seconds(200_000))
        assertEquals("2 h", DiagnosticsDump.seconds(7_300_000))
        assertEquals("0x7f", DiagnosticsDump.hex(0x7F))
    }
}
