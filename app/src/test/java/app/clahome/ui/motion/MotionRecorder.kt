package app.clahome.ui.motion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.SpeedSource
import app.clahome.ui.FakeServices
import app.clahome.ui.UiModule
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.Assume.assumeTrue
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.FileOutputStream
import java.util.TimeZone
import kotlin.math.abs

/**
 * Records a catalogue moment of the real UI for the owner (docs/MOTION.md "Verification", REQUIREMENTS L9): Root
 * rendered from [FakeServices] at 1920x720 like the screenshot tests, but with LocalAnimate = true and a paused
 * test clock. From the trigger it captures a frame every 33 ms for [durationMs] and writes
 *  - build/outputs/motion/<moment>_<parked|moving>.gif: 960x360, 30 fps, looping;
 *  - build/outputs/motion/<moment>_<parked|moving>_strip.png: the frames at 0, 50, 100, 150, 200, 300, 450 and
 *    600 ms side by side, 480x180 each, each labelled with its time.
 * Runs only with `-Pmotion.record=true`:
 *     scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*MotionRecordings*' --console=plain
 */
internal class MotionRecorder(private val compose: AndroidComposeTestRule<*, ComponentActivity>, private val variant: Variant) {

    enum class Variant(val label: String, val driving: DrivingState) {
        PARKED("parked", DrivingState(speedKmh = 0, moving = false, night = false, speedSource = SpeedSource.CAN)),
        MOVING("moving", DrivingState(speedKmh = 48, moving = true, night = false, speedSource = SpeedSource.CAN)),
    }

    /** What happens during a recording, at times from the trigger (ms). */
    class Script internal constructor(private val recorder: MotionRecorder) {
        internal val steps = sortedMapOf<Long, MutableList<() -> Unit>>()

        /** Runs [action] at [ms] after the trigger (after that instant's frame is captured). */
        fun at(ms: Long, action: () -> Unit) {
            steps.getOrPut(ms) { mutableListOf() } += action
        }

        /** A finger down on [node]'s centre at [downAt] and up at [upAt]. */
        fun press(node: () -> SemanticsNode, downAt: Long = 0, upAt: Long = 180) {
            at(downAt) { recorder.touch(node(), down = true) }
            at(upAt) { recorder.touch(node(), down = false) }
        }
    }

    val fake = FakeServices(RuntimeEnvironment.getApplication())
    private val out = File("build/outputs/motion")

    /**
     * Renders [page] after [setup], lets it settle, then plays [trigger] and records [moment] for [durationMs].
     * Returns the GIF and strip files it wrote.
     */
    fun record(moment: String, page: Page = Page.HOME, durationMs: Long = 700, setup: (FakeServices) -> Unit = {}, trigger: Script.() -> Unit): List<File> {
        assumeTrue("Recordings run only with -Pmotion.record=true", System.getProperty("motion.record") == "true")
        return SoftwareLayers.during {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
            Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, "24")
            fake.drivingState.value = variant.driving
            setup(fake)
            fake.navigator.navigate(page)
            compose.mainClock.autoAdvance = false
            compose.setContent {
                CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { WALL_MS }) {
                    UiModule.Root(fake)
                }
            }
            // Settle: first composition, page fade, the colour crossfades.
            compose.mainClock.advanceTimeBy(SETTLE_MS)

            val script = Script(this).apply(trigger)
            val grid = (0..durationMs step FRAME_MS).toSortedSet()
            val times = (grid + STRIP_MS.filter { it <= durationMs } + script.steps.keys.filter { it <= durationMs }).toSortedSet()
            val gifFrames = mutableListOf<IntArray>()
            val stripFrames = sortedMapOf<Long, Bitmap>()
            var now = 0L
            for (t in times) {
                if (t > now) compose.mainClock.advanceTimeBy(t - now, ignoreFrameDuration = true)
                now = t
                val needGif = t in grid
                val needStrip = t in STRIP_MS
                if (needGif || needStrip) {
                    val frame = capture()
                    if (needGif) gifFrames += pixels(scaled(frame, GIF_W, GIF_H))
                    if (needStrip) stripFrames[t] = scaled(frame, STRIP_W, STRIP_H)
                }
                script.steps[t]?.forEach { it() }
            }

            out.mkdirs()
            val name = "${moment}_${variant.label}"
            // 30 fps: delays of 3, 3, 4 hundredths, exactly 10 frames per 330 ms. Loops forever.
            val gif = File(out, "$name.gif").also { GifWriter.write(it, gifFrames, GIF_W, GIF_H, delaysCs = { i -> if (i % 3 == 2) 4 else 3 }) }
            val strip = File(out, "${name}_strip.png").also { f -> FileOutputStream(f).use { strip(stripFrames).compress(Bitmap.CompressFormat.PNG, 100, it) } }
            listOf(gif, strip)
        }
    }

    /** The on-screen play/pause button (the 92 px metal circle). */
    fun playButton(): SemanticsNode = clickables().single { near(it.boundsInRoot.width, 92f) && near(it.boundsInRoot.height, 92f) }

    /** Every tappable on screen. */
    fun clickables(): List<SemanticsNode> = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()

    private fun near(a: Float, b: Float) = abs(a - b) < 2f

    internal fun touch(node: SemanticsNode, down: Boolean) {
        val c = node.boundsInRoot.center
        compose.onRoot().performTouchInput { if (down) down(c) else up() }
    }

    /**
     * The window as it is at the paused clock's current frame, drawn in software (captureToImage would wait for a
     * real frame, which never comes while the clock is paused). Compose layers draw their content directly then.
     */
    private fun capture(): Bitmap {
        lateinit var bmp: Bitmap
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
        }
        return bmp
    }

    private fun scaled(src: Bitmap, w: Int, h: Int): Bitmap {
        // Halve in steps (bilinear each time) so thin lines and text stay smooth, not aliased.
        var img = src
        while (img.width / 2 >= w) img = Bitmap.createScaledBitmap(img, img.width / 2, img.height / 2, true)
        return if (img.width == w && img.height == h) img else Bitmap.createScaledBitmap(img, w, h, true)
    }

    private fun strip(frames: Map<Long, Bitmap>): Bitmap {
        val img = Bitmap.createBitmap(STRIP_W * STRIP_MS.size, STRIP_H + LABEL_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(img)
        canvas.drawColor(0xFF101014.toInt())
        val line = Paint().apply { color = 0xFF3A3A40.toInt() }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE6E8EB.toInt()
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        STRIP_MS.forEachIndexed { i, t ->
            val x = (i * STRIP_W).toFloat()
            frames[t]?.let { canvas.drawBitmap(it, x, 0f, null) }
            canvas.drawLine(x, 0f, x, img.height.toFloat(), line)
            canvas.drawText("$t ms", x + 12f, STRIP_H + 23f, label)
        }
        return img
    }

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    companion object {
        const val FRAME_MS = 33L
        val STRIP_MS = listOf(0L, 50L, 100L, 150L, 200L, 300L, 450L, 600L)
        const val GIF_W = 960
        const val GIF_H = 360
        const val STRIP_W = 480
        const val STRIP_H = 180
        const val LABEL_H = 32
        const val SETTLE_MS = 2_000L
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time
    }
}
