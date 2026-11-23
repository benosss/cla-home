package app.clahome.ui

import app.clahome.core.CallState
import app.clahome.core.CarState
import app.clahome.core.ConnectDevice
import app.clahome.core.DataUsage
import app.clahome.core.HandoffReason
import app.clahome.core.HandoffStatus
import app.clahome.core.SourceHealth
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
import app.clahome.ui.pages.fromContext
import app.clahome.ui.pages.kicker
import app.clahome.media.picks.PlayingContext
import app.clahome.ui.pages.DATA_LIMIT_STEPS
import app.clahome.ui.pages.MAX_DEVICE_ROWS
import app.clahome.ui.pages.ago
import app.clahome.ui.pages.carDataText
import app.clahome.ui.pages.dataUsageText
import app.clahome.ui.pages.deviceRows
import app.clahome.ui.pages.formatBytes
import app.clahome.ui.pages.handoffText
import app.clahome.ui.pages.nextDataLimit
import app.clahome.ui.pages.pinnedLocally
import app.clahome.ui.pages.reasonText
import app.clahome.ui.pages.appTileHeight
import app.clahome.ui.pages.callButtons
import app.clahome.ui.pages.mediaSources
import app.clahome.ui.pages.redactTopic
import app.clahome.ui.pages.relayText
import app.clahome.ui.pages.avgSpeedReason
import app.clahome.ui.pages.statusRows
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
    fun layoutAddsUpTo1920WithTheRailAtTheRightEdge() {
        // Left to right: info column, music card, Waze panel, then the rail nearest the RHD driver (owner, 2026-11-21).
        assertEquals(24, Tokens.CONTENT_X)
        assertEquals(448, Tokens.MUSIC_X)
        assertEquals(1032, Tokens.WAZE_X) // the call overlay dims only x < 1032
        assertEquals(728, Tokens.WAZE_W)
        assertEquals(1760, Tokens.CONTENT_RIGHT)
        assertEquals(1784, Tokens.RAIL_X)
        assertEquals(Tokens.WAZE_X + Tokens.WAZE_W + Tokens.GAP, Tokens.RAIL_X)
        assertEquals(Tokens.SCREEN_W, Tokens.RAIL_X + Tokens.RAIL_W + Tokens.PAD)
        // Same widths as the v2 layout with the rail on the left: only the rail changed side.
        assertEquals(1920 - 24 - 160, Tokens.CONTENT_W)
        // Round 3 (owner decision 2026-11-22): the clock/weather card 288 tall over the car card 360 tall.
        assertEquals(288, Tokens.CLOCK_CARD_H)
        assertEquals(360, Tokens.CAR_CARD_H)
        assertEquals(Tokens.USABLE_H, Tokens.CLOCK_CARD_H + Tokens.GAP + Tokens.CAR_CARD_H)
        assertEquals(672, Tokens.USABLE_H)
    }

    @Test
    fun railSizesAreRoundThree() {
        // Owner decision 2026-11-22: 96 x 96 buttons, radius 30, 46 px icons, 36 px top/bottom, rail still 112 wide.
        assertEquals(112, Tokens.RAIL_W)
        assertEquals(96, RailSpec.ITEM)
        assertEquals(30, RailSpec.RADIUS)
        assertEquals(46, RailSpec.ICON)
        assertEquals(36, RailSpec.END_PAD)
        assertEquals(8, RailSpec.SIDE_PAD)
        assertEquals(Tokens.RAIL_W, RailSpec.ITEM + 2 * RailSpec.SIDE_PAD)
        // Five buttons and the two end paddings fit the rail's height with room left to space them evenly.
        assertTrue(5 * RailSpec.ITEM + 2 * RailSpec.END_PAD < Tokens.USABLE_H)
    }

    @Test
    fun blobMotionFollowsTheDesignFormulasWithinTheGlowCap() {
        assertEquals(0.375f, BlobMotion.phaseRate(0), 1e-6f)
        assertEquals(0.75f, BlobMotion.phaseRate(30), 1e-6f)
        assertEquals(1f, BlobMotion.amplitude(0), 1e-6f)
        assertEquals(1.5f, BlobMotion.amplitude(80), 1e-6f)
        // REQUIREMENTS A3/A11 (owner pick 2026-11-22): 0.42 parked to 0.55 from 126 km/h; night is 0.75 x day.
        assertEquals(0.42f, BlobMotion.glow(0, night = false), 1e-6f)
        assertEquals(0.485f, BlobMotion.glow(63, night = false), 1e-5f)
        assertEquals(0.55f, BlobMotion.glow(126, night = false), 1e-6f)
        assertEquals(0.55f, BlobMotion.glow(200, night = false), 1e-6f)
        assertEquals(0.315f, BlobMotion.glow(0, night = true), 1e-5f)
        assertEquals(0.4125f, BlobMotion.glow(126, night = true), 1e-5f)
        assertEquals(0.75f * BlobMotion.glow(50, night = false), BlobMotion.glow(50, night = true), 1e-6f)
        assertTrue(BlobMotion.glow(126, night = true) <= BlobMotion.NIGHT_GLOW_MAX + 1e-6f)
        // Livelier with speed (A4), never above 55 % (A3), never frozen: the phase always advances.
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
        assertEquals(CarStatus("Driver door open", Attention.CRITICAL), carStatus(Samples.carParked.copy(doors = Doors(frontRight = true))))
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
        val cells = tripCells(Samples.carParked).associate { it.label to it.value }
        assertEquals("512", cells["Range"])
        assertEquals("48,213", cells["Odometer"])
        assertEquals("0:42", cells["Trip time"])
        // This car's CAN box reports range 0: the Range cell is hidden, not "0 km" or "—".
        assertTrue(tripCells(Samples.carParked.copy(rangeKm = 0)).none { it.label == "Range" })
        // Gear unknown, ESP and Sport not reported: hidden. Climate shows once reported (B7).
        val rows = statusRows(Samples.carParked.copy(gear = Gear.UNKNOWN)).map { it.label }
        assertEquals(listOf("Seatbelt", "Handbrake", "Lights", "Climate"), rows)
        val all = statusRows(Samples.carParked.copy(gear = Gear.R, espOff = true, sport = false)).map { it.label }
        assertEquals(listOf("Seatbelt", "Handbrake", "Lights", "Climate", "ESP", "Gear", "Sport"), all)
        assertEquals("21.5° Auto", statusRows(Samples.carParked).first { it.label == "Climate" }.value)
        assertTrue(statusRows(CarState()).isEmpty())
    }

    @Test
    fun theCarPageCarriesTheOdometerAverageSpeedAndTripTime() {
        // The car on 2026-11-21: engine running (RPM 702), CarRunInfo mileage (range) 0, totalMileage 701296 (0.1 km).
        val real = Samples.carParked.copy(rangeKm = null, rpm = 702, odometerKm = 70_129L, avgSpeedKmh = null, speedKmh = 0)
        // Round 3 (owner decision 2026-11-22): they left the Home car card for the Car page's trip card.
        val cells = tripCells(Samples.carParked).associateBy { it.label }
        assertEquals("34", cells.getValue("Average speed").value)
        assertEquals("km/h", cells.getValue("Average speed").unit)
        assertEquals("h:mm", cells.getValue("Trip time").unit)
        assertEquals(Format.hoursMinutes(Samples.carParked.tripTimeMin), cells.getValue("Trip time").value)
        assertEquals(null, tripCells(CarState()).first { it.label == "Odometer" }.value)
        // No Range cell without a range; the odometer always.
        val labels = tripCells(real).map { it.label }
        assertEquals(listOf("Odometer", "Average speed", "Outside", "Trip time"), labels)
        assertEquals("Range", tripCells(real.copy(rangeKm = 480)).first().label)
        assertEquals("70,129", tripCells(real).first().value)
    }

    @Test
    fun theAverageSpeedShowsAValueOrAShortReason() {
        val parked = Samples.carParked.copy(avgSpeedKmh = null, speedKmh = 0)
        assertEquals("Parked", avgSpeedReason(parked))
        assertEquals("Starting", avgSpeedReason(parked.copy(speedKmh = 20)))
        assertEquals("No signal", avgSpeedReason(parked.copy(stale = true)))
        assertEquals("No data", avgSpeedReason(CarState()))
        assertNull(avgSpeedReason(Samples.carParked))
        val cell = tripCells(parked).single { it.label == "Average speed" }
        assertNull(cell.value)
        assertEquals("Parked", cell.hint)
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
        // Dialing keeps the card's Hang up; an answered call is a compact banner and leaves the knob to the page.
        assertEquals(listOf(OverlayButton.HANG_UP), overlayButtons(OverlayEvent.Call(CallState.Dialing("A", null))))
        assertTrue(overlayButtons(OverlayEvent.Call(CallState.Active("A", null, 0))).isEmpty())
        // The knob starts on Answer, so the first push answers (never declines).
        assertEquals(1, app.clahome.ui.overlay.initialOverlayFocus(OverlayEvent.Call(Samples.incomingCall)))
        assertEquals(0, app.clahome.ui.overlay.initialOverlayFocus(OverlayEvent.Call(CallState.Dialing("A", null))))
        assertEquals(-1, app.clahome.ui.overlay.initialOverlayFocus(OverlayEvent.Warning("t", WarningKind.OTHER, "x")))
        assertEquals(listOf(OverlayButton.DISMISS), overlayButtons(OverlayEvent.Warning("t", WarningKind.OTHER, "x")))
        assertTrue(overlayButtons(OverlayEvent.VolumeFeedback(1, 2, false)).isEmpty())
        assertTrue(overlayButtons(null).isEmpty())
        assertEquals(listOf("Decline", "Answer"), callButtons(Samples.incomingCall))
        assertTrue(callButtons(CallState.Idle).isEmpty())
    }

    @Test
    fun theCallDimNeverCoversTheMap() {
        assertEquals(1032, app.clahome.ui.overlay.callDimRight(wazeOnScreen = true))
        assertEquals(1920, app.clahome.ui.overlay.callDimRight(wazeOnScreen = false))
        // The call UI stays left of the panel (G3).
        assertTrue(app.clahome.ui.overlay.OverlayGeometry.CALL_X + app.clahome.ui.overlay.OverlayGeometry.CALL_W < Tokens.WAZE_X)
        assertTrue(app.clahome.ui.overlay.OverlayGeometry.CALL_BANNER_X + app.clahome.ui.overlay.OverlayGeometry.CALL_BANNER_W < Tokens.WAZE_X)
    }

    @Test
    fun alertPillsAreCentredOutsideTheMapAndClearOfTheClock() {
        val g = app.clahome.ui.overlay.OverlayGeometry
        // Home: centred between the left padding (content from 24) and the Waze panel (from 1032), never over it (G3).
        val home = g.bannerX(wazeOnScreen = true)
        assertEquals(136, home)
        assertEquals((g.HOME_AREA_LEFT + g.HOME_AREA_RIGHT) / 2, home + g.BANNER_W / 2)
        assertTrue(home >= Tokens.CONTENT_X && home + g.BANNER_W <= Tokens.WAZE_X - Tokens.GAP)
        // No map: centred on the screen.
        val page = g.bannerX(wazeOnScreen = false)
        assertEquals(580, page)
        assertEquals(Tokens.SCREEN_W / 2, page + g.BANNER_W / 2)
        // Compact, at the top, and above the Home clock's digits (y 104-167) so the time stays readable.
        assertEquals(80, g.BANNER_H)
        assertTrue(g.BANNER_TOP + g.BANNER_H < g.HOME_CLOCK_DIGITS_TOP)
        // The call card and its banner are centred in the same map-free part of Home.
        assertEquals(196, g.CALL_X)
        assertEquals((g.HOME_AREA_LEFT + g.HOME_AREA_RIGHT) / 2, g.CALL_X + g.CALL_W / 2)
        assertEquals((g.HOME_AREA_LEFT + g.HOME_AREA_RIGHT) / 2, g.CALL_BANNER_X + g.CALL_BANNER_W / 2)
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
    fun enteringAPageShowsTheRingOnItsEntryItem() {
        val f = KnobFocus()
        var activated = -1
        f.enter() // nothing bound yet: stays at tab level
        assertFalse(f.inPage)
        f.bind(4, entry = 2) { activated = it } // e.g. Answer on a ringing call
        f.activate()
        assertTrue(f.inPage)
        assertEquals(2, f.index)
        assertEquals(-1, activated)
        f.activate()
        assertEquals(2, activated)
        f.clear()
        assertFalse(f.inPage)
        f.bind(2, entry = 9) {}
        f.enter() // clamped to the items there are
        assertEquals(1, f.index)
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
            // Android's own Settings is a stock-ROM utility: our Settings tile replaces it (AppCatalogTest has the rule).
            listOf(Packages.WAZE, Packages.SPOTIFY, Packages.PLAY_STORE, "com.example.zed"),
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
    fun theFromChipIsOnlyForTheSongTheCarShowsFromAPlaylistOrAlbum() {
        val spotify = Samples.media.copy(appPackage = Packages.SPOTIFY, title = "Slow Burn")
        val ctx = PlayingContext("spotify:playlist:p1", "spotify:track:t3", "Slow Burn")
        assertEquals("spotify:playlist:p1", fromContext(spotify, ctx))
        assertEquals("another song (the Web API lags behind)", null, fromContext(spotify, ctx.copy(trackTitle = "Coastline")))
        assertEquals("not Spotify", null, fromContext(spotify.copy(appPackage = Packages.YT_MUSIC), ctx))
        assertEquals("no context (a lone track)", null, fromContext(spotify, ctx.copy(contextUri = null)))
        assertEquals(null, fromContext(null, ctx))
        assertEquals("PLAYLIST", kicker("spotify:playlist:p1"))
        assertEquals("ALBUM", kicker("spotify:album:a1"))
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

    @Test
    fun simAllowanceStepsAndUsageLevels() {
        val gb = 1_000_000_000L
        assertEquals(listOf(null, 5 * gb, 10 * gb, 20 * gb, 50 * gb), DATA_LIMIT_STEPS)
        assertEquals(5 * gb, nextDataLimit(null))
        assertEquals(20 * gb, nextDataLimit(10 * gb))
        assertNull(nextDataLimit(50 * gb)) // wraps round to "no limit"
        assertNull(nextDataLimit(7 * gb)) // an odd stored value goes back to "no limit"

        assertEquals("850 MB", formatBytes(850_000_000L))
        assertEquals("3.2 GB", formatBytes(3_240_000_000L))
        assertEquals("48.4 GB", formatBytes(48_400_000_000L))
        assertEquals("10 GB", formatBytes(10_000_000_000L))
        assertEquals("120 GB", formatBytes(120_300_000_000L))
        assertEquals("1 GB", formatBytes(999_990_000L + 10_000L))
        assertEquals("0 MB", formatBytes(-5))

        assertEquals("Data usage unavailable" to Tokens.Sub, dataUsageText(null))
        fun usage(used: Long, limit: Long?) = DataUsage(used, periodStartWallMs = 0, limitBytes = limit, updatedAtWallMs = 0)
        assertEquals("3.2 GB" to Tokens.Ok, dataUsageText(usage(3_240_000_000L, null)))
        assertEquals("3.2 GB of 10 GB" to Tokens.Ok, dataUsageText(usage(3_240_000_000L, 10 * gb)))
        assertEquals("8.4 GB of 10 GB" to Tokens.Warning, dataUsageText(usage(8_400_000_000L, 10 * gb)))
        assertEquals("10.6 GB of 10 GB" to Tokens.Critical, dataUsageText(usage(10_600_000_000L, 10 * gb)))
    }

    @Test
    fun diagnosticsShowTheCarDataFrameRate() {
        val now = 100_000L
        assertEquals(
            "logcat ok · 3.0 frames/s · last frame just now",
            carDataText(SourceHealth("logcat", SourceHealth.Status.OK, lastFrameAtMs = now - 1_000, framesPerSecond = 3.04f), now),
        )
        assertEquals(
            "logcat stale · last frame 2 min ago · 2 restarts",
            carDataText(SourceHealth("logcat", SourceHealth.Status.STALE, lastFrameAtMs = now - 120_000, restarts = 2), now),
        )
        assertEquals("none stopped · last frame never", carDataText(SourceHealth(), now))
    }

    @Test
    fun staleCarDataIsShownAsStale() {
        val stale = Samples.carDoorOpen.copy(stale = true)
        assertEquals(CarStatus("No signal", Attention.NONE), carStatus(stale))
        assertEquals("No signal from the car", statusLines(stale).first().text)
        assertTrue(statusLines(stale).none { it.attention == Attention.OK || it.attention == Attention.CRITICAL })
        // displayed() keeps the flag (it only strips per-frame values).
        assertTrue(app.clahome.ui.displayed(stale).stale)
    }

    @Test
    fun climateOffShowsOff() {
        val off = Climate(21.5f, 22f, fan = 0, auto = true, ac = false, recirc = false, defrost = false, on = false)
        assertEquals("Off", climateValue(off))
        assertEquals("Climate off", climateLine(off))
        assertEquals("21.5° · 22° Auto", climateValue(off.copy(on = true)))
        val row = statusRows(Samples.carParked.copy(climate = off)).single { it.label == "Climate" }
        assertEquals("Off", row.value)
    }

    @Test
    fun connectPickerRowsAreCappedAndPinnedFirst() {
        fun dev(id: String, thisUnit: Boolean = false, pinned: Boolean = false, active: Boolean = false) =
            ConnectDevice(id, "Device $id", "Speaker", active, thisUnit, pinned)
        val devices = (1..8).map { dev("d$it") } + dev("car", thisUnit = true) + dev("pin", pinned = true)
        val rows = deviceRows(devices)
        assertEquals(MAX_DEVICE_ROWS, rows.size)
        assertNull(rows[0]) // "Automatic"
        assertEquals(listOf("pin", "car"), rows.drop(1).take(2).map { it?.id })

        val pinned = pinnedLocally(devices, "d3")
        assertEquals(listOf("d3"), pinned.filter { it.isPinned }.map { it.id })
        assertEquals(listOf("d3"), pinned.filter { it.isThisUnit }.map { it.id })
        val automatic = pinnedLocally(devices, null)
        assertTrue(automatic.none { it.isPinned })
        assertEquals(listOf("car"), automatic.filter { it.isThisUnit }.map { it.id })
    }

    @Test
    fun handoffReasonsReadNaturally() {
        assertEquals("car on", reasonText(HandoffReason.CAR_WAKE))
        assertEquals("screen on", reasonText(HandoffReason.SCREEN_ON))
        assertEquals("working (iPhone cable)", handoffText(HandoffStatus.InProgress(HandoffReason.IPHONE_USB)))
        HandoffReason.entries.forEach { assertFalse(reasonText(it).contains('_')) }
    }

    @Test
    fun bluetoothAudioFromTheStockModuleIsTheBluetoothSource() {
        assertTrue(isBluetoothSource(Packages.BT_AUDIO))
        val bt = Samples.media.copy(appPackage = Packages.BT_AUDIO, appLabel = "Bluetooth", durationMs = 0)
        val noop = {}
        val actions = MediaActions(openApp = {}, openRadio = noop, openBtMusic = noop, prev = noop, playPause = noop, next = noop, seekTo = {}, shuffle = noop, repeat = noop, like = noop)
        val sources = mediaSources(bt, moving = false, actions)
        assertTrue(sources.single { it.label == "Bluetooth" }.active)
        assertFalse(sources.single { it.label == "Spotify" }.active)
    }
}
