package app.clahome.ui.components

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.clahome.core.AppServices
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.QuickControlsState
import app.clahome.core.QuickToggleAction
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleState
import app.clahome.core.QuickToggles
import app.clahome.core.SafetyIssue
import app.clahome.core.SystemControls
import app.clahome.ui.FakeServices
import app.clahome.ui.UiModule
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import app.clahome.ui.theme.Tokens
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/** The Home quick controls: the status line opens them, each control calls the system once, goldens of the panel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickControlsTest {

    @get:Rule
    val compose = createComposeRule()

    private class Recording(initial: QuickControlsState) : QuickToggles {
        override val state = MutableStateFlow(initial)
        val toggled = mutableListOf<QuickToggleKind>()
        override fun toggle(kind: QuickToggleKind) {
            toggled += kind
        }
    }

    private val normal = QuickControlsState(
        wifi = QuickToggleState(QuickToggleKind.WIFI, on = true, detail = "On"),
        mobileData = QuickToggleState(QuickToggleKind.MOBILE_DATA, on = false, detail = "Off"),
        phoneBluetooth = QuickToggleState(
            QuickToggleKind.PHONE_BLUETOOTH,
            on = true,
            detail = "iPhone connected",
            action = QuickToggleAction.OPEN_STOCK_SCREEN,
        ),
    )

    /** Moving, Wi-Fi switching on, mobile data not permitted on this install. */
    private val limited = QuickControlsState(
        wifi = QuickToggleState(QuickToggleKind.WIFI, on = true, busy = true, detail = "Turning on…"),
        mobileData = QuickToggleState(QuickToggleKind.MOBILE_DATA, on = true, enabled = false, detail = "Needs deploy/install.sh"),
        phoneBluetooth = QuickToggleState(
            QuickToggleKind.PHONE_BLUETOOTH,
            on = true,
            enabled = false,
            detail = "When parked",
            action = QuickToggleAction.OPEN_STOCK_SCREEN,
            lockedWhileMoving = true,
        ),
    )

    private val wifi = ConnectivityState(kind = ConnectionKind.WIFI, bars = 3, phoneName = "iPhone", internet = true)
    private val overlays = MutableStateFlow<OverlayEvent?>(null)

    private fun statusLine(toggles: QuickToggles?) {
        compose.setContent {
            val binding = toggles?.let { QuickControlsBinding(it, overlays) }
            CompositionLocalProvider(LocalAnimate provides false, LocalQuickControls provides binding) {
                Box(Modifier.background(Tokens.Background).padding(start = 107.dp, top = 33.dp)) {
                    QuickControlsStatusLine(wifi)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun panelIsOpen() = compose.onAllNodes(androidx.compose.ui.test.hasText("Quick controls")).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aTapOnTheStatusLineOpensThePanelAndEachControlIsOneTap() {
        val toggles = Recording(normal)
        statusLine(toggles)
        assertFalse(panelIsOpen())
        compose.onNodeWithContentDescription("Quick controls").performClick()
        compose.waitForIdle()
        assertTrue(panelIsOpen())

        compose.onNodeWithContentDescription("Mobile data").performClick()
        compose.onNodeWithContentDescription("Wi-Fi").performClick()
        compose.waitForIdle()
        assertEquals(listOf(QuickToggleKind.MOBILE_DATA, QuickToggleKind.WIFI), toggles.toggled)
        assertTrue("switches keep the panel open", panelIsOpen())

        // Phone Bluetooth opens the stock phone screen over us: the panel closes.
        compose.onNodeWithContentDescription("Phone Bluetooth").performClick()
        compose.waitForIdle()
        assertEquals(QuickToggleKind.PHONE_BLUETOOTH, toggles.toggled.last())
        assertFalse(panelIsOpen())
    }

    @Test
    fun disabledAndBusyControlsIgnoreTaps() {
        val toggles = Recording(limited)
        statusLine(toggles)
        compose.onNodeWithContentDescription("Quick controls").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Mobile data").performClick()
        compose.onNodeWithContentDescription("Wi-Fi").performClick()
        compose.onNodeWithContentDescription("Phone Bluetooth").performClick()
        compose.waitForIdle()
        assertTrue(toggles.toggled.isEmpty())
        compose.onNodeWithText("Needs deploy/install.sh").assertExists()
        compose.onNodeWithText("When parked").assertExists()
    }

    @Test
    fun theTouchAreaReachesAboveTheText() {
        statusLine(Recording(normal))
        val text = compose.onNodeWithText("Wi-Fi").getBoundsInRoot()
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        compose.onRoot().performTouchInput {
            // 20 px above the text's top edge: outside the text, inside the 96 px touch band.
            click(Offset(text.left.value * density + 10f, text.top.value * density - 20f))
        }
        compose.waitForIdle()
        assertTrue(panelIsOpen())
    }

    @Test
    fun theCloseButtonAndASafetyAlertCloseThePanel() {
        statusLine(Recording(normal))
        compose.onNodeWithContentDescription("Quick controls").performClick()
        compose.onNodeWithContentDescription("Close quick controls").performClick()
        compose.waitForIdle()
        assertFalse(panelIsOpen())

        compose.onNodeWithContentDescription("Quick controls").performClick()
        compose.waitForIdle()
        assertTrue(panelIsOpen())
        overlays.value = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_FRONT_RIGHT), 12)
        compose.waitForIdle()
        assertFalse("the panel must not cover a safety banner", panelIsOpen())
    }

    @Test
    fun withoutTheSystemBindingTheStatusLineIsPlainText() {
        statusLine(null)
        compose.onNodeWithText("Wi-Fi").assertExists()
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Quick controls")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun uiModuleWiresTheStatusLineToTheSystemControls() {
        val app = RuntimeEnvironment.getApplication()
        val fake = FakeServices(app)
        val toggles = Recording(normal)
        val graph = object : AppServices by fake {
            override val systemControls: SystemControls = object : SystemControls by fake.systemControls {
                override val quickToggles: QuickToggles = toggles
            }
        }
        fake.navigator.navigate(Page.HOME)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) { UiModule.Root(graph) }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Quick controls").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Mobile data").performClick()
        compose.waitForIdle()
        assertEquals(listOf(QuickToggleKind.MOBILE_DATA), toggles.toggled)
    }

    /** The real Home with quick toggles that record, at the unit's 1920x720 px (robolectric.properties). */
    private fun realHome(toggles: QuickToggles) {
        val app = RuntimeEnvironment.getApplication()
        val fake = FakeServices(app)
        val graph = object : AppServices by fake {
            override val systemControls: SystemControls = object : SystemControls by fake.systemControls {
                override val quickToggles: QuickToggles = toggles
            }
        }
        fake.navigator.navigate(Page.HOME)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) { UiModule.Root(graph) }
        }
        compose.waitForIdle()
    }

    /** A tap at screen px ([x], [y]) on the real Home; true if it opened the panel (which is then closed again). */
    private fun tapOpensPanel(x: Float, y: Float): Boolean {
        compose.onRoot().performTouchInput { click(Offset(x, y)) }
        compose.waitForIdle()
        val opened = panelIsOpen()
        if (opened) {
            compose.onNodeWithContentDescription("Close quick controls").performClick()
            compose.waitForIdle()
        }
        return opened
    }

    /**
     * Seen on the car: a tap on "Wi-Fi" at about x=250, y=62 didn't open the panel. On the real Home layout, that tap
     * and taps anywhere across the info column's width, within the 96 px band, open it.
     */
    @Test
    fun onTheRealHomeATapAnywhereOnTheStatusRowOpensThePanel() {
        realHome(Recording(normal))
        // The fakes report SIM 4G; the label sits where "Wi-Fi" did on the car.
        val wifi = compose.onNodeWithText(app.clahome.ui.home.connectionLabel(app.clahome.core.Samples.connectivity)).getBoundsInRoot()
        val density = compose.onRoot().fetchSemanticsNode().layoutInfo.density.density
        val lineTop = wifi.top.value * density
        val lineBottom = wifi.bottom.value * density
        val cardLeft = Tokens.CONTENT_X.toFloat()
        val cardRight = (Tokens.CONTENT_X + Tokens.INFO_W).toFloat()
        val cardTop = Tokens.PAD.toFloat()
        val bandTop = maxOf(cardTop, (lineTop + lineBottom) / 2 - QuickControlsSpec.TOUCH_H / 2f)
        val bandBottom = bandTop + QuickControlsSpec.TOUCH_H

        // Where the owner tapped (the "Wi-Fi" label): 90 px into the card, y=62.
        assertTrue("the tap from the car", tapOpensPanel(cardLeft + 90f, 62f))
        assertTrue("on the label itself", tapOpensPanel(wifi.left.value * density + 4f, (lineTop + lineBottom) / 2))
        assertTrue("the card's left padding", tapOpensPanel(cardLeft + 6f, (lineTop + lineBottom) / 2))
        assertTrue("the far right of the info column", tapOpensPanel(cardRight - 6f, (lineTop + lineBottom) / 2))
        assertTrue("top of the band", tapOpensPanel(cardLeft + 200f, bandTop + 3f))
        assertTrue("bottom of the band", tapOpensPanel(cardLeft + 200f, bandBottom - 3f))
        assertTrue("at least 80 px tall", bandBottom - bandTop >= 80f)

        assertFalse("outside the card: the music card", tapOpensPanel(cardRight + 40f, (lineTop + lineBottom) / 2))
        assertFalse("below the band: the clock", tapOpensPanel(cardLeft + 200f, bandBottom + 30f))
    }

    @Test
    fun theTouchBandSpansTheCardAndStaysInsideItsTop() {
        val band = QuickControlsSpec.touchBand(lineWidth = 336, lineHeight = 30, cardInset = androidx.compose.ui.unit.IntOffset(32, 26))
        assertEquals(-32, band.x)
        assertEquals(400, band.width)
        assertEquals("clamped at the card's top edge", -26, band.y)
        assertEquals(96, band.height)
        val tall = QuickControlsSpec.touchBand(lineWidth = 336, lineHeight = 80, cardInset = androidx.compose.ui.unit.IntOffset(32, 26))
        assertEquals("centred when that fits", -8, tall.y)
    }

    // ---- Goldens ----

    private fun panel(state: QuickControlsState, name: String) {
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false) {
                Box(Modifier.background(Tokens.Background).padding(16.dp)) {
                    QuickControlsPanel(state, onToggle = {}, onClose = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/$name.png")
    }

    @Test fun quickControls() = panel(normal, "quick_controls")

    @Test fun quickControlsLimited() = panel(limited, "quick_controls_limited")

    /** The panel where it opens on the car: over the time card, clear of the Waze panel (G3). */
    @OptIn(ExperimentalRoborazziApi::class)
    @Test
    fun quickControlsOnHome() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        val app = RuntimeEnvironment.getApplication()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        val fake = FakeServices(app)
        val graph = object : AppServices by fake {
            override val systemControls: SystemControls = object : SystemControls by fake.systemControls {
                override val quickToggles: QuickToggles = Recording(normal)
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { WALL_MS }) { UiModule.Root(graph) }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Quick controls").performClick()
        compose.waitForIdle()
        captureScreenRoboImage("src/test/screenshots/ui/quick_controls_home.png")
    }

    private companion object {
        /** Same wall clock as the other screenshots. */
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L
    }
}
