package app.clahome.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import app.clahome.core.DrivingState
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.core.SpeedSource
import app.clahome.media.picks.PickTab
import app.clahome.ui.home.PLAY_PREFIX
import app.clahome.ui.motion.FRAME_NANOS
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.leading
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
import kotlin.math.abs

/**
 * The cross-area motion checks of docs/MOTION.md on the real UI and a paused clock, after the four motion areas and
 * the knob remap were merged:
 * - bounded recomposition: a page change, the call card arriving, the volume bar with five quick level changes, a
 *   track change, a music card chip switch and a cover tap recompose the page content a small, bounded number of
 *   times, never once per frame (L7);
 * - one retarget across modules: rail taps Home, Media, Car, Home inside 200 ms end on Home without a jump (L1);
 * - the driving rules: with moving = true no spring the policy hands out has damping under 1 (L4).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionIntegrationTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices

    @Before
    fun setUp() {
        fake = FakeServices(RuntimeEnvironment.getApplication())
        RecomposeProbe.reset()
    }

    @After
    fun tearDown() {
        RecomposeProbe.enabled = false
    }

    private fun show(page: Page, driving: DrivingState = PARKED) {
        fake.drivingState.value = driving
        fake.mediaState.value = OCEAN.copy(positionUpdatedAtMs = fake.now)
        fake.navigator.navigate(page)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun frames(n: Int) = repeat(n) { compose.mainClock.advanceTimeByFrame() }

    /** Counts recompositions of the probes in [keys] while [block] runs (the probes are on only inside it). */
    private fun recompositions(vararg keys: String, block: () -> Unit): Map<String, Int> {
        RecomposeProbe.reset()
        RecomposeProbe.enabled = true
        try {
            block()
        } finally {
            RecomposeProbe.enabled = false
        }
        return keys.associateWith { RecomposeProbe.count(it) }
    }

    // ---- Bounded recomposition (docs/MOTION.md "Performance") ----

    @Test
    fun aPageChangeRecomposesThePagesABoundedNumberOfTimes() {
        show(Page.HOME)
        val counts = recompositions("Root", "Page:HOME", "Page:MEDIA") {
            fake.navigator.navigate(Page.MEDIA)
            frames(40) // ~650 ms: the pill glide, the shift and both fades
        }
        assertTrue("page change: $counts", counts.getValue("Page:MEDIA") in 1..4)
        assertTrue("page change: $counts", counts.getValue("Page:HOME") <= 2)
        assertTrue("page change: $counts", counts.getValue("Root") <= 2)
    }

    @Test
    fun theCallCardArrivingDoesNotRecomposeThePagePerFrame() {
        show(Page.HOME)
        val counts = recompositions("Root", "Page:HOME") {
            fake.call.value = Samples.incomingCall
            fake.overlays.post(OverlayEvent.Call(Samples.incomingCall))
            frames(40)
        }
        assertTrue("call card: $counts", counts.getValue("Page:HOME") <= 2)
        assertTrue("call card: $counts", counts.getValue("Root") <= 3)
    }

    @Test
    fun theVolumeBarAndFiveQuickLevelChangesDoNotRecomposeThePagePerFrame() {
        show(Page.HOME)
        val counts = recompositions("Root", "Page:HOME") {
            fake.overlays.post(volume(8))
            frames(3)
            for (level in listOf(11, 14, 17, 20, 12)) {
                fake.overlays.post(volume(level))
                frames(3)
            }
            frames(40)
        }
        // At most one recomposition per level change at the root (the overlay event changed), none per frame, and
        // the page itself is untouched.
        assertTrue("volume: $counts", counts.getValue("Page:HOME") <= 2)
        assertTrue("volume: $counts", counts.getValue("Root") <= 7)
    }

    @Test
    fun aTrackChangeRecomposesABoundedNumberOfTimes() {
        show(Page.HOME)
        val counts = recompositions("Root", "Page:HOME", "TrackText") {
            fake.mediaState.value = HARBOUR.copy(positionUpdatedAtMs = fake.now)
            frames(70) // ~1.5 s: the dissolve, the text slides and the 900 ms tint
        }
        assertTrue("track change: $counts", counts.getValue("Page:HOME") <= 2)
        assertTrue("track change: $counts", counts.getValue("TrackText") <= 6)
        assertTrue("track change: $counts", counts.getValue("Root") <= 2)
    }

    @Test
    fun aChipSwitchRecomposesTheMusicCardABoundedNumberOfTimes() {
        show(Page.HOME)
        val counts = recompositions("Root", "Page:HOME", "PicksArea") {
            chip("Recent").performSemanticsAction(SemanticsActions.OnClick)
            frames(40) // ~850 ms: the pill slide and the in-place swap of the covers
        }
        // The pick lives in the card's memory: the chip area recomposes for it, never the page or the root, and
        // nothing recomposes per frame while the pill slides and the covers swap.
        assertTrue("chip switch: $counts", counts.getValue("Page:HOME") == 0)
        assertTrue("chip switch: $counts", counts.getValue("Root") == 0)
        assertTrue("chip switch: $counts", counts.getValue("PicksArea") in 1..3)
        assertEquals(PickTab.RECENT, fake.picks.refreshed.last())
    }

    @Test
    fun aCoverTapRecomposesNothingOnHome() {
        show(Page.HOME)
        val counts = recompositions("Root", "Page:HOME", "PicksArea") {
            compose.onNodeWithContentDescription("${PLAY_PREFIX}Coastline").performSemanticsAction(SemanticsActions.OnClick)
            frames(30) // the press feedback and its release
        }
        assertEquals("cover tap: $counts", mapOf("Root" to 0, "Page:HOME" to 0, "PicksArea" to 0), counts)
        assertEquals(listOf(FakeMusicPicks.UP_NEXT[1]), fake.picks.played)
    }

    private fun chip(label: String) = compose.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))

    // ---- One retarget across modules ----

    private fun pillY(): Float = compose.onAllNodes(SemanticsMatcher.keyIsDefined(RailPillY), useUnmergedTree = true)
        .fetchSemanticsNodes().single().config[RailPillY]()

    /** The rail's item column starts 60 px down the screen (card at 24, padding 36). */
    private fun itemTop(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.top - 60f

    /** A tap's action without injected touches (those move the paused clock): what the rail item does on a tap. */
    private fun tapRail(label: String) {
        compose.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test
    fun railTapsHomeMediaCarHomeInside200msEndOnHomeWithoutAJump() {
        show(Page.HOME)
        val start = pillY()
        val ys = mutableListOf(start)
        tapRail("Media")
        repeat(3) { compose.mainClock.advanceTimeByFrame(); ys += pillY() }
        tapRail("Car")
        repeat(3) { compose.mainClock.advanceTimeByFrame(); ys += pillY() }
        tapRail("Home") // 6 frames of the 47.35 Hz panel (~127 ms) after the first tap: well inside 200 ms
        repeat(60) { compose.mainClock.advanceTimeByFrame(); ys += pillY() }
        compose.mainClock.advanceTimeBy(2_000)

        assertEquals(Page.HOME, fake.navigator.page.value)
        assertTrue("the pill set off towards Media and Car: $ys", ys.maxOf { abs(it - start) } > 40f)
        val home = itemTop("Home")
        assertEquals("the pill rests on Home", home, pillY(), 0.01f)
        assertEquals("it came to rest where it started", start, pillY(), 0.01f)
        // Never a jump: each frame moves less than a third of the Home-to-Car distance, and the speed changes
        // gradually (each retarget carries the velocity on).
        val span = abs(itemTop("Car") - home)
        ys.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("jump of ${b - a} px at frame $i: $ys", abs(b - a) <= span / 3f) }
        val steps = ys.zipWithNext { a, b -> b - a }
        steps.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("speed $a -> $b at frame $i: $ys", abs(b - a) <= span / 4f) }
        // The pages that came and went are gone: nothing of the Car page is left on screen.
        assertTrue(compose.onAllNodesWithText("Original screen").fetchSemanticsNodes().isEmpty())
    }

    // ---- Driving rules: no overshoot while moving (docs/MOTION.md "Driving rules") ----

    @Test
    fun whileMovingNoSpringThePolicyHandsOutHasDampingUnderOne() {
        for (reduce in listOf(false, true)) {
            val motion = MotionPolicy.of(MOVING, reduceMotion = reduce, animate = true)
            Springs.All.forEach { token ->
                if (!reduce) assertTrue("${token.name} resolves to damping ${motion.resolve(token).dampingRatio}", motion.resolve(token).dampingRatio >= 1f)
                assertNoOvershoot("move(${token.name})", motion.move(token))
                assertNoOvershoot("offset(${token.name})", motion.offset(token))
                assertNoOvershoot("scale(${token.name})", motion.scale(token))
                assertNoOvershoot("fade(${token.name})", motion.fade(token))
                assertNoOvershoot("leading(fade(${token.name}))", leading(motion.fade(token)))
            }
            assertNoOvershoot("alertFade", motion.alertFade())
        }
        // Unknown speed counts as moving.
        val unknown = MotionPolicy.of(DrivingState(speedKmh = 0, moving = false, speedSource = SpeedSource.NONE), reduceMotion = false, animate = true)
        Springs.All.forEach { assertTrue(unknown.resolve(it).dampingRatio >= 1f) }
        // Bouncy becomes smooth.
        assertEquals(Springs.Smooth, MotionPolicy.of(MOVING, reduceMotion = false, animate = true).resolve(Springs.Bouncy))
    }

    /** [spec] from 0 to 100 (and back), sampled every panel frame: it never goes past its target. */
    private fun assertNoOvershoot(what: String, spec: FiniteAnimationSpec<Float>) {
        for ((from, to) in listOf(0f to 100f, 100f to 0f)) {
            val curve = TargetBasedAnimation(spec, Float.VectorConverter, from, to, 0f)
            var t = 0L
            while (t <= curve.durationNanos + FRAME_NANOS) {
                val v = curve.getValueFromNanos(t)
                val past = if (to > from) v - to else to - v
                assertTrue("$what overshoots by $past at ${t / 1_000_000} ms", past <= 0.001f)
                t += FRAME_NANOS / 4
            }
        }
    }

    private fun volume(level: Int) = OverlayEvent.VolumeFeedback(level = level, max = 30, muted = false)

    private companion object {
        val PARKED = DrivingState(speedKmh = 0, moving = false, night = false, speedSource = SpeedSource.CAN)
        val MOVING = DrivingState(speedKmh = 48, moving = true, night = false, speedSource = SpeedSource.CAN)
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time

        val OCEAN = Samples.media.copy(title = "Ocean Static", artist = "Tidewater", queue = listOf(QueueItem("Harbour Lights", "Tidewater")))
        val HARBOUR = Samples.media.copy(title = "Harbour Lights", artist = "Tidewater", queue = listOf(QueueItem("Northbound", "Tidewater")))
    }
}
