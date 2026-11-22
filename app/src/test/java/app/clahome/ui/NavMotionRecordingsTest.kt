package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.clahome.core.Page
import app.clahome.core.Samples
import app.clahome.core.UiAction
import app.clahome.media.ArtColors
import app.clahome.ui.motion.GifWriter
import app.clahome.ui.motion.MotionRecorder
import app.clahome.ui.motion.MotionRecorder.Companion.FRAME_MS
import app.clahome.ui.motion.MotionRecorder.Companion.GIF_H
import app.clahome.ui.motion.MotionRecorder.Companion.GIF_W
import app.clahome.ui.motion.MotionRecorder.Companion.LABEL_H
import app.clahome.ui.motion.MotionRecorder.Companion.SETTLE_MS
import app.clahome.ui.motion.MotionRecorder.Companion.STRIP_H
import app.clahome.ui.motion.MotionRecorder.Companion.STRIP_MS
import app.clahome.ui.motion.MotionRecorder.Companion.STRIP_W
import app.clahome.ui.motion.MotionRecorder.Companion.WALL_MS
import app.clahome.ui.motion.SoftwareLayers
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.TimeZone

/**
 * The navigation moments of docs/MOTION.md recorded for the owner's sign-off, parked and moving: the rail pill, page
 * changes along the rail, the Settings push, the knob focus ring, the settles and the Apps grid's rubber band.
 * Skipped unless run with `-Pmotion.record=true`:
 *     scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*NavMotionRecordings*' --console=plain
 * Output: app/build/outputs/motion/<moment>_<parked|moving>.gif and _strip.png like the shared recordings, plus a
 * _zoom_strip.png of the part that moves (the rail is 112 px of 1920: too small to judge in the full-screen strip).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class NavMotionRecordingsTest(private val variant: MotionRecorder.Variant) {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** The rail pill glides two items down, Media to Car (no clock change: the pill alone). */
    @Test
    fun railPill() = check(
        recorder().record("rail_pill", Page.MEDIA, zoom = RAIL) {
            before { down(railItem("Car")) }
            at(0) { up() }
        },
    )

    /** Down the rail, Home to Media (a knob turn at tab level): the page rises 24 px, the rail clock comes in. */
    @Test
    fun pageDown() = check(recorder().record("page_down", Page.HOME, zoom = PAGE) { at(0) { knob(UiAction.FocusNext) } })

    /** Up the rail, Car to Phone: the page drops 24 px. */
    @Test
    fun pageUp() = check(recorder().record("page_up", Page.CAR, zoom = PAGE) { at(0) { knob(UiAction.FocusPrev) } })

    /** Apps to Settings: a 120 px push from the right. */
    @Test
    fun settingsPush() = check(
        recorder().record("settings_push", Page.APPS, zoom = PAGE) {
            before { down(textNode("Settings")) }
            at(0) { up() }
        },
    )

    /** Settings back to Apps (the knob's Back): the push in reverse. */
    @Test
    fun settingsBack() = check(recorder().record("settings_back", Page.SETTINGS, zoom = PAGE) { at(0) { knob(UiAction.Back) } })

    /** The knob ring glides from Waze to Spotify, then (a fast second turn) on to YT Music. */
    @Test
    fun focusGlide() = check(
        recorder().record("focus_glide", Page.APPS, zoom = APPS_ROW, setup = { knobBeforeSettle = listOf(UiAction.Activate) }) {
            at(0) { knob(UiAction.FocusNext) }
            at(150) { knob(UiAction.FocusNext) }
        },
    )

    /** The knob push enters Apps: the ring fades in on Waze and settles from 1.04. */
    @Test
    fun focusAppear() = check(recorder().record("focus_appear", Page.APPS, zoom = APPS_ROW) { at(0) { knob(UiAction.Activate) } })

    /** Back to Home from another app: the page content settles in (scale 1.03 and alpha 0.6 to rest; moving alpha only). */
    @Test
    fun homeSettle() = check(
        recorder().record("home_settle", Page.HOME, zoom = HOME_LEFT) {
            prepare { stop() }
            before { start() }
        },
    )

    /** The boot's first frame: the rail, the info column and the music card settle, 30 ms apart (parked only). */
    @Test
    fun bootSettle() = check(recorder().apply { bootGate = BootGate { true } }.record("boot_settle", Page.HOME, zoom = HOME_LEFT, fromFirstFrame = true) {})

    /** The Apps grid pulled down past its top edge (rubber band), released at 250 ms: it springs back. */
    @Test
    fun appsOverscroll() = check(
        recorder().record("apps_overscroll", Page.APPS, zoom = APPS_ROW) {
            val from = Offset(700f, 300f)
            before { downAt(from) }
            for (i in 1..7) at(i * FRAME_MS) { moveTo(from + Offset(0f, i * 45f)) }
            at(250) { up() }
        },
    )

    private fun recorder() = NavRecorder(compose, variant)

    private fun check(files: List<File>) = files.forEach { assertTrue("${it.path} written", it.length() > 0) }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = MotionRecorder.Variant.entries.map { arrayOf<Any>(it) }

        /** Zoom areas (px of the 1920 x 720 screen). */
        val RAIL = android.graphics.Rect(1760, 0, 1920, 720)
        val PAGE = android.graphics.Rect(0, 0, 800, 300)
        val APPS_ROW = android.graphics.Rect(0, 0, 900, 360)
        val HOME_LEFT = android.graphics.Rect(0, 0, 1040, 390)
    }
}

/**
 * Records a navigation moment of the real UI, like the shared MotionRecorder (Root from [FakeServices] at 1920x720,
 * LocalAnimate on, paused test clock, a frame every 33 ms), with what these moments need on top: the lifecycle (for
 * the resume settle), the boot gate, recording from the very first frame (the boot settle), finger drags, and a
 * zoomed strip of the part that moves.
 */
internal class NavRecorder(private val compose: AndroidComposeTestRule<*, ComponentActivity>, private val variant: MotionRecorder.Variant) {

    val fake = FakeServices(RuntimeEnvironment.getApplication())
    var bootGate: BootGate = BootGate { false }
    var knobBeforeSettle: List<UiAction> = emptyList()
    private val owner = TestLifecycleOwner()
    private val out = File("build/outputs/motion")

    /** What happens during a recording. */
    inner class Script {
        internal val steps = sortedMapOf<Long, MutableList<() -> Unit>>()
        internal val prepares = mutableListOf<() -> Unit>()
        internal val befores = mutableListOf<() -> Unit>()

        /** After the UI has settled, before anything is captured (e.g. the activity goes into the background). */
        fun prepare(action: () -> Unit) {
            prepares += action
        }

        /** Right before the first frame is captured. */
        fun before(action: () -> Unit) {
            befores += action
        }

        /** At [ms] after the trigger, after that instant's frame is captured. */
        fun at(ms: Long, action: () -> Unit) {
            steps.getOrPut(ms) { mutableListOf() } += action
        }

        fun knob(action: UiAction) {
            fake.uiActions.tryEmit(action)
        }

        fun down(node: SemanticsNode) = downAt(node.boundsInRoot.center)
        fun downAt(at: Offset) = compose.onRoot().performTouchInput { down(at) }
        fun moveTo(at: Offset) = compose.onRoot().performTouchInput { moveTo(at) }
        fun up() = compose.onRoot().performTouchInput { up() }
        fun railItem(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode()
        fun textNode(text: String) = compose.onNodeWithText(text).fetchSemanticsNode()
        fun stop() {
            owner.registry.currentState = Lifecycle.State.CREATED
        }
        fun start() {
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
    }

    fun record(
        moment: String,
        page: Page,
        durationMs: Long = 700,
        zoom: android.graphics.Rect? = null,
        fromFirstFrame: Boolean = false,
        setup: NavRecorder.() -> Unit = {},
        trigger: Script.() -> Unit,
    ): List<File> {
        assumeTrue("Recordings run only with -Pmotion.record=true", System.getProperty("motion.record") == "true")
        return SoftwareLayers.during {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
            Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, "24")
            fake.drivingState.value = variant.driving
            fake.mediaState.value = oceanStatic()
            setup()
            fake.navigator.navigate(page)
            compose.mainClock.autoAdvance = false
            compose.setContent {
                CompositionLocalProvider(
                    LocalAnimate provides true,
                    LocalWallClock provides { WALL_MS },
                    LocalLifecycleOwner provides owner,
                    LocalBootGate provides bootGate,
                ) {
                    UiModule.Root(fake)
                }
            }
            val script = Script().apply(trigger)
            if (!fromFirstFrame) {
                compose.mainClock.advanceTimeBy(SETTLE_MS)
                knobBeforeSettle.forEach { fake.uiActions.tryEmit(it) }
                if (knobBeforeSettle.isNotEmpty()) compose.mainClock.advanceTimeBy(SETTLE_MS)
                script.prepares.forEach { it() }
                compose.mainClock.advanceTimeBy(FRAME_MS)
            }
            script.befores.forEach { it() }

            val grid = (0..durationMs step FRAME_MS).toSortedSet()
            val times = (grid + STRIP_MS.filter { it <= durationMs } + script.steps.keys.filter { it <= durationMs }).toSortedSet()
            val gifFrames = mutableListOf<IntArray>()
            val stripFrames = sortedMapOf<Long, Bitmap>()
            val zoomFrames = sortedMapOf<Long, Bitmap>()
            var now = 0L
            for (t in times) {
                if (t > now) compose.mainClock.advanceTimeBy(t - now, ignoreFrameDuration = true)
                now = t
                val needGif = t in grid
                val needStrip = t in STRIP_MS
                if (needGif || needStrip) {
                    val frame = capture()
                    if (needGif) gifFrames += pixels(scaled(frame, GIF_W, GIF_H))
                    if (needStrip) {
                        stripFrames[t] = scaled(frame, STRIP_W, STRIP_H)
                        if (zoom != null) zoomFrames[t] = crop(frame, zoom)
                    }
                }
                script.steps[t]?.forEach { it() }
            }

            out.mkdirs()
            val name = "${moment}_${variant.label}"
            val gif = File(out, "$name.gif").also { GifWriter.write(it, gifFrames, GIF_W, GIF_H, delaysCs = { i -> if (i % 3 == 2) 4 else 3 }) }
            val strip = File(out, "${name}_strip.png").also { write(it, strip(stripFrames, STRIP_W, STRIP_H)) }
            val zoomed = if (zoomFrames.isEmpty()) emptyList() else {
                val first = zoomFrames.values.first()
                val columns = if (first.width > first.height) 4 else STRIP_MS.size
                listOf(File(out, "${name}_zoom_strip.png").also { write(it, strip(zoomFrames, first.width, first.height, columns)) })
            }
            listOf(gif, strip) + zoomed
        }
    }

    private fun oceanStatic() = Samples.media.copy(
        title = "Ocean Static",
        artist = "Tidewater",
        album = "Low Tide Radio",
        art = fake.mediaState.value?.art,
        colors = ArtColors.fromSwatches(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()),
        positionUpdatedAtMs = fake.now,
    )

    /** The window at the paused clock's current frame, drawn in software (see MotionRecorder). */
    private fun capture(): Bitmap {
        lateinit var bmp: Bitmap
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
        }
        return bmp
    }

    /** [area] of [src] at full size, or scaled down to [ZOOM_MAX_W] wide (sharp enough to judge a 4 px ring). */
    private fun crop(src: Bitmap, area: android.graphics.Rect): Bitmap {
        val part = Bitmap.createBitmap(src, area.left, area.top, area.width(), area.height())
        if (part.width <= ZOOM_MAX_W) return part
        return Bitmap.createScaledBitmap(part, ZOOM_MAX_W, part.height * ZOOM_MAX_W / part.width, true)
    }

    private fun scaled(src: Bitmap, w: Int, h: Int): Bitmap {
        var img = src
        while (img.width / 2 >= w) img = Bitmap.createScaledBitmap(img, img.width / 2, img.height / 2, true)
        return if (img.width == w && img.height == h) img else Bitmap.createScaledBitmap(img, w, h, true)
    }

    /** The [STRIP_MS] frames side by side, [columns] to a row, each labelled with its time. */
    private fun strip(frames: Map<Long, Bitmap>, w: Int, h: Int, columns: Int = STRIP_MS.size): Bitmap {
        val rows = (STRIP_MS.size + columns - 1) / columns
        val img = Bitmap.createBitmap(w * columns, (h + LABEL_H) * rows, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(img)
        canvas.drawColor(0xFF101014.toInt())
        val line = Paint().apply { color = 0xFF3A3A40.toInt() }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE6E8EB.toInt()
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        STRIP_MS.forEachIndexed { i, t ->
            val x = (i % columns * w).toFloat()
            val y = (i / columns * (h + LABEL_H)).toFloat()
            frames[t]?.let { canvas.drawBitmap(it, x, y, null) }
            canvas.drawLine(x, y, x, y + h + LABEL_H, line)
            canvas.drawText("$t ms", x + 12f, y + h + 23f, label)
        }
        return img
    }

    private fun write(f: File, b: Bitmap) = FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private companion object {
        const val ZOOM_MAX_W = 640
    }
}

/** A lifecycle the test drives (the resume settle): starts RESUMED. */
internal class TestLifecycleOwner : LifecycleOwner {
    val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
}
