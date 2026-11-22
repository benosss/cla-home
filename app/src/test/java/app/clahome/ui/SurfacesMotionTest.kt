package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import app.clahome.core.CallState
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.Samples
import app.clahome.core.SpeedSource
import app.clahome.core.WazeDiagnostics
import app.clahome.core.WazeStrategy
import app.clahome.ui.home.attentionColor
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.pages.REVEAL_FROM_SCALE
import app.clahome.ui.pages.RevealProgress
import app.clahome.ui.pages.SegmentPosition
import app.clahome.ui.pages.StaleFade
import app.clahome.ui.pages.revealInAlpha
import app.clahome.ui.pages.revealOutAlpha
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import kotlin.math.abs

/**
 * The Car, Phone and Settings moments of docs/MOTION.md on the real UI with animation on and a paused clock: each one
 * starts within two frames, settles where it should, overshoots only where the tokens allow, and, interrupted
 * halfway, carries on from where it was (values continuous across the interruption, no jump).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SurfacesMotionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeServices(RuntimeEnvironment.getApplication())
    private val parked = DrivingState(speedKmh = 0, moving = false, night = false, speedSource = SpeedSource.CAN)
    private val moving = DrivingState(speedKmh = 48, moving = true, night = false, speedSource = SpeedSource.CAN)

    private fun show(page: Page, driving: DrivingState = parked) {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
        Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, "24")
        fake.drivingState.value = driving
        fake.navigator.navigate(page)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { 1_795_194_300_000L }) {
                UiModule.Root(fake)
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    /**
     * Applies a state change on the UI thread (no frame). The next frame recomposes and starts the animation; time-based
     * and AnimatedContent animations draw their first step on the frame after (index 3 of a [series]: "the first
     * drawn frame after the change"), leading springs already on index 2.
     */
    private fun change(block: () -> Unit) {
        compose.runOnUiThread {
            block()
            Snapshot.sendApplyNotifications()
        }
    }

    private fun frame() = compose.mainClock.advanceTimeByFrame()

    private fun probe(key: SemanticsPropertyKey<() -> Float>): Float =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(key), useUnmergedTree = true).fetchSemanticsNodes().first().config[key]()

    /**
     * Records [sample] every frame: [before] frames after [start], then [interrupt], then [after] frames. Returns the
     * samples and the index of the last one before the interruption.
     */
    private fun series(start: () -> Unit, interrupt: () -> Unit, before: Int, after: Int, sample: () -> Float): Pair<List<Float>, Int> {
        val out = mutableListOf(sample())
        change(start)
        repeat(before) {
            frame()
            out += sample()
        }
        val cut = out.lastIndex
        change(interrupt)
        repeat(after) {
            frame()
            out += sample()
        }
        return out to cut
    }

    /** No jump at the interruption: the step across it is no larger than the biggest step of the motion before it. */
    private fun assertContinuous(what: String, values: List<Float>, cut: Int, slack: Float = 1.25f, floor: Float = 0f) {
        val steps = values.zipWithNext { a, b -> abs(b - a) }
        val before = steps.take(cut).maxOrNull() ?: 0f
        val across = steps[cut]
        assertTrue("$what moved before the interruption: $values", before > floor)
        assertTrue("$what jumped at the interruption: step $across vs $before before ($values)", across <= before * slack + floor)
    }

    // ---- Settings: the Waze strategy pill ----

    private val diagnostics get() = fake.waze.diagnostics as MutableStateFlow<WazeDiagnostics>

    private fun pick(s: WazeStrategy) {
        diagnostics.value = diagnostics.value.copy(preferred = s)
    }

    @Test
    fun theStrategyPillSlidesAtOnceOnSnappyLikeTheRailPillWhenParked() {
        show(Page.SETTINGS)
        assertEquals(0f, probe(SegmentPosition), 0f)
        change { pick(WazeStrategy.TILE) }
        frame()
        assertTrue("moving within two frames: ${probe(SegmentPosition)}", probe(SegmentPosition) > 0.02f)
        var highest = 0f
        repeat(60) {
            frame()
            highest = maxOf(highest, probe(SegmentPosition))
        }
        // A selection indicator, like the rail's pill: snappy's small overshoot (under 1 %), never bouncy's 4.6 %.
        assertTrue("snappy parked: $highest", highest > 2.002f && highest < 2.03f)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(2f, probe(SegmentPosition), 0.002f)
    }

    @Test
    fun theStrategyPillNeverOvershootsWhileMoving() {
        show(Page.SETTINGS, moving)
        change { pick(WazeStrategy.TILE) }
        var highest = 0f
        repeat(80) {
            frame()
            highest = maxOf(highest, probe(SegmentPosition))
        }
        assertTrue("moving: smooth, no overshoot ($highest)", highest <= 2.0005f)
        assertEquals(2f, probe(SegmentPosition), 0.002f)
    }

    @Test
    fun theStrategyPillReversedHalfwayCarriesOnWithoutAJump() {
        show(Page.SETTINGS)
        val (values, cut) = series({ pick(WazeStrategy.TILE) }, { pick(WazeStrategy.ACTIVITY_VIEW) }, before = 8, after = 40) { probe(SegmentPosition) }
        assertContinuous("strategy pill", values, cut)
        // It kept going the old way for a moment (it has momentum), then came back.
        assertTrue(values[cut + 1] >= values[cut] - 0.05f)
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(0f, probe(SegmentPosition), 0.002f)
    }

    // ---- Settings: the setup code ----

    private fun click(text: String) {
        val c = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput {
            down(c)
            up()
        }
    }

    /** The QR's square on screen (Settings golden: x 748-1028, y 170-450), inset so only the code is sampled. */
    private val qrArea = Rect(770f, 190f, 1006f, 428f)

    @Test
    fun theSetupCodeRevealsAtOnceAndHidingItHalfwayHasNoJump() {
        show(Page.SETTINGS)
        val hidden = luminance(qrArea)
        assertEquals(0f, probe(RevealProgress), 0f)
        val pixels = mutableListOf<Float>()
        val (values, cut) = series({ click("Show setup code") }, { click("Hide") }, before = 10, after = 30) {
            pixels += luminance(qrArea)
            probe(RevealProgress)
        }
        // The button panel starts fading on the first drawn frame (leading spring) and the screen changes with it.
        assertTrue("the reveal starts at once: $values", values[2] > 0.02f)
        assertTrue("the screen changes within three frames: $pixels vs $hidden", abs(pixels[3] - hidden) > 0.005f)
        assertContinuous("setup code", values, cut)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0f, probe(RevealProgress), 0f)
        assertEquals(hidden, luminance(qrArea), 0.03f)
        compose.onNodeWithText("Show setup code").assertExists()
    }

    @Test
    fun theSetupCodeFadesThroughWithoutADoubleExposureAndSettlesFromItsRevealScale() {
        for (k in 0..100) {
            val p = k / 100f
            assertTrue("both sides drawn at $p", revealOutAlpha(p) == 0f || revealInAlpha(p) == 0f)
        }
        assertEquals(1f, revealOutAlpha(0f), 0f)
        assertEquals(1f, revealInAlpha(1f), 0f)
        assertEquals(0.96f, REVEAL_FROM_SCALE, 0f)
    }

    @Test
    fun movingOffHidesTheSetupCode() {
        show(Page.SETTINGS)
        click("Show setup code")
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Hide").assertExists()
        change { fake.drivingState.value = moving }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(androidx.compose.ui.text.AnnotatedString("Hide")))).fetchSemanticsNodes().size)
    }

    // ---- Settings: the list ----

    @Test
    fun theSettingsListRubberBandsAndSpringsBack() {
        show(Page.SETTINGS)
        val row = { compose.onNodeWithText("Sound").fetchSemanticsNode().boundsInRoot.top }
        val rest = row()
        compose.onRoot().performTouchInput {
            down(Offset(300f, 300f))
            repeat(8) { moveBy(Offset(0f, 40f)) }
        }
        frame()
        val stretched = row() - rest
        assertTrue("320 px of drag stretches less than that: $stretched", stretched > 20f && stretched < 300f)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(rest, row(), 0.5f)
    }

    // ---- Phone: call states ----

    private fun initials() = compose.onNodeWithText("AM").fetchSemanticsNode().boundsInRoot

    @Test
    fun aCallArrivingOnThePhonePageFadesInAndEndingItHalfwayHasNoJump() {
        show(Page.PHONE)
        // The avatar's place on the page (it is centred between the header and Open phone, left card).
        change { fake.call.value = Samples.incomingCall }
        compose.mainClock.advanceTimeBy(1_000)
        val avatar = initials()
        change { fake.call.value = CallState.Idle }
        compose.mainClock.advanceTimeBy(1_000)
        val empty = luminance(avatar)
        val (values, cut) = series({ fake.call.value = Samples.incomingCall }, { fake.call.value = CallState.Idle }, before = 6, after = 30) { luminance(avatar) }
        assertTrue("the call shows within three frames: $values vs $empty", values[3] > empty + 0.005f)
        assertContinuous("call arrival", values, cut, floor = 0.01f)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(empty, luminance(avatar), 0.03f)
    }

    @Test
    fun answeringCrossfadesTheButtonsInPlaceWithoutReEntering() {
        fake.call.value = Samples.incomingCall
        show(Page.PHONE)
        val avatar = initials()
        val answer = compose.onNodeWithText("Answer").fetchSemanticsNode().boundsInRoot
        val avatarBefore = luminance(avatar)
        val (values, cut) = series(
            { fake.call.value = CallState.Active("Alex Morgan", null, sinceMs = fake.now) },
            { fake.call.value = Samples.incomingCall },
            before = 5,
            after = 30,
        ) {
            // The avatar stays put and fully drawn (no re-entry) while the buttons crossfade.
            assertEquals("the avatar never re-enters", avatarBefore, luminance(avatar), 0.02f)
            luminance(answer)
        }
        assertContinuous("call buttons", values, cut, floor = 0.01f)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Answer").assertExists()
    }

    // ---- Car: values, stale data, attention colours ----

    @Test
    fun aRollingTripValueReadsAtOnceAndANewerValueWinsMidRoll() {
        fake.withCar(Samples.carParked)
        show(Page.CAR)
        change { fake.car.value = Samples.carParked.copy(odometerKm = 48_214) }
        frame()
        compose.onNodeWithText("48,214").assertExists()
        repeat(5) { frame() }
        change { fake.car.value = Samples.carParked.copy(odometerKm = 48_215) }
        frame()
        compose.onNodeWithText("48,215").assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("48,215").assertExists()
    }

    @Test
    fun staleValuesGreyOver300msAndFreshDataHalfwayRestoresWithoutAJump() {
        fake.withCar(Samples.carParked)
        show(Page.CAR)
        assertEquals(1f, probe(StaleFade), 0f)
        val (values, cut) = series({ fake.car.value = Samples.carParked.copy(stale = true) }, { fake.car.value = Samples.carParked }, before = 9, after = 30) { probe(StaleFade) }
        assertTrue("greying starts within three frames: ${values[3]}", values[3] < 1f)
        assertContinuous("stale fade", values, cut)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1f, probe(StaleFade), 0f)
        // And all the way: 0.45 after 300 ms (and the two frames before the tween's first step).
        change { fake.car.value = Samples.carParked.copy(stale = true) }
        compose.mainClock.advanceTimeBy(360)
        assertEquals(STALE_ALPHA, probe(StaleFade), 0.001f)
    }

    @Test
    fun theAttentionColourChangesOver300msAndReversingHalfwayHasNoJump() {
        var attention by mutableStateOf(Attention.WARNING)
        lateinit var color: State<Color>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides MotionPolicy(moving = false, reduceMotion = false, animate = true)) {
                color = animatedAttentionColor(attention)
            }
        }
        frame()
        assertEquals(attentionColor(Attention.WARNING), color.value)
        // Distance from amber along the amber-to-red line, 0..1, from the green channel (245 amber, 68 red).
        val amber = attentionColor(Attention.WARNING)
        val red = attentionColor(Attention.CRITICAL)
        val t = { (amber.green - color.value.green) / (amber.green - red.green) }
        val (values, cut) = series({ attention = Attention.CRITICAL }, { attention = Attention.WARNING }, before = 11, after = 30) { t() }
        // The 300 ms ease-in-out moves the colour less than one 8-bit level in its first frame, so the first visible
        // step is the second drawn frame after the change (index 4); the tween itself starts on the first.
        assertTrue("starts within four frames: $values", values[4] > 0f)
        assertContinuous("attention colour", values, cut)
        compose.mainClock.advanceTimeBy(500)
        assertEquals(amber, color.value)
        change { attention = Attention.CRITICAL }
        compose.mainClock.advanceTimeBy(360)
        assertEquals(red, color.value)
    }

    // ---- Pixels ----

    /** Mean luminance (0..1) of [area] of the window, drawn in software at the paused clock's current frame. */
    private fun luminance(area: Rect): Float {
        lateinit var bmp: Bitmap
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
        }
        val l = area.left.toInt().coerceIn(0, bmp.width - 1)
        val t = area.top.toInt().coerceIn(0, bmp.height - 1)
        val r = area.right.toInt().coerceIn(l + 1, bmp.width)
        val b = area.bottom.toInt().coerceIn(t + 1, bmp.height)
        val px = IntArray((r - l) * (b - t))
        bmp.getPixels(px, 0, r - l, l, t, r - l, b - t)
        var sum = 0.0
        for (p in px) sum += (0.2126 * AColor.red(p) + 0.7152 * AColor.green(p) + 0.0722 * AColor.blue(p)) / 255.0
        return (sum / px.size).toFloat()
    }
}
