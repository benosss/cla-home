package app.clahome.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.clahome.core.StartupCoverState
import app.clahome.ui.overlay.StartupCover
import app.clahome.ui.theme.LocalAnimate
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.TimeZone
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The switch-on cover (design 4a "Clean") at 1920x720 / density 240, at the doc's three moments of a 15 s worst
 * case: the ignition sweep with its trail, the wait for Waze, and the redline slam at ready.
 * `scripts/gradle-locked.sh recordRoborazziDebug --tests app.clahome.ui.StartupCoverScreenshotTest` writes
 * src/test/screenshots/ui/cover_<name>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupCoverScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
    }

    private fun shoot(name: String, state: StartupCoverState, atMs: Long) {
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false) {
                StartupCover(state = state, nowMs = { atMs }, wallMs = WALL_MS, is24h = true, outsideTempC = 14f)
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/ui/cover_$name.png")
    }

    @Test fun sweep() = shoot("sweep", StartupCoverState(startedAtMs = 0L), 200L)

    @Test fun waitingForWaze() = shoot("waiting", StartupCoverState(startedAtMs = 0L, musicDoneAtMs = 2_600L), 8_000L)

    @Test
    fun slam() = shoot(
        "slam",
        StartupCoverState(startedAtMs = 0L, musicDoneAtMs = 2_600L, navDoneAtMs = 14_100L, homeDoneAtMs = 14_100L, readyAtMs = 14_600L),
        14_800L,
    )

    private companion object {
        /** Monday 23 November 2026, 08:30 in London. */
        const val WALL_MS = 1_795_422_600_000L
    }
}
