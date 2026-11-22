package app.clahome.ui.motion

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.graphics.Color
import app.clahome.core.DrivingState
import app.clahome.core.SpeedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/** docs/MOTION.md "Verification": the tokens, the driving and reduce-motion mapping, and the scroll formulas. */
class MotionTokensTest {

    private val parked = MotionPolicy(moving = false, reduceMotion = false, animate = true)
    private val moving = MotionPolicy(moving = true, reduceMotion = false, animate = true)
    private val reduced = MotionPolicy(moving = false, reduceMotion = true, animate = true)
    private val tests = MotionPolicy(moving = false, reduceMotion = false, animate = false)

    // ---- Tokens ----

    @Test
    fun stiffnessIsTwoPiOverResponseSquared() {
        // The MOTION.md table, to the nearest unit.
        val expected = mapOf("press" to 987, "release" to 322, "snappy" to 439, "smooth" to 195, "gentle" to 130, "bouncy" to 247, "exit" to 632)
        Springs.All.forEach { t -> assertEquals(t.name, expected.getValue(t.name).toFloat(), t.stiffness, 1f) }
        assertEquals((2 * Math.PI / 0.45).pow(2).toFloat(), stiffnessFor(0.45f), 0.01f)
        assertEquals(7, Springs.All.map { it.name }.toSet().size)
    }

    @Test
    fun responsesAndDampingMatchTheTable() {
        fun row(t: SpringToken) = Triple(t.responseSec, t.dampingRatio, t.movingDampingRatio)
        assertEquals(Triple(0.20f, 1.0f, 1f), row(Springs.Press))
        assertEquals(Triple(0.35f, 0.75f, 1f), row(Springs.Release))
        assertEquals(Triple(0.30f, 0.85f, 1f), row(Springs.Snappy))
        assertEquals(Triple(0.45f, 1.0f, 1f), row(Springs.Smooth))
        assertEquals(Triple(0.55f, 0.90f, 1f), row(Springs.Gentle))
        assertEquals(Triple(0.40f, 0.70f, 1f), row(Springs.Bouncy))
        assertEquals(Triple(0.25f, 1.0f, 1f), row(Springs.Exit))
    }

    @Test
    fun thresholdsAndDistances() {
        assertEquals(0.5f, Thresholds.OFFSET_PX)
        assertEquals(0.002f, Thresholds.ALPHA)
        assertEquals(0.0005f, Thresholds.SCALE)
        assertEquals(24, Distances.PAGE_SHIFT_PX)
        assertEquals(24, Distances.TRACK_SHIFT_PX)
        assertEquals(40, Distances.BANNER_MOVING_PX)
        assertEquals(0.96f, Distances.pressScale(92f, 92f))
        assertEquals(0.96f, Distances.pressScale(200f, 80f))
        assertEquals(0.98f, Distances.pressScale(201f, 80f))
        assertEquals(0.98f, Distances.pressScale(640f, 110f))
        assertEquals(1.06f, Distances.CALL_SCALE_PARKED)
        assertEquals(1.03f, Distances.CALL_SCALE_MOVING)
        assertEquals(0.4f, Distances.DIGIT_ROLL_EM)
    }

    // ---- The policy ----

    @Test
    fun modesFromTheStrongestRule() {
        assertEquals(MotionMode.FULL, parked.mode)
        assertEquals(MotionMode.MOVING, moving.mode)
        assertEquals(MotionMode.REDUCED, reduced.mode)
        assertEquals(MotionMode.REDUCED, MotionPolicy(moving = true, reduceMotion = true, animate = true).mode)
        assertEquals(MotionMode.NONE, tests.mode)
        assertEquals(MotionMode.NONE, MotionPolicy(moving = true, reduceMotion = true, animate = false).mode)
        assertEquals(MotionMode.MOVING, MotionPolicy.FailSafe.mode)
    }

    @Test
    fun unknownSpeedCountsAsMoving() {
        assertFalse(MotionPolicy.movingFor(DrivingState(speedKmh = 0, moving = false, speedSource = SpeedSource.CAN)))
        assertFalse(MotionPolicy.movingFor(DrivingState(speedKmh = 3, moving = false, speedSource = SpeedSource.GPS)))
        assertTrue(MotionPolicy.movingFor(DrivingState(speedKmh = 48, moving = true, speedSource = SpeedSource.CAN)))
        // No current speed from any source: fail closed.
        assertTrue(MotionPolicy.movingFor(DrivingState(speedKmh = 0, moving = false, speedSource = SpeedSource.NONE)))
        assertEquals(MotionMode.MOVING, MotionPolicy.of(DrivingState(), reduceMotion = false, animate = true).mode)
        assertEquals(MotionMode.FULL, MotionPolicy.of(DrivingState(speedSource = SpeedSource.CAN), reduceMotion = false, animate = true).mode)
    }

    @Test
    fun parkedUsesTheTokensAsTheyAre() {
        Springs.All.forEach { t ->
            val s = parked.move<Float>(t) as SpringSpec<Float>
            assertEquals(t.name, t.dampingRatio, s.dampingRatio)
            assertEquals(t.name, t.stiffness, s.stiffness)
        }
        assertEquals(Thresholds.OFFSET_PX, (parked.offset(Springs.Snappy) as SpringSpec).visibilityThreshold)
        assertEquals(Thresholds.SCALE, (parked.scale(Springs.Snappy) as SpringSpec).visibilityThreshold)
        assertEquals(Thresholds.ALPHA, (parked.fade(Springs.Snappy) as SpringSpec).visibilityThreshold)
    }

    @Test
    fun movingIsCriticallyDampedAndBouncyBecomesSmooth() {
        Springs.All.forEach { t ->
            val s = moving.move<Float>(t) as SpringSpec<Float>
            assertEquals(t.name, 1f, s.dampingRatio)
            assertEquals(t.name, if (t == Springs.Bouncy) Springs.Smooth.stiffness else t.stiffness, s.stiffness)
            assertEquals(t.name, 1f, (moving.fade(t) as SpringSpec).dampingRatio)
        }
        assertEquals(Springs.Smooth, moving.resolve(Springs.Bouncy))
        assertEquals(0, moving.pageShiftPx)
        assertEquals(0, moving.trackShiftPx)
        assertEquals(40, moving.bannerTravelPx(136))
        assertEquals(128, moving.edgeTravelPx(128))
        assertEquals(1.03f, moving.callArrivalScale)
        assertEquals(0L, moving.staggerMs(3))
        assertFalse(moving.sharedElements)
    }

    @Test
    fun parkedDistances() {
        assertEquals(24, parked.pageShiftPx)
        assertEquals(24, parked.trackShiftPx)
        assertEquals(136, parked.bannerTravelPx(136))
        assertEquals(1.06f, parked.callArrivalScale)
        assertEquals(listOf(0L, 30L, 60L, 90L, 120L, 120L), (0..5).map { parked.staggerMs(it) })
        assertTrue(parked.sharedElements)
    }

    @Test
    fun reduceMotionIsAlphaOnlyAndShort() {
        Springs.All.forEach { t -> assertTrue(t.name, reduced.move<Float>(t) is SnapSpec) }
        val fade = reduced.fade(Springs.Gentle)
        assertTrue(fade is SpringSpec && fade.dampingRatio == 1f)
        // At most ~150 ms to settle within the alpha threshold.
        assertTrue("reduced fade ${durationMs(fade)} ms", durationMs(fade) <= 170)
        assertEquals(0, reduced.pageShiftPx)
        assertEquals(0, reduced.bannerTravelPx(136))
        assertEquals(0, reduced.edgeTravelPx(128))
        assertEquals(1f, reduced.callArrivalScale)
        assertFalse(reduced.sharedElements)
    }

    @Test
    fun screenshotTestsSnapEverything() {
        Springs.All.forEach { t ->
            assertTrue(tests.move<Float>(t) is SnapSpec)
            assertTrue(tests.fade(t) is SnapSpec)
        }
        assertTrue(tests.alertFade() is SnapSpec)
        assertTrue(tests.colorSpec<Color>(900) is SnapSpec)
        assertTrue(tests.statusColorSpec<Color>() is SnapSpec)
        assertFalse(tests.sharedElements)
    }

    @Test
    fun coloursAreTheOnlyTweens() {
        val card = parked.colorSpec<Color>(CARD_TINT_MS) as TweenSpec
        assertEquals(900, card.durationMillis)
        assertEquals(1_500, (parked.colorSpec<Color>(GLOW_COLOR_MS) as TweenSpec).durationMillis)
        assertEquals(300, (parked.statusColorSpec<Color>() as TweenSpec).durationMillis)
        // Ease-in-out: symmetric, slow at both ends.
        assertEquals(0.5f, card.easing.transform(0.5f), 0.01f)
        assertTrue(card.easing.transform(0.1f) < 0.05f && card.easing.transform(0.9f) > 0.95f)
        // Moving and reduce motion keep colour crossfades (they are not movement).
        assertTrue(moving.colorSpec<Color>(900) is TweenSpec && reduced.colorSpec<Color>(900) is TweenSpec)
    }

    @Test
    fun alertsAreLegibleWithin150MsAndNeverOvershoot() {
        listOf(parked, moving, reduced).forEach { p ->
            val spec = p.alertFade()
            val curve = TargetBasedAnimation(spec, Float.VectorConverter, 0f, 1f)
            val at150 = curve.getValueFromNanos(150_000_000L)
            assertTrue("${p.mode}: alpha $at150 at 150 ms", at150 >= 0.9f)
            var t = 0L
            while (t <= curve.durationNanos) {
                assertTrue(curve.getValueFromNanos(t) <= 1.0001f)
                t += 4_000_000L
            }
        }
    }

    @Test
    fun releaseOvershootsParkedButNotMoving() {
        fun minOf(spec: FiniteAnimationSpec<Float>): Float {
            val curve = TargetBasedAnimation(spec, Float.VectorConverter, 1f, 0f)
            var t = 0L
            var m = 1f
            while (t <= curve.durationNanos) {
                m = minOf(m, curve.getValueFromNanos(t))
                t += 2_000_000L
            }
            return m
        }
        assertTrue(minOf(parked.move(Springs.Release, 0.001f)) < -0.01f)
        assertTrue(minOf(moving.move(Springs.Release, 0.001f)) >= -0.0001f)
    }

    // ---- Scroll physics ----

    @Test
    fun rubberBandFollowsTheIosFormula() {
        val d = 672f
        assertEquals(0f, IosScroll.rubberBand(0f, d))
        // (1 - 1 / (x * 0.55 / d + 1)) * d
        listOf(10f, 100f, 300f, 672f, 2000f).forEach { x ->
            assertEquals((1f - 1f / (x * 0.55f / d + 1f)) * d, IosScroll.rubberBand(x, d), 0.001f)
            assertEquals(-IosScroll.rubberBand(x, d), IosScroll.rubberBand(-x, d), 0.001f)
            assertEquals(x, IosScroll.rubberBandInverse(IosScroll.rubberBand(x, d), d), x * 1e-4f + 0.01f)
        }
        // Resists more the further it goes, and never reaches the viewport size.
        assertTrue(IosScroll.rubberBand(100f, d) < 100f * 0.55f + 0.01f)
        assertTrue(IosScroll.rubberBand(1e6f, d) < d)
        assertTrue(IosScroll.rubberBand(200f, d) - IosScroll.rubberBand(100f, d) < IosScroll.rubberBand(100f, d))
        assertEquals(0.3548f * d, IosScroll.rubberBand(d, d), 0.5f)
    }

    @Test
    fun decayMatchesIosNormalDeceleration() {
        // Velocity x 0.998 per millisecond.
        assertEquals(2.002f, IosScroll.DECAY_PER_SEC, 0.001f)
        val spec = IosDecaySpec()
        assertEquals(3000f * 0.998f, spec.getVelocityFromNanos(1_000_000L, 0f, 3000f), 0.05f)
        assertEquals(3000f * 0.998.pow(500).toFloat(), spec.getVelocityFromNanos(500_000_000L, 0f, 3000f), 0.5f)
        // v0 = 3000 px/s travels ~1500 px.
        assertEquals(1500f, IosScroll.decayDistance(3000f), 10f)
        assertEquals(-1500f, IosScroll.decayDistance(-3000f), 10f)
        val end = spec.getDurationNanos(0f, 3000f)
        assertEquals(spec.getTargetValue(0f, 3000f), spec.getValueFromNanos(end, 0f, 3000f), 0.5f)
        assertEquals(IosScroll.decayDistance(3000f), spec.getTargetValue(0f, 3000f), 0.01f)
        assertTrue(abs(spec.getVelocityFromNanos(end, 0f, 3000f)) <= IosScroll.STOP_VELOCITY + 0.01f)
        assertEquals(0L, spec.getDurationNanos(0f, 5f))
    }

    // ---- Rolling digits ----

    @Test
    fun rollingDiffMarksOnlyTheChangedDigits() {
        val up = RollingDiff.of("12:59", "13:00")
        assertEquals(listOf(false, true, false, true, true), up.newChanged.toList())
        assertEquals(listOf(false, true, false, true, true), up.oldChanged.toList())
        assertEquals(1, up.direction)

        val down = RollingDiff.of("22°", "21°")
        assertEquals(listOf(false, true, false), down.newChanged.toList())
        assertEquals(-1, down.direction)

        val same = RollingDiff.of("512 km", "512 km")
        assertFalse(same.any)
    }

    @Test
    fun rollingDiffAlignsLengthChangesAtTheRight() {
        val grow = RollingDiff.of("99 km", "100 km")
        assertEquals(listOf(true, true, true, false, false, false), grow.newChanged.toList())
        assertEquals(listOf(true, true, false, false, false), grow.oldChanged.toList())
        assertEquals(1, grow.direction)

        val shrink = RollingDiff.of("100", "99")
        assertEquals(listOf(true, true), shrink.newChanged.toList())
        assertEquals(listOf(true, true, true), shrink.oldChanged.toList())
        assertEquals(-1, shrink.direction)

        // Units digit unchanged when a ten is added in front.
        val tens = RollingDiff.of("9", "19")
        assertEquals(listOf(true, false), tens.newChanged.toList())
        assertEquals(listOf(false), tens.oldChanged.toList())
    }

    @Test
    fun rollingDirectionReadsTheNumbers() {
        assertEquals(1, RollingDiff.direction("21.5°", "22°"))
        assertEquals(-1, RollingDiff.direction("22°", "21.5°"))
        assertEquals(1, RollingDiff.direction("999 km", "1,000 km"))
        assertEquals(-1, RollingDiff.direction("1,000 km", "999 km"))
        assertEquals(-1, RollingDiff.direction("2°", "-1°"))
        assertEquals(1, RollingDiff.direction("1:59", "2:00"))
        assertEquals(1, RollingDiff.direction("—", "26°"))
        assertEquals(-1, RollingDiff.of("34 km/h", "33 km/h").direction)
        // An explicit direction wins (RollingNumber knows the values).
        assertEquals(-1, RollingDiff.of("10", "11", direction = -1).direction)
    }

    @Test
    fun aValueThatChangesAgainMidRollRollsOnFromTheScreen() {
        // The climate set point under quick rocker taps: 21 -> 22, then 22 -> 23 150 ms into the first roll.
        fun target(text: String) = RollTarget(text, null, text.length * 30f)
        val shift = 20f
        val first = RollFrame.next(RollFrame.rest(target("21")), 1f, target("22"), null, shift)
        val q = progressAt(150)
        val second = RollFrame.next(first, q, target("23"), null, shift)
        // Continuity: at the start of the second roll every glyph is where the first roll had it.
        val leaving22 = second.glyphs.single { it.target.text == "22" }
        val arriving22 = first.glyphs.single { it.target.text == "22" }
        assertEquals(arriving22.y(q), leaving22.y(0f), 0.001f)
        assertEquals(arriving22.alpha(q), leaving22.alpha(0f), 0.001f)
        // The second-to-last text is never back at full alpha: it leaves from where it was, fading.
        for (p in (0..20).map { it / 20f }) {
            assertTrue("22 at $p: ${leaving22.alpha(p)}", leaving22.alpha(p) < 0.99f)
        }
        // The first text keeps fading out from where it was instead of popping off.
        val leaving21 = second.glyphs.single { it.target.text == "21" }
        assertEquals(first.glyphs.single { it.target.text == "21" }.alpha(q), leaving21.alpha(0f), 0.001f)
        assertEquals(0f, leaving21.alpha(1f), 0f)
        // The unchanged "2" stands still; the new 3 arrives from below, from alpha 0.
        assertTrue(second.still[0] && !second.still[1])
        val arriving23 = second.glyphs.single { it.target.text == "23" }
        assertEquals(shift, arriving23.y(0f), 0f)
        assertEquals(0f, arriving23.alpha(0f), 0f)
        assertEquals(1f, arriving23.alpha(1f), 0f)
        // At rest: a still frame, nothing moving.
        assertFalse(RollFrame.next(second, 1f, target("23"), null, shift).rolls)
    }

    /** The smooth token's progress [ms] after the roll starts (one frame ahead, critically damped). */
    private fun progressAt(ms: Long): Float {
        val parked = MotionPolicy(moving = false, reduceMotion = false, animate = true)
        return TargetBasedAnimation(leading(parked.fade(Springs.Smooth)), Float.VectorConverter, 0f, 1f).getValueFromNanos(ms * 1_000_000L)
    }

    private fun durationMs(spec: FiniteAnimationSpec<Float>): Long =
        TargetBasedAnimation(spec, Float.VectorConverter, 0f, 1f).durationNanos / 1_000_000L
}
