package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.core.SpeedSource
import app.clahome.ui.motion.SoftwareLayers
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import app.clahome.ui.theme.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * G3 / L6 during a page change: a page leaving towards Home never draws over the live Waze map, nor takes its touches,
 * while it fades out (docs/MOTION.md "Page change": never touches the Waze panel). Drawn in software from the window
 * on the paused clock, like the recordings.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapStaysClearTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeServices(RuntimeEnvironment.getApplication())

    /** The Waze card's rect in the layout (px). */
    private val waze = Rect(Tokens.WAZE_X.toFloat(), Tokens.PAD.toFloat(), (Tokens.WAZE_X + Tokens.WAZE_W).toFloat(), (Tokens.PAD + Tokens.USABLE_H).toFloat())

    private fun show(page: Page, driving: DrivingState) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, "24")
        fake.drivingState.value = driving
        // A queue, so Media's Up next fills its right column (over the map's place).
        fake.mediaState.value = Samples.media.copy(
            positionUpdatedAtMs = fake.now,
            queue = (1..6).map { QueueItem("Song $it", "Artist $it", id = it.toLong()) },
        )
        fake.navigator.navigate(page)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { 1_795_194_300_000L }) {
                UiModule.Root(fake)
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    /** The map's pixels as drawn now (the window in software; the panel view is where the map is). */
    private fun mapPixels(): IntArray {
        lateinit var out: IntArray
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            decor.draw(Canvas(bmp))
            val view = checkNotNull(fake.wazeView)
            val at = IntArray(2).also { view.getLocationInWindow(it) }
            out = IntArray(view.width * view.height)
            bmp.getPixels(out, 0, view.width, at[0], at[1], view.width, view.height)
        }
        return out
    }

    private fun leavingForHome(driving: DrivingState) = SoftwareLayers.during {
        show(Page.MEDIA, driving)
        // A Media control where the map will be: an Up next row (the wide rows of the right column).
        val row = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.boundsInRoot }
            .firstOrNull { waze.contains(it.center) && it.width > 300f && it.center.y > waze.top + 160f }
        assertTrue("an Up next row over the map's place", row != null)
        fake.mediaCommands.clear()

        fake.navigator.navigate(Page.HOME)
        val frames = mutableListOf<IntArray>()
        var t = 0L
        for (at in listOf(21L, 50L, 100L, 150L, 200L)) {
            compose.mainClock.advanceTimeBy(at - t, ignoreFrameDuration = true)
            t = at
            frames += mapPixels()
            // A tap on the map while the old page fades out reaches the map, never the old page's row.
            if (at == 50L) {
                compose.onRoot().performTouchInput { click(row!!.center) }
                compose.mainClock.advanceTimeByFrame()
                t += 16
            }
        }
        assertEquals("the leaving page's row took a tap on the map", emptyList<String>(), fake.mediaCommands)
        compose.mainClock.advanceTimeBy(2_000)
        val rest = mapPixels()
        frames.forEachIndexed { i, f ->
            val differing = f.indices.count { f[it] != rest[it] }
            assertEquals("frame $i of Media to Home: $differing map pixels differ from Home at rest", 0, differing)
        }
        assertEquals(Page.HOME, fake.navigator.page.value)
    }

    @Test
    fun aPageLeavingForHomeNeverCoversTheMapParked() =
        leavingForHome(DrivingState(speedKmh = 0, moving = false, night = false, speedSource = SpeedSource.CAN))

    @Test
    fun aPageLeavingForHomeNeverCoversTheMapMoving() =
        leavingForHome(DrivingState(speedKmh = 48, moving = true, night = false, speedSource = SpeedSource.CAN))
}
