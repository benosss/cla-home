package app.clahome.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.clahome.core.DrivingState
import app.clahome.core.MediaState
import app.clahome.core.Page
import app.clahome.core.QueueItem
import app.clahome.core.Samples
import app.clahome.core.SpeedSource
import app.clahome.ui.components.WAKE_FADE_MS
import app.clahome.ui.components.rememberWakeFade
import app.clahome.ui.home.PAUSED_ART_SCALE
import app.clahome.ui.home.SkipDirection
import app.clahome.ui.home.TrackArtwork
import app.clahome.ui.home.TrackId
import app.clahome.ui.home.TransportIntent
import app.clahome.ui.home.rememberPauseScale
import app.clahome.ui.home.rememberStaleAlpha
import app.clahome.ui.home.skipAction
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
 * The media area's motion (docs/MOTION.md catalogue): the skip direction, the track change, play / pause, the
 * Media artwork's pause scale, stale data, the glow on wake and the scrolling lists. Each interruptible moment is
 * also reversed halfway: the values must carry on from where they are, with no jump.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaMotionTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val parked = MotionPolicy(moving = false, reduceMotion = false, animate = true)
    private val moving = MotionPolicy(moving = true, reduceMotion = false, animate = true)

    @Before
    fun setUp() {
        TransportIntent.clear()
        RecomposeProbe.reset()
    }

    @After
    fun tearDown() {
        TransportIntent.clear()
        RecomposeProbe.enabled = false
    }

    // ---- Skip direction ----

    private val ocean = Samples.media.copy(title = "Ocean Static", artist = "Tidewater", queue = listOf(QueueItem("Harbour Lights", "Tidewater"), QueueItem("Northbound", "Tidewater")))
    private val harbour = Samples.media.copy(title = "Harbour Lights", artist = "Tidewater", queue = listOf(QueueItem("Northbound", "Tidewater")))

    @Test
    fun theQueueTellsNextFromPrevious() {
        assertEquals(SkipDirection.NEXT, SkipDirection.infer(ocean, harbour, command = null))
        // Back: the song we left is first in Up next again.
        val oceanAgain = ocean.copy(queue = listOf(QueueItem("Harbour Lights", "Tidewater")))
        assertEquals(SkipDirection.PREV, SkipDirection.infer(harbour, oceanAgain, command = null))
        // Up next tap: any song from the old queue is forward.
        assertEquals(SkipDirection.NEXT, SkipDirection.infer(ocean, harbour.copy(title = "Northbound"), command = null))
    }

    @Test
    fun theUsersCommandWinsAndAmbiguityMeansNext() {
        assertEquals(SkipDirection.PREV, SkipDirection.infer(ocean, harbour, command = -1))
        // No queue at all (Bluetooth audio, or an app that keeps it to itself): next.
        assertEquals(SkipDirection.NEXT, SkipDirection.infer(ocean.copy(queue = emptyList()), harbour.copy(queue = emptyList()), command = null))
        // Each in the other's queue (a two-song loop): next.
        val a = ocean.copy(queue = listOf(QueueItem("Harbour Lights", "Tidewater")))
        val b = harbour.copy(queue = listOf(QueueItem("Ocean Static", "Tidewater")))
        assertEquals(SkipDirection.NEXT, SkipDirection.infer(a, b, command = null))
        assertEquals(SkipDirection.NEXT, SkipDirection.infer(null, harbour, command = null))
    }

    @Test
    fun aTransportCommandCountsOnceAndOnlyForAWhile() {
        TransportIntent.note(-1, nowMs = 10_000)
        assertEquals(-1, TransportIntent.recent(nowMs = 10_000 + TransportIntent.WINDOW_MS))
        assertNull(TransportIntent.recent(nowMs = 10_001 + TransportIntent.WINDOW_MS))
        // A clock that went back (another test's uptime) never matches.
        assertNull(TransportIntent.recent(nowMs = 9_000))
        TransportIntent.note(1, nowMs = 20_000)
        TransportIntent.clear()
        assertNull(TransportIntent.recent(nowMs = 20_000))
        var ran = 0
        skipAction(SkipDirection.PREV) { ran++ }()
        assertEquals(1, ran)
        assertEquals(SkipDirection.PREV, TransportIntent.recent())
    }

    // ---- Track change on the real Home page ----

    private lateinit var fake: FakeServices

    private fun home(driving: DrivingState, page: Page = Page.HOME, media: MediaState = ocean) {
        fake = FakeServices(RuntimeEnvironment.getApplication())
        fake.drivingState.value = driving
        fake.mediaState.value = media.copy(art = null, positionUpdatedAtMs = fake.now)
        fake.navigator.navigate(page)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalWallClock provides { WALL_MS }) {
                UiModule.Root(fake)
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private val parkedCar = DrivingState(speedKmh = 0, moving = false, speedSource = SpeedSource.CAN)
    private val movingCar = DrivingState(speedKmh = 48, moving = true, speedSource = SpeedSource.CAN)

    /** The left edge of the (first) text node reading [text], or null when it is gone. */
    private fun left(text: String): Float? =
        compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.left

    @Test
    fun nextSlidesInFromTheRightAndPreviousFromTheLeft() {
        home(parkedCar)
        val rest = left("Ocean Static")!!
        fake.mediaState.value = harbour.copy(positionUpdatedAtMs = fake.now)
        repeat(5) { compose.mainClock.advanceTimeByFrame() }
        val start = left("Harbour Lights")!!
        assertTrue("next arrives from the right: $start vs $rest", start > rest + 10f && start <= rest + 24f)
        // The old song leaves the other way (left), half as far.
        assertTrue("the old title leaves left", left("Ocean Static")!! < rest - 1f)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(rest, left("Harbour Lights")!!, 0.5f)
        assertNull("the old title is gone", left("Ocean Static"))

        // Back to Ocean Static: it is first in Up next again, so it comes from the left.
        fake.mediaState.value = ocean.copy(queue = listOf(QueueItem("Harbour Lights", "Tidewater")), positionUpdatedAtMs = fake.now)
        repeat(5) { compose.mainClock.advanceTimeByFrame() }
        assertTrue("previous arrives from the left", left("Ocean Static")!! < rest - 10f)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(rest, left("Ocean Static")!!, 0.5f)
    }

    @Test
    fun aLineThatStaysTheSameStandsStill() {
        home(parkedCar)
        // Both songs are by the same artist: only the title moves; the artist line never moves or doubles.
        val artist = compose.onAllNodesWithText("Tidewater", useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(1, artist.size)
        val rest = artist.single().boundsInRoot.left
        fake.mediaState.value = harbour.copy(positionUpdatedAtMs = fake.now)
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            val nodes = compose.onAllNodesWithText("Tidewater", useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("one artist line, not a crossfade with itself", 1, nodes.size)
            assertEquals(rest, nodes.single().boundsInRoot.left, 0.01f)
        }
    }

    @Test
    fun aSkipButtonDecidesTheDirection() {
        home(parkedCar, media = ocean.copy(queue = emptyList()))
        val rest = left("Ocean Static")!!
        // Without a queue the change would read as next; the previous button (it notes its command) says otherwise.
        TransportIntent.note(SkipDirection.PREV)
        fake.mediaState.value = harbour.copy(queue = emptyList(), positionUpdatedAtMs = fake.now)
        repeat(5) { compose.mainClock.advanceTimeByFrame() }
        assertTrue(left("Harbour Lights")!! < rest - 10f)
        assertNull("used once", TransportIntent.recent())
    }

    @Test
    fun movingTrackChangeIsACrossfadeOnly() {
        home(movingCar)
        val rest = left("Ocean Static")!!
        fake.mediaState.value = harbour.copy(positionUpdatedAtMs = fake.now)
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            left("Harbour Lights")?.let { assertEquals("no travel while moving", rest, it, 0.01f) }
            left("Ocean Static")?.let { assertEquals("no travel while moving", rest, it, 0.01f) }
        }
    }

    @Test
    fun aTrackChangeReversedHalfwayNeverJumps() {
        home(parkedCar)
        val rest = left("Ocean Static")!!
        fake.mediaState.value = harbour.copy(positionUpdatedAtMs = fake.now)
        val oceanX = mutableListOf<Float>()
        val harbourX = mutableListOf<Float>()
        repeat(60) { frame ->
            // About 130 ms in, the user skips straight back.
            if (frame == 8) fake.mediaState.value = ocean.copy(queue = listOf(QueueItem("Harbour Lights", "Tidewater")), positionUpdatedAtMs = fake.now)
            compose.mainClock.advanceTimeByFrame()
            left("Ocean Static")?.let { oceanX += it }
            left("Harbour Lights")?.let { harbourX += it }
        }
        assertTrue(oceanX.size > 50)
        assertSmooth("Ocean Static", oceanX, maxStepPx = 4f)
        assertSmooth("Harbour Lights", harbourX, maxStepPx = 4f)
        assertEquals(rest, oceanX.last(), 0.5f)
    }

    private fun assertSmooth(what: String, xs: List<Float>, maxStepPx: Float) {
        xs.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("$what jumped ${b - a} px at frame $i: $xs", abs(b - a) <= maxStepPx) }
    }

    @Test
    fun aTrackChangeRecomposesABoundedNumberOfTimes() {
        RecomposeProbe.enabled = true
        home(parkedCar)
        val page = RecomposeProbe.count("Page:HOME")
        val text = RecomposeProbe.count("TrackText")
        fake.mediaState.value = harbour.copy(positionUpdatedAtMs = fake.now)
        compose.mainClock.advanceTimeBy(1_500)
        assertTrue("page recomposed ${RecomposeProbe.count("Page:HOME") - page} times", RecomposeProbe.count("Page:HOME") - page <= 2)
        assertTrue("text recomposed ${RecomposeProbe.count("TrackText") - text} times", RecomposeProbe.count("TrackText") - text <= 6)
    }

    // ---- Play / pause ----

    private fun pauseIconWidth(): Float? =
        compose.onAllNodesWithContentDescription("Pause", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.width

    @Test
    fun thePlayIconMorphsWithABounceParkedAndReversesSmoothly() {
        home(parkedCar)
        val rest = pauseIconWidth()!!
        fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = false)
        compose.mainClock.advanceTimeBy(1_000)
        assertNull(pauseIconWidth())
        // Play again: the pause icon grows in from 0.8 with a small overshoot (bouncy, parked).
        fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = true)
        val widths = mutableListOf<Float>()
        repeat(50) {
            compose.mainClock.advanceTimeByFrame()
            pauseIconWidth()?.let { widths += it }
        }
        assertTrue("starts near 0.8: ${widths.first() / rest}", widths.first() / rest in 0.79f..0.9f)
        assertTrue("bouncy overshoots parked: ${widths.max() / rest}", widths.max() / rest > 1.005f)
        assertEquals(rest, widths.last(), 0.2f)

        // Pause, then play again 100 ms later: the pause icon shrinks out and grows back from where it was.
        fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = false)
        val reversed = mutableListOf<Float>()
        repeat(50) { frame ->
            if (frame == 6) fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = true)
            compose.mainClock.advanceTimeByFrame()
            pauseIconWidth()?.let { reversed += it }
        }
        assertSmooth("pause icon", reversed, maxStepPx = 2.5f)
        assertEquals(rest, reversed.last(), 0.2f)
    }

    @Test
    fun movingThePlayIconNeverOvershoots() {
        home(movingCar)
        val rest = pauseIconWidth()!!
        fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = false)
        compose.mainClock.advanceTimeBy(1_000)
        fake.mediaState.value = fake.mediaState.value!!.copy(isPlaying = true)
        var widest = 0f
        repeat(60) {
            compose.mainClock.advanceTimeByFrame()
            pauseIconWidth()?.let { widest = maxOf(widest, it) }
        }
        assertTrue("moving overshoot ${widest / rest}", widest / rest <= 1.0005f)
    }

    // ---- The Media artwork's pause scale, stale data and the wake fade (their values, frame by frame) ----

    private fun sample(policy: MotionPolicy, initial: Boolean, read: @androidx.compose.runtime.Composable (Boolean) -> State<Float>): Pair<(Boolean) -> Unit, () -> Float> {
        var input by mutableStateOf(initial)
        lateinit var state: State<Float>
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalMotion provides policy) {
                state = read(input)
            }
        }
        compose.mainClock.advanceTimeByFrame()
        return Pair({ v: Boolean ->
            input = v
            Snapshot.sendApplyNotifications()
        }, { state.value })
    }

    private fun frames(n: Int, read: () -> Float, at: Map<Int, () -> Unit> = emptyMap()): List<Float> = (0 until n).map { i ->
        at[i]?.invoke()
        compose.mainClock.advanceTimeByFrame()
        read()
    }

    @Test
    fun theArtworkRestsSmallerWhilePausedAndReversesWithoutAJump() {
        val (set, value) = sample(parked, initial = true) { rememberPauseScale(it) }
        assertEquals(1f, value(), 0f)
        set(false)
        val shrink = frames(60, value)
        assertEquals(PAUSED_ART_SCALE, shrink.last(), 0.001f)
        // Play, then pause again 120 ms later: it turns around from where it is, at the speed it has.
        val values = frames(80, value, mapOf(0 to { set(true) }, 7 to { set(false) }))
        values.zipWithNext().forEach { (a, b) -> assertTrue("scale jumped ${b - a}", abs(b - a) < 0.012f) }
        assertEquals(PAUSED_ART_SCALE, values.last(), 0.001f)
    }

    @Test
    fun movingTheArtworkScaleIsCriticallyDamped() {
        val (set, value) = sample(moving, initial = true) { rememberPauseScale(it) }
        set(false)
        val values = frames(80, value)
        assertTrue("never below 0.92 moving: ${values.min()}", values.min() >= PAUSED_ART_SCALE - 0.0005f)
        assertEquals(PAUSED_ART_SCALE, values.last(), 0.001f)
    }

    @Test
    fun staleDataGreysOver300msAndComesBackTheSameWay() {
        val (set, value) = sample(parked, initial = false) { rememberStaleAlpha(it) }
        assertEquals(1f, value(), 0f)
        set(true)
        // 300 ms, plus the frame or two an animation takes to start on the test clock.
        compose.mainClock.advanceTimeBy(250)
        assertTrue("still greying at 250 ms: ${value()}", value() > STALE_ALPHA + 0.005f)
        compose.mainClock.advanceTimeBy(100)
        assertEquals(STALE_ALPHA, value(), 0.001f)
        // Fresh again, and stale again halfway: no jump either time.
        val values = frames(40, value, mapOf(0 to { set(false) }, 9 to { set(true) }))
        values.zipWithNext().forEach { (a, b) -> assertTrue("alpha jumped ${b - a}", abs(b - a) < 0.08f) }
        assertEquals(STALE_ALPHA, values.last(), 0.001f)
    }

    @Test
    fun theGlowFadesInOnWake() {
        val (set, value) = sample(parked, initial = false) { rememberWakeFade(it) }
        assertEquals("asleep: no glow", 0f, value(), 0f)
        set(true)
        val values = frames(45, value)
        // 600 ms ease-in-out: barely started after one frame, half way at about 300 ms, full by 600 ms (each give or
        // take the frame or two an animation takes to start on the test clock).
        assertTrue(values.first() < 0.05f)
        val halfMs = (values.indexOfFirst { it >= 0.5f } + 1) * 16
        assertTrue("half way at $halfMs ms", halfMs in 280..350)
        assertTrue("not full before 550 ms", values[550 / 16 - 1] < 0.999f)
        assertEquals(1f, values[WAKE_FADE_MS / 16 + 3], 0.001f)
        values.zipWithNext().forEach { (a, b) -> assertTrue(b >= a) }
        // Standby again: off at once (the screen is off).
        set(false)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0f, value(), 0f)
    }

    // ---- The artwork dissolve, by its pixels ----

    private fun solid(color: Int): ImageBitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.asImageBitmap()

    private fun centrePixel(): Int {
        var px = 0
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            px = bmp.getPixel(50, 50)
        }
        return px
    }

    private fun red(px: Int) = (px shr 16) and 0xFF
    private fun blue(px: Int) = px and 0xFF

    @Test
    fun theArtworkDissolvesWithoutADipAndASkipBackCarriesOn() {
        val a = solid(0xFFFF0000.toInt())
        val b = solid(0xFF0000FF.toInt())
        var track by mutableStateOf(TrackId("app", "A"))
        var art by mutableStateOf(a)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, LocalMotion provides parked) {
                Box(Modifier.size(100.dp).background(Color.Black)) {
                    TrackArtwork(track, art, Modifier.fillMaxSize()) { img ->
                        androidx.compose.foundation.Image(img!!, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        assertEquals(255, red(centrePixel()))
        // A to B, then back to A 130 ms in.
        track = TrackId("app", "B")
        art = b
        Snapshot.sendApplyNotifications()
        val samples = mutableListOf<Int>()
        repeat(60) { frame ->
            if (frame == 8) {
                track = TrackId("app", "A")
                art = a
                Snapshot.sendApplyNotifications()
            }
            compose.mainClock.advanceTimeByFrame()
            samples += centrePixel()
        }
        // A true dissolve: red + blue always adds up to the full image (no dip to the black behind it).
        samples.forEach { assertTrue("dip: r ${red(it)} b ${blue(it)}", red(it) + blue(it) >= 250) }
        // Continuous across the skip back: no frame changes the mix by much.
        samples.zipWithNext().forEach { (p, q) -> assertTrue("jump ${red(p)} -> ${red(q)}", abs(red(q) - red(p)) <= 40) }
        assertTrue("B was coming in", samples.take(8).any { blue(it) > 40 })
        assertEquals(255, red(samples.last()))
    }

    // ---- Lists: iOS fling and rubber band on the Media page ----

    private fun top(text: String): Float = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.top

    @Test
    fun theSideCardListRubberBandsAndSpringsBack() {
        home(parkedCar, page = Page.MEDIA)
        val rest = top("Coastline")
        compose.onRoot().performTouchInput {
            down(androidx.compose.ui.geometry.Offset(1300f, 300f))
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, 30f)) }
        }
        compose.mainClock.advanceTimeByFrame()
        val pulled = top("Coastline") - rest
        // Past the edge the content follows the finger less and less (iOS rubber band), but it does follow.
        assertTrue("pulled $pulled px for a 300 px drag", pulled > 20f && pulled < 300f)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(rest, top("Coastline"), 0.5f)
    }

    private companion object {
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L // Friday 20 November 2026, 15:42 London time
    }
}
