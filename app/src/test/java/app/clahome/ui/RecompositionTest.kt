package app.clahome.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.VisualizerSource
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/**
 * REQUIREMENTS J2 / A4: the background drifts and the visualiser moves every frame, and speed changes make both
 * livelier, without recomposing the Root or the page. Only draw code reads the per-frame state.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecompositionTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        fake = FakeServices(RuntimeEnvironment.getApplication())
        RecomposeProbe.reset()
        RecomposeProbe.enabled = true
    }

    @After
    fun tearDown() {
        RecomposeProbe.enabled = false
    }

    private fun animatedRoot(page: Page) {
        fake.navigator.navigate(page)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    private fun driveFor(seconds: Int) {
        repeat(seconds * 10) { i ->
            // ~10 Hz speed updates while accelerating from 10 to 60 km/h, and a fresh visualiser frame each time.
            fake.drivingState.value = DrivingState(speedKmh = 10 + i % 50, moving = true)
            fake.levelsState.value = FloatArray(VisualizerSource.BANDS) { b -> FakeServices.sampleLevel((b + i) % VisualizerSource.BANDS) }
            compose.mainClock.advanceTimeBy(100)
        }
    }

    @Test
    fun homeAnimatesWithoutRecomposing() {
        fake.drivingState.value = DrivingState(speedKmh = 10, moving = true)
        animatedRoot(Page.HOME)
        val root = RecomposeProbe.count("Root")
        val home = RecomposeProbe.count("Page:HOME")
        assertTrue(root >= 1 && home >= 1)
        driveFor(seconds = 3)
        assertEquals("Root recomposed during animation", root, RecomposeProbe.count("Root"))
        assertEquals("Home recomposed during animation", home, RecomposeProbe.count("Page:HOME"))
    }

    @Test
    fun mediaPageAnimatesWithoutRecomposing() {
        fake.drivingState.value = DrivingState(speedKmh = 10, moving = true)
        animatedRoot(Page.MEDIA)
        val root = RecomposeProbe.count("Root")
        val media = RecomposeProbe.count("Page:MEDIA")
        driveFor(seconds = 3)
        assertEquals(root, RecomposeProbe.count("Root"))
        assertEquals(media, RecomposeProbe.count("Page:MEDIA"))
    }

    @Test
    fun movingAndNightFlipsDoRecompose() {
        animatedRoot(Page.HOME)
        val root = RecomposeProbe.count("Root")
        fake.drivingState.value = DrivingState(speedKmh = 20, moving = true, night = true)
        compose.mainClock.advanceTimeBy(100)
        assertTrue(RecomposeProbe.count("Root") > root)
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L
    }
}
