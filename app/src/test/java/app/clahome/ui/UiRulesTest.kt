package app.clahome.ui

import app.clahome.core.CallState
import app.clahome.core.CarState
import app.clahome.core.Climate
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.Doors
import app.clahome.core.Gear
import app.clahome.core.MediaState
import app.clahome.core.OverlayEvent
import app.clahome.core.OverlayQueueState
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.Radar
import app.clahome.core.RelayState
import app.clahome.core.RepeatMode
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.Tpms
import app.clahome.core.WarningKind
import app.clahome.ui.components.BlobMotion
import app.clahome.ui.components.Qr
import app.clahome.ui.components.anyObstacle
import app.clahome.ui.components.barFraction
import app.clahome.ui.components.radarColor
import app.clahome.ui.components.visualizerEnergy
import app.clahome.ui.home.connectionLabel
import app.clahome.ui.home.isBluetoothSource
import app.clahome.ui.overlay.OverlayButton
import app.clahome.ui.overlay.climateLine
import app.clahome.ui.overlay.fanBars
import app.clahome.ui.overlay.issueText
import app.clahome.ui.overlay.overlayButtons
import app.clahome.ui.overlay.overlayFor
import app.clahome.ui.pages.MediaActions
import app.clahome.ui.pages.TransportControl
import app.clahome.ui.pages.ago
import app.clahome.ui.pages.appTileHeight
import app.clahome.ui.pages.callButtons
import app.clahome.ui.pages.mediaSources
import app.clahome.ui.pages.redactTopic
import app.clahome.ui.pages.relayText
import app.clahome.ui.pages.statusRows
import app.clahome.ui.pages.transportControls
import app.clahome.ui.pages.tripCells
import app.clahome.ui.theme.Tokens
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiRulesTest {

    @Test
    fun layoutAddsUpTo1920() {
        assertEquals(160, Tokens.CONTENT_X)
        assertEquals(584, Tokens.MUSIC_X)
        assertEquals(1168, Tokens.WAZE_X) // the call overlay dims only x < 1168
        assertEquals(728, Tokens.WAZE_W)
        assertEquals(672, Tokens.USABLE_H)
    }

    @Test
    fun blobMotionFollowsTheDesignFormulasWithinTheGlowCap() {
        assertEquals(0.375f, BlobMotion.phaseRate(0), 1e-6f)
        assertEquals(0.75f, BlobMotion.phaseRate(30), 1e-6f)
        assertEquals(1f, BlobMotion.amplitude(0), 1e-6f)
        assertEquals(1.5f, BlobMotion.amplitude(80), 1e-6f)
        // DESIGN's 0.42 → 0.6 curve rescaled to REQUIREMENTS A3's 35 % ceiling.
        assertEquals(0.245f, BlobMotion.glow(0, night = false), 1e-6f)
        assertEquals(0.35f, BlobMotion.glow(200, night = false), 1e-6f)
        assertEquals(0.15f, BlobMotion.glow(50, night = true), 1e-6f)
        // Livelier with speed (A4), never above 35 % (A3), never frozen: the phase always advances.
        var last = 0f
        for (v in 0..250 step 10) {
            val g = BlobMotion.glow(v, night = false)
            assertTrue(g >= last && g <= BlobMotion.GLOW_MAX + 1e-6f)
            assertTrue(BlobMotion.phaseRate(v) > 0f)
            last = g
        }
        val o = FloatArray(6)
        BlobMotion.offsets(0f, 1f, o)
        assertEquals(0f, o[0], 1e-6f)
        assertEquals(130f, o[1], 1e-6f)
        assertEquals(280f, o[2], 1e-6f)
        BlobMotion.offsets(0f, 2f, o)
        assertEquals(260f, o[1], 1e-6f)
    }

    @Test
    fun visualiserEnergyAndBars() {
        assertEquals(0.45f, visualizerEnergy(0), 1e-6f)
        assertEquals(1f, visualizerEnergy(100), 1e-6f)
        assertEquals(1f, visualizerEnergy(180), 1e-6f)
        val levels = FloatArray(64) { if (it < 32) 1f else 0f }
        assertEquals(0.08f + 0.92f * 0.45f, barFraction(levels, 0, 40, 0.45f), 1e-6f)
        assertEquals(0.08f, barFraction(levels, 39, 40, 1f), 1e-6f)
        assertEquals(0.08f, barFraction(FloatArray(0), 3, 40, 1f), 1e-6f)
    }

    @Test
    fun carStatusPill() {
        assertEquals(CarStatus("No data", Attention.NONE), carStatus(CarState()))
        assertEquals(CarStatus("All closed", Attention.OK), carStatus(Samples.carParked))
        assertEquals(CarStatus("Driver's door open", Attention.CRITICAL), carStatus(Samples.carParked.copy(doors = Doors(frontRight = true))))
        assertEquals("2 open", carStatus(Samples.carParked.copy(doors = Doors(boot = true, rearLeft = true))).text)
        assertEquals(CarStatus("Low tyre", Attention.WARNING), carStatus(Samples.carParked.copy(tpmsSupported = true, tpms = Tpms(250, 250, 180, 250))))
        // The fixed 260 placeholder (TPMS unsupported, B4) never reads as low.
        assertEquals("All closed", carStatus(Samples.carParked.copy(tpmsSupported = false, tpms = Tpms(100, 100, 100, 100))).text)
        // A warning keeps the card amber; open doors still win.
        val lights = OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on", "The engine is off")
        assertEquals(CarStatus("Lights on", Attention.WARNING), carStatus(Samples.carParked, listOf(lights)))
        assertEquals(Attention.CRITICAL, carStatus(Samples.carDoorOpen, listOf(lights)).attention)
    }

    @Test
    fun dismissedWarningsKeepTheCarCardAmberUntilResolved() {
        val w = OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on")
        val shown = foldWarnings(emptyMap(), OverlayQueueState(visible = w))
        assertEquals(listOf(w), shown.values.toList())
        // Dismissed: the queue keeps only the key; the card keeps the last content.
        val dismissed = foldWarnings(shown, OverlayQueueState(dismissed = setOf(w.key)))
        assertEquals(listOf(w), dismissed.values.toList())
        // Resolved by the producer: gone.
        assertTrue(foldWarnings(dismissed, OverlayQueueState()).isEmpty())
        // Waiting behind a call still counts; non-warnings don't.
        val waiting = foldWarnings(emptyMap(), OverlayQueueState(visible = OverlayEvent.Call(Samples.incomingCall), waiting = listOf(w)))
        assertEquals(setOf(w.key), waiting.keys)
        // A dismissed key we never saw still keeps the card amber.
        assertEquals(WarningKind.OTHER, foldWarnings(emptyMap(), OverlayQueueState(dismissed = setOf("warning:x"))).values.single().kind)
    }

    @Test
    fun carPageStatusLines() {
        assertEquals("Doors, boot and bonnet closed", statusLines(Samples.carParked).single().text)
        val open = statusLines(Samples.carParked.copy(doors = Doors(bonnet = true), seatbeltWarning = true))
        assertEquals(listOf("Bonnet open", "Seatbelt not fastened"), open.map { it.text })
        assertEquals(listOf(Attention.CRITICAL, Attention.WARNING), open.map { it.attention })
        val radar = Samples.carParked.copy(radar = Radar(12, 12, 12, 12, 9, 2, 12, 12))
        assertEquals("Obstacle behind", statusLines(radar).last().text)
        val warned = statusLines(Samples.carParked, listOf(OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on")))
        assertEquals(listOf("Doors, boot and bonnet closed", "Lights are on"), warned.map { it.text })
        assertEquals("Waiting for car data", statusLines(CarState()).single().text)
    }

    @Test
    fun radarLevels() {
        assertNull(radarColor(7))
        assertNull(radarColor(12))
        assertEquals(Tokens.Critical, radarColor(0))
        assertEquals(Tokens.Warning, radarColor(4))
        assertEquals(Tokens.Ok, radarColor(6))
        assertFalse(Radar(12, 12, 12, 12, 12, 12, 12, 12).anyObstacle())
        assertFalse(Radar(7, 7, 7, 7, 7, 7, 7, 7).anyObstacle())
        assertTrue(Radar(12, 12, 6, 12, 12, 12, 12, 12).anyObstacle())
    }

    @Test
    fun carPageGrids() {
        val cells = tripCells(Samples.carParked).associate { it.first to it.second }
        assertEquals("512", cells["Range"])
        assertEquals("48,213", cells["Odometer"])
        assertEquals("0:42", cells["Trip time"])
        // This car's CAN box reports range 0: shown as "—", not "0 km".
        assertNull(tripCells(Samples.carParked.copy(rangeKm = 0)).first().second)
        // Gear unknown, ESP and Sport not reported: hidden. Climate shows once reported (B7).
        val rows = statusRows(Samples.carParked.copy(gear = Gear.UNKNOWN)).map { it.label }
        assertEquals(listOf("Seatbelt", "Handbrake", "Lights", "Climate"), rows)
        val all = statusRows(Samples.carParked.copy(gear = Gear.R, espOff = true, sport = false)).map { it.label }
        assertEquals(listOf("Seatbelt", "Handbrake", "Lights", "Climate", "ESP", "Gear", "Sport"), all)
        assertEquals("21.5° Auto", statusRows(Samples.carParked).first { it.label == "Climate" }.value)
        assertTrue(statusRows(CarState()).isEmpty())
    }

    @Test
    fun overlayTexts() {
        assertEquals("Rear left door open", issueText(listOf(SafetyIssue.DOOR_REAR_LEFT)))
        assertEquals("Boot open + 1 more", issueText(listOf(SafetyIssue.BOOT, SafetyIssue.SEATBELT)))
        assertEquals("AUTO · A/C on · Recirc off", climateLine(Climate(21f, 21f, 3, auto = true, ac = true, recirc = false, defrost = false)))
        assertEquals(0, fanBars(0))
        assertEquals(5, fanBars(7))
        assertEquals(5, fanBars(99))
        assertEquals("SIM 4G", connectionLabel(Samples.connectivity))
        assertEquals("Hotspot", connectionLabel(ConnectivityState(kind = ConnectionKind.HOTSPOT)))
        assertEquals("Offline", connectionLabel(ConnectivityState()))
    }

    @Test
    fun overlayButtonsPutAnswerOnTheDriversSide() {
        assertEquals(listOf(OverlayButton.DECLINE, OverlayButton.ANSWER), overlayButtons(OverlayEvent.Call(Samples.incomingCall)))
        assertEquals(listOf(OverlayButton.HANG_UP), overlayButtons(OverlayEvent.Call(CallState.Active("A", null, 0))))
        assertEquals(listOf(OverlayButton.DISMISS), overlayButtons(OverlayEvent.Warning("t", WarningKind.OTHER, "x")))
        assertTrue(overlayButtons(OverlayEvent.VolumeFeedback(1, 2, false)).isEmpty())
        assertTrue(overlayButtons(null).isEmpty())
        assertEquals(listOf("Decline", "Answer"), callButtons(Samples.incomingCall))
        assertTrue(callButtons(CallState.Idle).isEmpty())
    }

    @Test
    fun theCallDimNeverCoversTheMap() {
        assertEquals(1168, app.clahome.ui.overlay.callDimRight(wazeOnScreen = true))
        assertEquals(1920, app.clahome.ui.overlay.callDimRight(wazeOnScreen = false))
        // Banners end left of the panel (G3).
        assertTrue(app.clahome.ui.overlay.OverlayGeometry.BANNER_RIGHT < Tokens.WAZE_X)
        assertTrue(app.clahome.ui.overlay.OverlayGeometry.CALL_X + app.clahome.ui.overlay.OverlayGeometry.CALL_W < Tokens.WAZE_X)
    }

    @Test
    fun theCallCardStepsAsideOnThePhonePage() {
        val call = OverlayEvent.Call(Samples.incomingCall)
        assertEquals(call, overlayFor(call, Page.HOME))
        assertEquals(call, overlayFor(call, Page.CAR))
        assertNull(overlayFor(call, Page.PHONE))
        val warning = OverlayEvent.Warning("t", WarningKind.OTHER, "x")
        assertEquals(warning, overlayFor(warning, Page.PHONE))
    }

    @Test
    fun navigatorBackAndRail() {
        val nav = NavigatorImpl()
        assertFalse(nav.back())
        nav.navigate(Page.SPOTIFY_SIGN_IN)
        assertEquals(Page.APPS, NavigatorImpl.railPageOf(Page.SPOTIFY_SIGN_IN))
        assertEquals(Page.APPS, nav.railNeighbour(+1)) // clamps at the end of the rail
        assertTrue(nav.back())
        assertEquals(Page.SETTINGS, nav.page.value)
        nav.back()
        assertEquals(Page.APPS, nav.page.value)
        assertEquals(Page.CAR, nav.railNeighbour(-1))
        nav.back()
        assertEquals(Page.HOME, nav.page.value)
        assertEquals(Page.HOME, nav.railNeighbour(-1))
        assertEquals(Page.MEDIA, NavigatorImpl.railNeighbour(Page.HOME, 1))
    }

    @Test
    fun knobFocusMovesWithinBoundsAndActivates() {
        val f = KnobFocus()
        var activated = -1
        f.bind(3) { activated = it }
        f.activate()
        assertEquals(-1, activated) // the first push only shows the focus
        assertEquals(0, f.index)
        f.move(5)
        assertEquals(2, f.index)
        f.activate()
        assertEquals(2, activated)
        f.bind(2) { activated = it }
        assertEquals(1, f.index)
        f.clear()
        f.move(-1)
        assertEquals(0, f.index)
    }

    @Test
    fun knobSlideMovesByRowsInAGrid() {
        val f = KnobFocus()
        f.bind(7, columns = 4) {}
        f.moveRow(1) // first use: focus appears on the first item
        assertEquals(0, f.index)
        f.move(1)
        f.moveRow(1)
        assertEquals(5, f.index)
        f.moveRow(1) // no row below
        assertEquals(5, f.index)
        f.moveRow(-1)
        assertEquals(1, f.index)
        f.moveRow(-1) // top row: stays
        assertEquals(1, f.index)
        f.move(2)
        f.moveRow(1) // column 3 has no item below: last item
        assertEquals(6, f.index)
    }

    @Test
    fun appCatalogPinsTheOwnersAppsAndHidesTheRest() {
        val installed = listOf(
            LaunchableApp("com.example.zed", "Zed"),
            LaunchableApp(Packages.PLAY_STORE, "Play Store"),
            LaunchableApp(Packages.WAZE, "Waze"),
            LaunchableApp(Packages.SELF, "CLA Home"),
            LaunchableApp(Packages.STOCK_LAUNCHER, "BenzLauncher"),
            LaunchableApp("com.whatsapp", "WhatsApp"),
            LaunchableApp("com.android.settings", "Android settings"),
            LaunchableApp(Packages.SPOTIFY, "Spotify"),
        )
        assertEquals(
            listOf(Packages.WAZE, Packages.SPOTIFY, Packages.PLAY_STORE, "com.android.settings", "com.example.zed"),
            AppCatalog.arrange(installed).map { it.packageName },
        )
        assertEquals(324, appTileHeight(8))
        assertEquals(208, appTileHeight(9))
    }

    @Test
    fun mediaSourcesLockFullScreenAppsWhileMoving() {
        val a = MediaActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        val parked = mediaSources(Samples.media, moving = false, a)
        assertEquals(listOf(false, false, false, false), parked.map { it.locked })
        assertEquals("Playing", parked[0].subtitle)
        val moving = mediaSources(Samples.media, moving = true, a)
        // Spotify is the playing source, so it stays usable; YT Music would open its app full screen.
        assertEquals(listOf(false, true, false, false), moving.map { it.locked })
        assertEquals("When parked", moving[1].subtitle)
        val bt = mediaSources(Samples.media.copy(appPackage = Packages.STOCK_LAUNCHER, appLabel = "Bluetooth"), moving = false, a)
        assertTrue(bt[3].active)
        assertEquals("Playing from phone", bt[3].subtitle)
        assertTrue(isBluetoothSource("com.android.bluetooth"))
        assertFalse(isBluetoothSource(Packages.SPOTIFY))
    }

    @Test
    fun transportShowsOnlyWhatTheAppSupports() {
        val a = MediaActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        assertEquals(
            listOf(TransportControl.Kind.PREV, TransportControl.Kind.PLAY_PAUSE, TransportControl.Kind.NEXT),
            transportControls(Samples.media, a).map { it.kind },
        )
        val full: MediaState = Samples.media.copy(shuffle = false, repeat = RepeatMode.OFF, liked = true)
        assertEquals(6, transportControls(full, a).size)
        assertTrue(transportControls(null, a).isEmpty())
    }

    @Test
    fun sendToCarTextsNeverShowTheTopic() {
        val url = "https://ntfy.sh/AbCdEfGhIjKlMnOpQrStUvWxYz012345"
        assertEquals("connect to … failed", redactTopic("connect to $url failed", url))
        assertEquals("POST /… 403", redactTopic("POST /AbCdEfGhIjKlMnOpQrStUvWxYz012345 403", url))
        assertEquals("timeout", redactTopic("timeout", null))
        assertEquals("Listening for routes" to Tokens.Ok, relayText(RelayState.LISTENING))
        assertEquals(Tokens.Sub, relayText(RelayState.DISABLED).second)
        assertEquals("just now", ago(100_000, 95_000))
        assertEquals("5 min ago", ago(400_000, 100_000))
        assertEquals("2 h ago", ago(7_300_000, 0))
    }

    @Test
    fun setupQrCodeDecodesBackToTheUrl() {
        val url = FakeServices.FAKE_PUBLISH_URL
        val m = requireNotNull(Qr.encode(url))
        // Render with the quiet zone at 4 px per module and read it back with zxing's own reader.
        val scale = 4
        val side = (m.width + 2 * Qr.QUIET_ZONE) * scale
        val pixels = IntArray(side * side) { -1 }
        for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) {
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[((y + Qr.QUIET_ZONE) * scale + dy) * side + (x + Qr.QUIET_ZONE) * scale + dx] = 0xFF000000.toInt()
            }
        }
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels))))
        assertEquals(url, decoded.text)
    }

    @Test
    fun formatting() {
        assertEquals("1:35", Format.duration(95_000))
        assertEquals("1:01:05", Format.duration(3_665_000))
        assertEquals("0:42", Format.hoursMinutes(42))
        assertEquals("21.5°", Format.temp(21.5f))
        assertEquals("29°", Format.temp(29f))
        assertEquals("AM", Format.initials("Alex Morgan"))
        assertEquals("?", Format.initials(null))
        assertEquals("48,213", Format.number(48_213))
    }
}
