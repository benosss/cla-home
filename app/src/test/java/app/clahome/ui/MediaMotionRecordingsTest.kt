package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import app.clahome.core.MediaState
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.core.StockStatus
import app.clahome.media.ArtColors
import app.clahome.ui.motion.GifWriter
import app.clahome.ui.motion.MotionRecorder
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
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
 * The media area's catalogue moments for the owner's sign-off (docs/MOTION.md "Verification"): track change, play /
 * pause, the artwork flight between Home and Media, the clock and car-card rolls, stale data and the glow on wake.
 * Parked and moving where the driving rules change the moment; parked only where they don't (the digit roll is
 * 0.4 em in both, the stale grey and the wake fade are time-based colour changes).
 * Skipped unless run with `-Pmotion.record=true`:
 *     scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*MotionRecordings*' --console=plain
 * Output: app/build/outputs/motion/<moment>_<parked|moving>.gif and _strip.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class MediaMotionRecordingsTest(private val variant: MotionRecorder.Variant) {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /**
     * The recorder draws each frame in software, but on API 28 an explicit Compose GraphicsLayer (the shared
     * artwork's layer, always there parked) is a RenderNode that only a hardware canvas can draw: it crashes the
     * capture. So this test's layers use the View-based fallback Compose has for devices without RenderNode support,
     * told to keep a Picture of its content as it does where a software canvas may draw it. Same pixels; both
     * switches are put back afterwards so no other test sees them.
     */
    @Before
    fun softwareLayers() = SoftwareLayers.set(true)

    @After
    fun restoreLayers() = SoftwareLayers.set(false)

    private val parkedOnly get() = assumeTrue("Same behaviour moving: recorded parked only", variant == MotionRecorder.Variant.PARKED)

    /** Track change, next: the new song slides in from the right (the queue says it was next). */
    @Test
    fun trackNext() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("track_next", durationMs = TRACK_MS, setup = { it.mediaState.value = ocean(it) }) {
            at(0) { recorder.fake.mediaState.value = harbour(recorder.fake) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Track change, previous: the old song comes back from the left (it is first in Up next again). */
    @Test
    fun trackPrev() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("track_prev", durationMs = TRACK_MS, setup = { it.mediaState.value = harbour(it) }) {
            at(0) { recorder.fake.mediaState.value = ocean(recorder.fake) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Play / pause on Home: the press, then the icon morph when the app reports paused (bouncy parked). */
    @Test
    fun playPauseHome() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("play_pause_home", durationMs = 700, setup = { it.mediaState.value = ocean(it) }) {
            press({ recorder.playButton() }, downAt = 0, upAt = 100)
            at(100) { recorder.fake.mediaState.value = recorder.fake.mediaState.value!!.copy(isPlaying = false) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Play / pause on Media: the icon morphs and the artwork settles to 0.92 (gentle parked). */
    @Test
    fun playPauseMedia() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("play_pause_media", page = Page.MEDIA, durationMs = 900, setup = { it.mediaState.value = ocean(it) }) {
            press({ recorder.pauseButton() }, downAt = 0, upAt = 100)
            at(100) { recorder.fake.mediaState.value = recorder.fake.mediaState.value!!.copy(isPlaying = false) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Home to Media: the artwork flies from the music card into Now Playing (parked); moving, a crossfade. */
    @Test
    fun homeToMedia() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("home_to_media", durationMs = 900, setup = { it.mediaState.value = ocean(it) }) {
            at(0) { recorder.fake.navigator.navigate(Page.MEDIA) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Media back to Home: the artwork flies back into the music card. */
    @Test
    fun mediaToHome() {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("media_to_home", page = Page.MEDIA, durationMs = 900, setup = { it.mediaState.value = ocean(it) }) {
            at(0) { recorder.fake.navigator.navigate(Page.HOME) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** The Home clock's minute rolls up (only the changed digit). Parked only: the roll is the same moving. */
    @Test
    fun clockRoll() {
        parkedOnly
        // The wall clock runs with the test clock and reaches 15:43:00 just after the trigger frame.
        val minute = MotionRecorder.WALL_MS + 60_000L
        val files = WallClockRecording(compose, variant) { elapsed -> minute - MotionRecorder.SETTLE_MS - 10 + elapsed }.record("clock_roll", durationMs = 700)
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** The Home car card's slow values roll: odometer, average speed, trip time and the outside temperature. */
    @Test
    fun carValuesRoll() {
        parkedOnly
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("car_values_roll", durationMs = 700, setup = { it.mediaState.value = ocean(it); it.withCar(car) }) {
            at(0) { recorder.fake.withCar(car.copy(odometerKm = 70_130L, avgSpeedKmh = 35, tripTimeMin = 43, outsideTempC = 27f)) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** The car card's values grey over 300 ms when the data goes stale. */
    @Test
    fun staleFade() {
        parkedOnly
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record("stale_fade", durationMs = 700, setup = { it.mediaState.value = ocean(it); it.withCar(car) }) {
            at(0) { recorder.fake.withCar(car.copy(stale = true)) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Wake from standby: the glow fades in over 600 ms instead of popping. */
    @Test
    fun glowWake() {
        parkedOnly
        val recorder = MotionRecorder(compose, variant)
        val status = recorder.fake.stockEvents.status as MutableStateFlow<StockStatus>
        val files = recorder.record("glow_wake", durationMs = 800, setup = { it.mediaState.value = ocean(it); status.value = StockStatus(standby = true) }) {
            at(0) { status.value = StockStatus(standby = false) }
        }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** The play / pause button: the smallest clickable around the "Pause" icon. */
    private fun MotionRecorder.pauseButton(): SemanticsNode {
        val icon = compose.onAllNodesWithContentDescription("Pause", useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot.center
        return clickables().filter { it.boundsInRoot.contains(icon) }.minBy { it.boundsInRoot.width * it.boundsInRoot.height }
    }

    companion object {
        /** Long enough to see the card tint (900 ms) and the glow (1.5 s) land after the text and artwork. */
        const val TRACK_MS = 1_600L

        /** What this car reports: the odometer in the range slot, average speed, trip time, 26 °C outside. */
        val car = Samples.carParked.copy(outsideTempC = 26f, rangeKm = null, odometerKm = 70_129L, avgSpeedKmh = 34, tripTimeMin = 42)

        /** The screenshot tests' song: Ocean Static, teal and blue art; Harbour Lights is next. */
        fun ocean(fake: FakeServices): MediaState = Samples.media.copy(
            title = "Ocean Static",
            artist = "Tidewater",
            album = "Low Tide Radio",
            art = OCEAN_ART,
            colors = ArtColors.fromSwatches(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()),
            positionUpdatedAtMs = fake.now,
            queue = listOf(QueueItem("Harbour Lights", "Tidewater"), QueueItem("Northbound", "Tidewater")),
        )

        /** The next song: warm amber and red art; Ocean Static is behind it. */
        fun harbour(fake: FakeServices): MediaState = Samples.media.copy(
            title = "Harbour Lights",
            artist = "Tidewater",
            album = "Low Tide Radio",
            art = HARBOUR_ART,
            colors = ArtColors.fromSwatches(0xFFB45309.toInt(), 0xFF7F1D1D.toInt()),
            durationMs = 211_000L,
            positionMs = 0L,
            positionUpdatedAtMs = fake.now,
            queue = listOf(QueueItem("Northbound", "Tidewater"), QueueItem("Salt Air", "Coastline")),
        )

        private val OCEAN_ART: ImageBitmap by lazy { art(0xFF22D3EE.toInt(), 0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()) }
        private val HARBOUR_ART: ImageBitmap by lazy { art(0xFFFDE68A.toInt(), 0xFFF59E0B.toInt(), 0xFF7F1D1D.toInt()) }

        /** A 600 px square "album cover": a diagonal gradient with a soft sun, so a dissolve is easy to follow. */
        private fun art(light: Int, mid: Int, dark: Int): ImageBitmap = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888).also { bmp ->
            val c = Canvas(bmp)
            c.drawRect(0f, 0f, 600f, 600f, Paint().apply { shader = LinearGradient(0f, 600f, 600f, 0f, intArrayOf(dark, mid, light), null, Shader.TileMode.CLAMP) })
            c.drawCircle(400f, 220f, 140f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(400f, 220f, 140f, intArrayOf(light, 0x00FFFFFF and light), null, Shader.TileMode.CLAMP) })
        }.asImageBitmap()

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = MotionRecorder.Variant.entries.map { arrayOf<Any>(it) }
    }
}

/**
 * [MotionRecorder] with a wall clock that runs with the paused test clock ([wallAt] of the ms since the content was
 * set), for the Home clock's minute roll (MotionRecorder's wall clock stands still). Home's clock ticks on the minute
 * boundary by itself, as on the car. Same output: a 960x360 30 fps GIF and the 0..600 ms filmstrip.
 */
internal class WallClockRecording(
    private val compose: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, ComponentActivity>,
    private val variant: MotionRecorder.Variant,
    private val wallAt: (elapsedMs: Long) -> Long,
) {
    fun record(moment: String, durationMs: Long): List<File> {
        assumeTrue("Recordings run only with -Pmotion.record=true", System.getProperty("motion.record") == "true")
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, "24")
        val fake = FakeServices(RuntimeEnvironment.getApplication())
        fake.drivingState.value = variant.driving
        fake.mediaState.value = MediaMotionRecordingsTest.ocean(fake)
        fake.navigator.navigate(Page.HOME)
        compose.mainClock.autoAdvance = false
        val start = compose.mainClock.currentTime
        val clock = compose.mainClock
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { wallAt(clock.currentTime - start) }) {
                UiModule.Root(fake)
            }
        }
        compose.mainClock.advanceTimeBy(MotionRecorder.SETTLE_MS)
        val grid = (0..durationMs step MotionRecorder.FRAME_MS).toSortedSet()
        val times = (grid + MotionRecorder.STRIP_MS.filter { it <= durationMs }).toSortedSet()
        val gifFrames = mutableListOf<IntArray>()
        val stripFrames = sortedMapOf<Long, Bitmap>()
        var now = 0L
        for (t in times) {
            if (t > now) compose.mainClock.advanceTimeBy(t - now, ignoreFrameDuration = true)
            now = t
            if (t in grid || t in MotionRecorder.STRIP_MS) {
                val frame = capture()
                if (t in grid) gifFrames += pixels(scaled(frame, MotionRecorder.GIF_W, MotionRecorder.GIF_H))
                if (t in MotionRecorder.STRIP_MS) stripFrames[t] = scaled(frame, MotionRecorder.STRIP_W, MotionRecorder.STRIP_H)
            }
        }
        val out = File("build/outputs/motion").apply { mkdirs() }
        val name = "${moment}_${variant.label}"
        val gif = File(out, "$name.gif").also {
            GifWriter.write(it, gifFrames, MotionRecorder.GIF_W, MotionRecorder.GIF_H, delaysCs = { i -> if (i % 3 == 2) 4 else 3 })
        }
        val strip = File(out, "${name}_strip.png").also { f -> FileOutputStream(f).use { strip(stripFrames).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return listOf(gif, strip)
    }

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
        var img = src
        while (img.width / 2 >= w) img = Bitmap.createScaledBitmap(img, img.width / 2, img.height / 2, true)
        return if (img.width == w && img.height == h) img else Bitmap.createScaledBitmap(img, w, h, true)
    }

    private fun strip(frames: Map<Long, Bitmap>): Bitmap {
        val w = MotionRecorder.STRIP_W
        val h = MotionRecorder.STRIP_H
        val img = Bitmap.createBitmap(w * MotionRecorder.STRIP_MS.size, h + MotionRecorder.LABEL_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(img)
        canvas.drawColor(0xFF101014.toInt())
        val line = Paint().apply { color = 0xFF3A3A40.toInt() }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE6E8EB.toInt()
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        MotionRecorder.STRIP_MS.forEachIndexed { i, t ->
            val x = (i * w).toFloat()
            frames[t]?.let { canvas.drawBitmap(it, x, 0f, null) }
            canvas.drawLine(x, 0f, x, img.height.toFloat(), line)
            canvas.drawText("$t ms", x + 12f, h + 23f, label)
        }
        return img
    }

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
}

/** Test-only switches inside Compose's GraphicsLayer factory (see [MediaMotionRecordingsTest.softwareLayers]). */
internal object SoftwareLayers {
    fun set(software: Boolean) {
        Class.forName("androidx.compose.ui.graphics.AndroidGraphicsContext")
            .getDeclaredMethod("access\$setRenderNodeCompatible\$cp", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(null, !software)
        // A static final decided once from the SDK level, so it is written through Unsafe.
        val field = Class.forName("androidx.compose.ui.graphics.layer.GraphicsViewLayer").getDeclaredField("mayRenderInSoftware")
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val base = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java).invoke(unsafe, field)
        val offset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java).invoke(unsafe, field) as Long
        unsafeClass.getMethod("putBoolean", Any::class.java, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).invoke(unsafe, base, offset, software)
    }
}
