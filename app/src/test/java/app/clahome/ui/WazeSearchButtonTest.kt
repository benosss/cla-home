package app.clahome.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.clahome.core.Page
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import app.clahome.ui.theme.Tokens
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** The search control on the Waze panel: next to the expand button, opens Waze full screen, Home only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WazeSearchButtonTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        fake = FakeServices(RuntimeEnvironment.getApplication())
    }

    private fun show(page: Page) {
        fake.navigator.navigate(page)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { 0L }) {
                UiModule.Root(fake)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun searchSitsLeftOfTheExpandButtonAndOpensWazeFullScreen() {
        show(Page.HOME)
        val search = compose.onNodeWithContentDescription("Waze search").getBoundsInRoot()
        val expand = compose.onNodeWithContentDescription("Waze full screen").getBoundsInRoot()
        // Bounds are in dp; the layout is in physical px (density 1.5).
        val px = { v: androidx.compose.ui.unit.Dp -> Math.round(with(Density(1.5f)) { v.toPx() }) }
        assertEquals(px(search.top), px(expand.top))
        assertEquals(px(search.bottom) - px(search.top), px(expand.bottom) - px(expand.top))
        assertEquals(WAZE_BUTTON_GAP, px(expand.left) - px(search.right))
        assertEquals(Tokens.WAZE_X + WAZE_SEARCH_X, px(search.left))

        compose.onNodeWithContentDescription("Waze search").performClick()
        compose.waitForIdle()
        assertEquals(1, fake.wazeFullScreen)
    }

    @Test
    fun searchIsOnlyOnHome() {
        show(Page.MEDIA)
        compose.onAllNodesWithContentDescription("Waze search").assertCountEquals(0)
    }
}
