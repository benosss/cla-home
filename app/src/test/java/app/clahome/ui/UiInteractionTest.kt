package app.clahome.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.provider.Settings
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.clahome.core.CallState
import app.clahome.core.CarPlayFailure
import app.clahome.core.CarPlayPhase
import app.clahome.core.CarPlayState
import app.clahome.core.DrivingState
import app.clahome.core.OverlayEvent
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.SharedRoute
import app.clahome.core.StockMenu
import app.clahome.core.UiAction
import app.clahome.core.WarningKind
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

/** The UI wired to a fake graph: rail, Waze panel, knob, lockouts, overlays and the Send-to-CLA setup. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiInteractionTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        ShadowLog.clear()
        fake = FakeServices(RuntimeEnvironment.getApplication())
    }

    private var rootView: View? = null

    private fun show(page: Page = Page.HOME) {
        fake.navigator.navigate(page)
        compose.setContent {
            rootView = LocalView.current
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    /** Knob actions; the fake clock stands still, so a run of turns is a fast spin: [spinEnds] lets it land. */
    private fun knob(vararg actions: UiAction) {
        actions.forEach {
            fake.uiActions.tryEmit(it)
            compose.waitForIdle()
        }
        spinEnds()
    }

    /** Runs the UI's clock past the knob's spin window, so a coalesced tab change shows (KnobTabs.flush). */
    private fun spinEnds() {
        compose.mainClock.advanceTimeBy(TAB_SPIN_COALESCE_MS + 50)
        compose.waitForIdle()
    }

    private fun page() = fake.navigator.page.value

    /** The whole window, drawn in software (Robolectric has no window capture). */
    private fun snapshot(): Bitmap {
        compose.waitForIdle()
        val v = rootView!!.rootView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { v.draw(Canvas(bmp)) }
        return bmp
    }

    @Test
    fun railNavigatesAndLongPressOnHomeTurnsTheScreenOff() {
        show(Page.CAR)
        compose.onNodeWithContentDescription("Media").performClick()
        compose.waitForIdle()
        assertEquals(Page.MEDIA, page())
        compose.onNodeWithContentDescription("Home").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals(listOf(StockMenu.CLOSE_SCREEN), fake.stockCommands)
        assertEquals(Page.MEDIA, page()) // a long press doesn't also navigate
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        assertEquals(Page.HOME, page())
    }

    @Test
    fun theRailSitsAtTheRightEdgeInItsOrderOnEveryPage() {
        // Owner decision 2026-11-21: the rail is nearest the RHD driver, right of the Waze panel; order unchanged.
        val px = { v: androidx.compose.ui.unit.Dp -> Math.round(with(androidx.compose.ui.unit.Density(1.5f)) { v.toPx() }) }
        show(Page.HOME)
        for (p in listOf(Page.HOME, Page.CAR)) {
            compose.runOnIdle { fake.navigator.navigate(p) }
            compose.waitForIdle()
            val tops = listOf("Home", "Media", "Car", "Apps").map { label ->
                val b = compose.onNodeWithContentDescription(label).getBoundsInRoot()
                // Round 3 (owner decision 2026-11-22): 96 px buttons centred in the 112 px rail at x 1784-1896.
                assertEquals(label, app.clahome.ui.theme.Tokens.RAIL_X + 8, px(b.left))
                assertEquals(label, app.clahome.ui.theme.Tokens.RAIL_X + 8 + 96, px(b.right))
                assertEquals(label, 96, px(b.bottom) - px(b.top))
                px(b.top)
            }
            assertEquals(tops.sorted(), tops)
            // 36 px from the rail card's top and bottom edges to the first and last buttons (y 24-696).
            val last = compose.onNodeWithContentDescription("Apps").getBoundsInRoot()
            assertEquals(app.clahome.ui.theme.Tokens.PAD + app.clahome.ui.theme.Tokens.USABLE_H - 36, px(last.bottom))
            if (p == Page.HOME) assertEquals(app.clahome.ui.theme.Tokens.PAD + 36, tops.first())
        }
    }

    @Test
    fun wazePanelIsHiddenOffHomeAndItsBoundsComeBack() {
        show(Page.HOME)
        // Left of the rail at the right edge: x 1032-1760 (Tokens.WAZE_X, Tokens.CONTENT_RIGHT).
        val panel = Rect(1032, 24, 1760, 696)
        assertEquals(View.VISIBLE, fake.wazeView!!.visibility)
        assertEquals(panel, fake.wazeBounds.last())

        compose.runOnIdle { fake.navigator.navigate(Page.MEDIA) }
        compose.waitForIdle()
        assertEquals(View.INVISIBLE, fake.wazeView!!.visibility)
        assertNull(fake.wazeBounds.last())

        // Back on Home: the rect is re-sent even though the layout never moved (freeform window strategy).
        compose.runOnIdle { fake.navigator.navigate(Page.HOME) }
        compose.waitForIdle()
        assertEquals(View.VISIBLE, fake.wazeView!!.visibility)
        assertEquals(panel, fake.wazeBounds.last())
    }

    @Test
    fun hiddenWazePanelDrawsNothing() {
        // A loud panel colour and neutral glow: any Waze pixel on another page would be obvious.
        fake.wazeColor = 0xFFFF0000.toInt()
        fake.mediaState.value = null
        show(Page.SPOTIFY_SIGN_IN) // the one page that leaves the panel area empty
        val bmp = snapshot()
        assertEquals(1920, bmp.width)
        var red = 0
        for (y in 30 until 690 step 6) for (x in 1170 until 1894 step 6) {
            val c = bmp.getPixel(x, y)
            if ((c shr 16 and 0xFF) > 120 && (c shr 8 and 0xFF) < 60) red++
        }
        assertEquals(0, red)
        // And on Home it is really there.
        compose.runOnIdle { fake.navigator.navigate(Page.HOME) }
        compose.waitForIdle()
        val home = snapshot().getPixel(1500, 400)
        assertTrue((home shr 16 and 0xFF) > 200)
    }

    @Test
    fun knobMovesBySelectionAndByRowOnTheAppsGrid() {
        installApps()
        show(Page.APPS)
        // Waze, Spotify, YT Music, CarPlay / Google Maps, Mercedes, Play Store, Podcasts / Settings
        knob(UiAction.Activate) // enters the page: Waze
        knob(UiAction.FocusNext, UiAction.FocusPrev) // turn moves the ring, not the tab
        assertEquals(Page.APPS, page())
        knob(UiAction.ScrollDown) // one row down: Google Maps
        knob(UiAction.ScrollUp, UiAction.ScrollDown) // and back
        knob(UiAction.ScrollDown) // the last row: Settings
        knob(UiAction.ScrollDown) // no row below: stays
        knob(UiAction.Activate)
        assertEquals(Page.SETTINGS, page())
        knob(UiAction.Back) // Settings opens at tab level: Back goes up a page
        assertEquals(Page.APPS, page())
        knob(UiAction.FocusPrev) // a new page is at tab level: the turn switches the tab
        assertEquals(Page.CAR, page())
        knob(UiAction.Home)
        assertEquals(Page.HOME, page())
    }

    @Test
    fun rotatingOnHomeLandsOnMedia() {
        show(Page.HOME)
        knob(UiAction.FocusNext)
        assertEquals(Page.MEDIA, page())
        compose.onNodeWithContentDescription("Car radio").assertExists() // the Media page is really on screen
        // Slide down/up are tab steps too; anticlockwise goes back up the rail and stops at Home (no wrap-around).
        knob(UiAction.ScrollDown)
        assertEquals(Page.CAR, page())
        knob(UiAction.ScrollUp, UiAction.FocusPrev, UiAction.FocusPrev)
        assertEquals(Page.HOME, page())
    }

    @Test
    fun knobBackLeavesThePageLevelAndTheTurnSwitchesTabsAgain() {
        show(Page.CAR)
        knob(UiAction.Activate) // enters: the ring on Original screen
        knob(UiAction.FocusNext) // moves the ring (one item: stays), not the tab
        assertEquals(Page.CAR, page())
        knob(UiAction.Back) // back to tab level, still on Car
        assertEquals(Page.CAR, page())
        assertTrue(fake.stockCommands.isEmpty())
        knob(UiAction.FocusNext)
        assertEquals(Page.APPS, page())
    }

    @Test
    fun aTouchOrANavigationResetsTheKnobToTabLevel() {
        installApps()
        show(Page.APPS)
        knob(UiAction.Activate) // in the page
        compose.onRoot().performTouchInput {
            down(Offset(1500f, 700f))
            cancel()
        }
        compose.waitForIdle()
        knob(UiAction.FocusPrev) // tab level again: previous tab
        assertEquals(Page.CAR, page())
        knob(UiAction.Activate) // in the Car page
        compose.runOnIdle { fake.navigator.navigate(Page.PHONE) }
        compose.waitForIdle()
        compose.runOnIdle { fake.navigator.navigate(Page.CAR) }
        compose.waitForIdle()
        knob(UiAction.FocusNext) // a navigation left the page: tab level
        assertEquals(Page.APPS, page())
    }

    @Test
    fun theKnobCantOpenALockedTileWhileMoving() {
        installApps()
        fake.drivingState.value = DrivingState(speedKmh = 48, moving = true)
        show(Page.APPS)
        knob(UiAction.Activate, UiAction.FocusNext, UiAction.Activate) // Spotify: locked while moving (A12)
        assertTrue(fake.mediaCommands.isEmpty())
        assertEquals(Page.APPS, page())
    }

    @Test
    fun aWarningTakesTheKnobOnlyOffHomeAndMedia() {
        fake.overlays.post(OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on", "The engine is off"))
        show(Page.HOME)
        knob(UiAction.FocusNext) // Home: the turn still switches tabs (the warning covers only a strip)
        assertEquals(Page.MEDIA, page())
        compose.runOnIdle { fake.navigator.navigate(Page.CAR) }
        compose.waitForIdle()
        knob(UiAction.FocusNext, UiAction.ScrollDown) // Car: the warning's Dismiss takes the knob
        assertEquals(Page.CAR, page())
        knob(UiAction.Back) // dismisses it
        assertNull(fake.overlays.visible.value)
        assertEquals(Page.CAR, page())
        knob(UiAction.FocusNext)
        assertEquals(Page.APPS, page())
    }

    @Test
    fun knobOpensTheFocusedTile() {
        installApps()
        show(Page.APPS)
        knob(UiAction.Activate, UiAction.Activate) // first push shows the focus on Waze, second opens it
        assertEquals(1, fake.wazeFullScreen)
    }

    @Test
    fun theCarPageOpensTheOriginalScreenAndOffersNoCameras() {
        show(Page.CAR)
        // No accessible cameras on this car (owner decision 2026-11-21, REQUIREMENTS B2).
        for (label in listOf("Cameras", "Camera views", "Front", "Left", "Right", "Rear")) {
            compose.onAllNodesWithText(label).assertCountEquals(0)
        }
        compose.onNodeWithText("Original screen").performClick()
        compose.waitForIdle()
        assertEquals(listOf(StockMenu.ORIGINAL), fake.stockCommands)
        // The knob: the first push shows the focus on Original screen (the only action), the second opens it.
        knob(UiAction.Activate, UiAction.Activate)
        assertEquals(listOf(StockMenu.ORIGINAL, StockMenu.ORIGINAL), fake.stockCommands)
    }

    @Test
    fun knobDrivesTheCallCardOnOtherPages() {
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        show(Page.MEDIA)
        knob(UiAction.FocusNext, UiAction.FocusNext, UiAction.Activate) // Decline → Answer (right, driver's side)
        assertEquals(1, fake.answered)
        assertEquals(0, fake.hungUp)
        compose.onNodeWithText("Answer").performClick()
        compose.waitForIdle()
        assertEquals(2, fake.answered)
    }

    @Test
    fun phonePageShowsTheCallInsteadOfTheCard() {
        fake.call.value = Samples.incomingCall
        fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
        show(Page.PHONE)
        compose.onAllNodesWithText("Incoming call · Mobile").assertCountEquals(0)
        compose.onNodeWithText("Incoming call").assertExists()
        // Like the card it replaces, the ringing call puts the knob on Answer: one push answers.
        knob(UiAction.Activate)
        assertEquals(1, fake.answered)
        assertEquals(0, fake.hungUp)
        // On another page the card is back.
        compose.runOnIdle { fake.navigator.navigate(Page.CAR) }
        compose.waitForIdle()
        compose.onNodeWithText("Incoming call · Mobile").assertExists()
    }

    @Test
    fun backDismissesAWarningAndTheCarCardStaysAmber() {
        fake.overlays.post(OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on", "The engine is off"))
        show(Page.HOME)
        compose.onNodeWithText("Lights are on", substring = true).assertExists()
        compose.onNodeWithText("Lights on").assertExists() // the car card pill
        knob(UiAction.Back)
        compose.onAllNodesWithText("Lights are on", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Lights on").assertExists()
        compose.onAllNodesWithText("All closed").assertCountEquals(0)
        compose.runOnIdle { fake.overlays.resolve(OverlayEvent.Warning.keyFor("lights")) }
        compose.waitForIdle()
        compose.onNodeWithText("All closed").assertExists()
    }

    @Test
    fun fullScreenAppsLockWhileMoving() {
        fake.drivingState.value = DrivingState(speedKmh = 40, moving = true)
        show(Page.MEDIA)
        compose.onNodeWithContentDescription("YT Music", substring = true).performClick()
        compose.onNodeWithContentDescription("Car radio").performClick()
        compose.waitForIdle()
        assertFalse(fake.mediaCommands.any { it.startsWith("open:") })
        assertEquals(listOf(StockMenu.ORIGINAL), fake.stockCommands) // the car's own screen is fine
        compose.runOnIdle { fake.drivingState.value = DrivingState() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("YT Music").performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:${Packages.YT_MUSIC}"), fake.mediaCommands)
    }

    @Test
    fun emptyHomeLocksTheAppButtonsWhileMoving() {
        fake.mediaState.value = null
        fake.drivingState.value = DrivingState(speedKmh = 40, moving = true)
        show(Page.HOME)
        compose.onNodeWithContentDescription("Open Spotify").performClick()
        compose.waitForIdle()
        assertTrue(fake.mediaCommands.isEmpty())
    }

    @Test
    fun setupCodeIsOnlyEverAQrCodeAndOnlyWhenParked() {
        show(Page.SETTINGS)
        compose.onNodeWithText("Listening for routes").assertExists()
        compose.onNodeWithText("Show setup code").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Hide").assertExists()
        // The topic never appears as text, on screen or in the log.
        compose.onAllNodesWithText("example-topic", substring = true).assertCountEquals(0)
        assertTrue(ShadowLog.getLogs().none { it.msg?.contains("example-topic") == true })
        // Moving hides it and locks the button.
        compose.runOnIdle { fake.drivingState.value = DrivingState(speedKmh = 30, moving = true) }
        compose.waitForIdle()
        compose.onAllNodesWithText("Hide").assertCountEquals(0)
        compose.onNodeWithText("Show setup code").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Hide").assertCountEquals(0)
    }

    @Test
    fun sendToCarIsOffWithoutATopic() {
        fake.publishUrl = null
        show(Page.SETTINGS)
        compose.onNodeWithText("Not set up in this build").assertExists()
        compose.onAllNodesWithText("Show setup code").assertCountEquals(0)
    }

    @Test
    fun routeFromIphoneShowsBrieflyAndNeverOverAnAlert() {
        fake.lastRoute.value = SharedRoute("Harbour Lane", fake.now - 1_000)
        show(Page.HOME)
        compose.onNodeWithText("Route from iPhone", substring = true).assertExists()
        compose.runOnIdle { fake.overlays.post(OverlayEvent.SafetyAlert(listOf(SafetyIssue.BOOT), 20)) }
        compose.waitForIdle()
        compose.onAllNodesWithText("Route from iPhone", substring = true).assertCountEquals(0)
    }

    @Test
    fun anOldRouteIsNotAnnounced() {
        fake.lastRoute.value = SharedRoute("Harbour Lane", fake.now - 60_000)
        show(Page.HOME)
        compose.onAllNodesWithText("Route from iPhone", substring = true).assertCountEquals(0)
    }

    @Test
    fun nextTurnChipShowsOnEveryPageButHome() {
        fake.turn.value = app.clahome.core.NextTurn(app.clahome.core.Maneuver.RIGHT, "300 m", "Harbour Lane", 0)
        show(Page.HOME)
        compose.onAllNodesWithText("300 m").assertCountEquals(0)
        for (p in listOf(Page.MEDIA, Page.PHONE, Page.CAR, Page.APPS, Page.SETTINGS, Page.SPOTIFY_SIGN_IN)) {
            compose.runOnIdle { fake.navigator.navigate(p) }
            compose.waitForIdle()
            compose.onNodeWithText("300 m", substring = true).assertExists()
        }
        // The chip goes back to the map (C3).
        compose.runOnIdle { fake.navigator.navigate(Page.CAR) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Show the map").performClick()
        compose.waitForIdle()
        assertEquals(Page.HOME, fake.navigator.page.value)
    }

    @Test
    fun activeCallTimerOnThePhonePage() {
        fake.call.value = CallState.Active("Alex Morgan", null, sinceMs = fake.now - 95_000)
        show(Page.PHONE)
        compose.onNodeWithText("On call · 1:35").assertExists()
        // Labelled, never colour alone (the page shows the call itself instead of the banner).
        compose.onNodeWithText("Hang up").assertExists()
        knob(UiAction.Activate) // enters the page, ring on Hang up
        assertEquals(0, fake.hungUp)
        knob(UiAction.Activate)
        assertEquals(1, fake.hungUp)
    }

    @Test
    fun carPlayIsOfferedWhileZlinkIsHiddenAndATapGoesToCarPlayOnDemand() {
        installApps() // ZLink hidden: no launcher entry, as on the unit
        show(Page.APPS)
        compose.onNodeWithText("CarPlay").performClick()
        compose.waitForIdle()
        assertEquals(1, fake.carPlayTaps)
        assertEquals("never straight to ZLink", 0, fake.carPlayOpened)
    }

    @Test
    fun carPlayOpensWhileMovingLikeWaze() {
        // A12/B12 (owner decision 2026-11-21): CarPlay and Waze are driving interfaces; other app screens lock.
        installApps() // Spotify is in the default set
        fake.drivingState.value = DrivingState(speedKmh = 40, moving = true)
        show(Page.APPS)
        compose.onNodeWithText("Spotify").performClick()
        compose.onNodeWithText("CarPlay").performClick()
        compose.waitForIdle()
        assertTrue(fake.mediaCommands.isEmpty())
        assertEquals(1, fake.carPlayTaps)
    }

    @Test
    fun theCarPlayTileShowsStartingAndWhyItFailed() {
        installApps()
        show(Page.APPS)
        compose.runOnIdle { fake.carPlayState.value = CarPlayState(CarPlayPhase.STARTING) }
        compose.onNodeWithText("Starting CarPlay\u2026").assertExists()
        compose.runOnIdle { fake.carPlayState.value = CarPlayState(CarPlayPhase.FAILED, CarPlayFailure.DIDNT_APPEAR) }
        compose.onNodeWithText("Didn't start, tap to retry").assertExists()
        compose.onNodeWithText("CarPlay").performClick() // a retry
        compose.runOnIdle { fake.carPlayState.value = CarPlayState(CarPlayPhase.FAILED, CarPlayFailure.NOT_ALLOWED) }
        compose.onNodeWithText("Can't enable CarPlay").assertExists()
        compose.runOnIdle { fake.carPlayState.value = CarPlayState(CarPlayPhase.CONNECTED) }
        compose.onNodeWithText("iPhone connected").assertExists()
        assertEquals(1, fake.carPlayTaps)
    }

    @Test
    fun withoutZlinkTheCarPlayTileSaysNotInstalled() {
        installApps()
        fake.carPlayState.value = CarPlayState(CarPlayPhase.MISSING)
        show(Page.APPS)
        compose.onAllNodesWithText("Not installed").assertCountEquals(1)
        compose.onNodeWithText("CarPlay").performClick()
        compose.waitForIdle()
        assertEquals(0, fake.carPlayTaps)
    }

    @Test
    fun theMercedesTileOpensTheCarsOriginalScreenEvenWhileMoving() {
        installApps("com.android.fmradio")
        fake.drivingState.value = DrivingState(speedKmh = 40, moving = true)
        show(Page.APPS)
        compose.onAllNodesWithText("Radio").assertCountEquals(0) // renamed (owner decision 2026-11-21, B17)
        compose.onNodeWithText("Mercedes").performClick()
        compose.waitForIdle()
        assertEquals(listOf(StockMenu.ORIGINAL), fake.stockCommands) // the stock launcher's main_original, never an app
        assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
        compose.onAllNodesWithText("com.android.fmradio").assertCountEquals(0)
    }

    @Test
    fun simAllowanceStepsThroughTheLimits() {
        show(Page.SETTINGS)
        compose.onNodeWithText("8.4 GB of 10 GB").assertExists()
        compose.onNodeWithText("Limit 10 GB").performClick()
        compose.waitForIdle()
        assertEquals(listOf<Long?>(20_000_000_000L), fake.dataLimits)
        compose.onNodeWithText("Limit 20 GB").assertExists()
        compose.onNodeWithText("8.4 GB of 20 GB").assertExists()
    }

    @Test
    fun simDataUnavailableHasNoAllowanceButton() {
        fake.dataUsageState.value = null
        show(Page.SETTINGS)
        compose.onNodeWithText("Data usage unavailable").assertExists()
        compose.onAllNodesWithText("Limit", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("No limit").assertCountEquals(0)
    }

    @Test
    fun spotifyConnectPickerPinsTheCarWhenParked() {
        show(Page.SPOTIFY_SIGN_IN)
        compose.onNodeWithText("This car in Spotify Connect").assertExists()
        compose.onNodeWithText("Automatic").assertExists()
        compose.onNodeWithText("Automobile · this car").assertExists()
        compose.onNodeWithText("MacBook Air").performClick()
        compose.waitForIdle()
        assertEquals(listOf<String?>("dev-mac"), fake.pinnedDevices)
        compose.onNodeWithText("Computer · this car").assertExists() // shown at once, before the next refresh
        compose.onNodeWithText("Automatic").performClick()
        compose.waitForIdle()
        assertEquals(listOf<String?>("dev-mac", null), fake.pinnedDevices)
        // Moving: no list, nothing to pin (A12).
        compose.runOnIdle { fake.drivingState.value = DrivingState(speedKmh = 40, moving = true) }
        compose.waitForIdle()
        compose.onNodeWithText("Choose when parked.").assertExists()
        compose.onAllNodesWithText("MacBook Air").assertCountEquals(0)
    }

    @Test
    fun staleCarDataSaysNoSignal() {
        fake.withCar(Samples.carParked.copy(stale = true))
        show(Page.HOME)
        compose.onNodeWithText("No signal").assertExists()
        compose.onAllNodesWithText("All closed").assertCountEquals(0)
    }

    private fun installApps(vararg extra: String) {
        val pm = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        (listOf(Packages.WAZE, Packages.SPOTIFY, Packages.YT_MUSIC, Packages.GOOGLE_MAPS, Packages.PLAY_STORE, "com.example.podcasts") + extra).forEach { pkg ->
            val info = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = pkg
                    name = "$pkg.Main"
                    applicationInfo = ApplicationInfo().apply { packageName = pkg }
                }
                nonLocalizedLabel = if (pkg == "com.example.podcasts") "Podcasts" else pkg
            }
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg), info)
            pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
        }
        Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, "24")
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L // Friday 20 November 2026, 17:05 UTC
    }
}
