package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.SharedRoute
import app.clahome.core.WarningKind
import app.clahome.media.ArtColors
import app.clahome.ui.components.ClaCard
import app.clahome.ui.components.NextTurnChipSlot
import app.clahome.ui.motion.GifWriter
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.MotionRecorder
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.px
import app.clahome.ui.theme.sub
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * The overlay moments of docs/MOTION.md "Catalogue", recorded from the real app (UiModule.Root on FakeServices) for
 * the owner's sign-off, parked and moving. Skipped unless run with `-Pmotion.record=true`:
 *     scripts/gradle-locked.sh testDebugUnitTest -Pmotion.record=true --tests '*OverlayMotionRecordings*' --console=plain
 * Output: app/build/outputs/motion/<moment>_<parked|moving>.gif and _strip.png. A moment whose motion is the same
 * parked and moving (volume_out: the exit spring is critically damped either way and the travel is the same) is
 * recorded parked only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class OverlayMotionRecordingsTest(private val variant: MotionRecorder.Variant) {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val ringing = OverlayEvent.Call(Samples.incomingCall)
    private fun active(fake: FakeServices) = OverlayEvent.Call(CallState.Active(Samples.incomingCall.name, Samples.incomingCall.number, sinceMs = fake.now - 1_000))
    private val safety = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT), 32)
    private val warning = OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure", "Front right 1.8 bar")
    private val climate = Climate(21.5f, 22f, fan = 3, auto = true, ac = true, recirc = false, defrost = false)
    private fun volume(level: Int) = OverlayEvent.VolumeFeedback(level = level, max = 30, muted = false)

    private fun record(moment: String, page: Page = Page.HOME, durationMs: Long = 700, setup: (FakeServices) -> Unit = {}, trigger: MotionRecorder.Script.(FakeServices) -> Unit) {
        val recorder = MotionRecorder(compose, variant)
        val files = recorder.record(moment, page, durationMs, setup = { song(it); setup(it) }) { trigger(recorder.fake) }
        files.forEach { assertTrue("${it.path} written", it.length() > 0) }
    }

    /** Call arrives: the backdrop fades in, the card fades in from 1.06 (1.03 moving) on smooth. */
    @Test
    fun callArrive() = record("call_arrive") { fake -> at(0) { fake.overlays.post(ringing) } }

    /** Call answered: the card morphs into the banner on gentle, contents crossfade; moving, a crossfade. */
    @Test
    fun callAnswer() = record("call_answer", durationMs = 900, setup = { it.overlays.post(ringing) }) { fake -> at(0) { fake.overlays.post(active(fake)) } }

    /** Call ends: the active-call banner slides back up on exit (40 px with a fade while moving). */
    @Test
    fun callEnd() = record("call_end", setup = { it.overlays.post(active(it)) }) { fake -> at(0) { fake.overlays.resolve(OverlayEvent.Call.KEY) } }

    /** A ringing call declined: the card fades out at 0.96 on exit while the dim fades. */
    @Test
    fun callDecline() = record("call_decline", setup = { it.overlays.post(ringing) }) { fake -> at(0) { fake.overlays.resolve(OverlayEvent.Call.KEY) } }

    /** The amber warning drops from the top on snappy; legible within 150 ms. */
    @Test
    fun bannerWarning() = record("banner_warning") { fake -> at(0) { fake.overlays.post(warning) } }

    /** The safety alert drops from the top on snappy; legible within 150 ms, no overshoot. */
    @Test
    fun bannerSafety() = record("banner_safety") { fake -> at(0) { fake.overlays.post(safety) } }

    /** "Route from iPhone" drops from the top. */
    @Test
    fun routeBanner() = record("route_banner") { fake -> at(0) { fake.lastRoute.value = SharedRoute("Market Street", fake.now) } }

    /** The volume bar slides in from off the right edge on snappy, over the rail. */
    @Test
    fun volumeIn() = record("volume_in") { fake -> at(0) { fake.overlays.post(volume(18)) } }

    /** Quick wheel clicks: the level glides to each new target without restarting, then turns back down. */
    @Test
    fun volumeGlide() = record("volume_glide", setup = { it.overlays.post(volume(8)) }) { fake ->
        listOf(0L to 11, 66L to 14, 133L to 17, 200L to 20, 300L to 12).forEach { (t, level) -> at(t) { fake.overlays.post(volume(level)) } }
    }

    /** 1.5 s after the last click the bar slides back out to the right on exit. */
    @Test
    fun volumeOut() {
        assumeTrue("Same motion parked and moving: recorded parked only", variant == MotionRecorder.Variant.PARKED)
        record("volume_out", setup = { it.overlays.post(volume(18)) }) { fake -> at(0) { fake.overlays.resolve(OverlayEvent.VolumeFeedback.KEY) } }
    }

    /** The climate pill drops in; a changed set point then rolls its digits in place (300 ms). */
    @Test
    fun climateIn() = record("climate_in", durationMs = 900) { fake ->
        at(0) { fake.overlays.post(OverlayEvent.ClimateFeedback(climate)) }
        at(300) { fake.overlays.post(OverlayEvent.ClimateFeedback(climate.copy(leftC = 22.5f, fan = 5))) }
    }

    /** The climate pill gives way to a safety alert: the old recedes on exit while the new drops 40 px on smooth. */
    @Test
    fun overlayReplace() = record("overlay_replace", setup = { it.overlays.post(OverlayEvent.ClimateFeedback(climate)) }) { fake ->
        at(0) { fake.overlays.post(safety) }
    }

    /**
     * The next-turn chip on Media: it appears (fade from 0.96 on smooth), the distance then rolls after a slow update
     * (1.5 s later in Waze's time) and snaps after a fast one (0.3 s later).
     */
    @Test
    fun nextTurnChip() = record("next_turn_chip", page = Page.MEDIA, durationMs = 900) { fake ->
        val turn = NextTurn(Maneuver.RIGHT, "300 m", "High Street", 10_000)
        at(0) { fake.turn.value = turn }
        at(250) { fake.turn.value = turn.copy(distanceLabel = "250 m", updatedAtMs = 11_500) }
        at(500) { fake.turn.value = turn.copy(distanceLabel = "200 m", updatedAtMs = 11_800) }
    }

    /**
     * The next-turn chip where the turn comes and goes ([NextTurnChipSlot], for the pages to adopt; MediaPage's Up next
     * card is mocked here, since no page uses the slot yet): the turn ends at 0 ms (the chip fades out at 0.96 and Up
     * next slides back up) and a new one starts at 300 ms (the chip fades in and Up next slides down to make room).
     */
    @Test
    fun nextTurnChipSlot() {
        assumeTrue("Recordings run only with -Pmotion.record=true", System.getProperty("motion.record") == "true")
        val first = NextTurn(Maneuver.RIGHT, "300 m", "High Street", 10_000)
        var turn by mutableStateOf<NextTurn?>(first)
        val policy = MotionPolicy.of(variant.driving, reduceMotion = false, animate = true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalMotion provides policy) {
                Box(Modifier.fillMaxSize().background(Tokens.Background)) {
                    ClaCard(Modifier.offset(600.px, 80.px).size(720.px, 560.px), padding = 28) {
                        NextTurnChipSlot(turn, Modifier.fillMaxWidth(), Modifier.fillMaxWidth(), maxWidth = 520) {
                            Column {
                                BasicText("Up next", style = sub(22))
                                Spacer(Modifier.height(12.px))
                                BasicText("The app doesn't share its queue", style = sub(22))
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        val frames = sortedMapOf<Long, Bitmap>()
        val gif = mutableListOf<IntArray>()
        val times = ((0L..700L step MotionRecorder.FRAME_MS) + MotionRecorder.STRIP_MS + 300L).toSortedSet()
        var now = 0L
        for (t in times) {
            if (t > now) compose.mainClock.advanceTimeBy(t - now, ignoreFrameDuration = true)
            now = t
            val shot = capture()
            if (t % MotionRecorder.FRAME_MS == 0L) gif += pixels(scaled(shot, MotionRecorder.GIF_W, MotionRecorder.GIF_H))
            if (t in MotionRecorder.STRIP_MS) frames[t] = scaled(shot, MotionRecorder.STRIP_W, MotionRecorder.STRIP_H)
            if (t == 0L) turn = null
            if (t == 300L) turn = first.copy(maneuver = Maneuver.LEFT, distanceLabel = "1.2 km", street = "Mill Lane")
        }
        val out = File("build/outputs/motion").apply { mkdirs() }
        val name = "next_turn_chip_slot_${variant.label}"
        GifWriter.write(File(out, "$name.gif"), gif, MotionRecorder.GIF_W, MotionRecorder.GIF_H, delaysCs = { i -> if (i % 3 == 2) 4 else 3 })
        FileOutputStream(File(out, "${name}_strip.png")).use { strip(frames).compress(Bitmap.CompressFormat.PNG, 100, it) }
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

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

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

    /** The screenshot tests' song (Ocean Static, teal and blue art), so the room looks like the goldens. */
    private fun song(fake: FakeServices) {
        fake.mediaState.value = Samples.media.copy(
            title = "Ocean Static",
            artist = "Tidewater",
            album = "Low Tide Radio",
            art = fake.mediaState.value?.art,
            colors = ArtColors.fromSwatches(0xFF0E7490.toInt(), 0xFF1E3A8A.toInt()),
            positionUpdatedAtMs = fake.now,
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = MotionRecorder.Variant.entries.map { arrayOf<Any>(it) }
    }
}
