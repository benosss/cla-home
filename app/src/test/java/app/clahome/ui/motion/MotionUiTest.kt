package app.clahome.ui.motion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.clahome.core.CallState
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.ui.FakeServices
import app.clahome.ui.UiModule
import app.clahome.ui.components.tap
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** Press feedback in Modifier.tap, rolling digits and the rubber band, on the real Compose runtime. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val parked = MotionPolicy(moving = false, reduceMotion = false, animate = true)
    private val moving = MotionPolicy(moving = true, reduceMotion = false, animate = true)
    private val reduced = MotionPolicy(moving = false, reduceMotion = true, animate = true)

    private var clicks = 0
    private var longClicks = 0

    private fun button(policy: MotionPolicy, feedback: Boolean = true, longPress: Boolean = false) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides policy) {
                val onLong: (() -> Unit)? = if (longPress) ({ longClicks++ }) else null
                Box(Modifier.testTag("b").tap(onLongClick = onLong, pressFeedback = feedback) { clicks++ }.size(60.dp))
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun SemanticsNodeInteraction.pressed(): Float = fetchSemanticsNode().config[PressProgress]()

    @Test
    fun pressShowsOnTheFirstFrameAfterFingerDown() {
        button(parked)
        val b = compose.onNodeWithTag("b")
        assertEquals(0f, b.pressed())
        b.performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        val first = b.pressed()
        assertTrue("first frame after down: $first", first > 0.05f)
        compose.mainClock.advanceTimeBy(100)
        assertTrue(b.pressed() > 0.75f)
        compose.mainClock.advanceTimeBy(400)
        assertEquals(1f, b.pressed(), 0.02f)
        // Release: springs back with a small overshoot (release token, parked), then rests.
        b.performTouchInput { up() }
        var lowest = 1f
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            lowest = minOf(lowest, b.pressed())
        }
        assertTrue("release overshoot $lowest", lowest < 0f)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0f, b.pressed(), 0.02f)
        // The action ran on release at once; it never waited for the animation.
        assertEquals(1, clicks)
    }

    @Test
    fun movingReleaseNeverOvershoots() {
        button(moving)
        val b = compose.onNodeWithTag("b")
        b.performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertTrue(b.pressed() > 0.05f)
        compose.mainClock.advanceTimeBy(500)
        b.performTouchInput { up() }
        var lowest = 1f
        repeat(60) {
            compose.mainClock.advanceTimeByFrame()
            lowest = minOf(lowest, b.pressed())
        }
        assertTrue("moving release dipped to $lowest", lowest > -0.005f)
    }

    @Test
    fun longPressKeepsThePressAndReleasesAfter() {
        button(parked, longPress = true)
        val b = compose.onNodeWithTag("b")
        b.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, longClicks)
        assertEquals(1f, b.pressed(), 0.02f)
        b.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(0f, b.pressed(), 0.02f)
        assertEquals(0, clicks)
    }

    @Test
    fun cancelSpringsBack() {
        button(parked)
        val b = compose.onNodeWithTag("b")
        b.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
        assertTrue(b.pressed() > 0.5f)
        b.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(0f, b.pressed(), 0.02f)
        assertEquals(0, clicks)
    }

    @Test
    fun reduceMotionSnapsAndTestsSnap() {
        button(reduced)
        val b = compose.onNodeWithTag("b")
        b.performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1f, b.pressed())
        b.performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0f, b.pressed())
    }

    @Test
    fun optedOutTargetsHaveNoPressFeedback() {
        button(parked, feedback = false)
        val node = compose.onNodeWithTag("b").fetchSemanticsNode()
        assertEquals(null, node.config.getOrNull(PressProgress))
    }

    /**
     * The opt-outs (docs/MOTION.md "Press feedback"): the call card's dim, a full-area touch swallower, and the Home
     * status line's touch area, which is invisible (it overhangs the status text and draws nothing).
     */
    @Test
    fun theCallDimNeverScalesButItsButtonsDo() {
        val fake = FakeServices(RuntimeEnvironment.getApplication())
        fake.navigator.navigate(Page.HOME)
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false, LocalWallClock provides { 1_795_194_300_000L }) {
                UiModule.Root(fake)
            }
        }
        compose.runOnIdle { fake.overlays.post(OverlayEvent.Call(CallState.Ringing("Alex Morgan", "+44 7700 900123"))) }
        compose.waitForIdle()
        val clickable = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
        val dims = clickable.filter { it.boundsInRoot.width >= 1000f }
        assertEquals("the call dim", 1, dims.size)
        assertEquals(null, dims.single().config.getOrNull(PressProgress))
        val statusLine = clickable.filter { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Quick controls") == true }
        assertEquals("the status line's touch area", 1, statusLine.size)
        assertEquals(null, statusLine.single().config.getOrNull(PressProgress))
        // Every other control on screen has press feedback.
        val others = clickable - dims.toSet() - statusLine.toSet()
        assertTrue(others.size > 5)
        others.forEach { assertTrue("${it.boundsInRoot} has no press feedback", it.config.getOrNull(PressProgress) != null) }
    }

    @Test
    fun rollingTextShowsTheNewValueAtOnceAndRollsOnlyInTheDrawPhase() {
        var text by mutableStateOf("12:59")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides parked) {
                RollingText(text, app.clahome.ui.theme.text(54, FontWeight.Bold), Modifier.testTag("t"))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val before = compose.onNodeWithTag("t").getBoundsInRoot()
        compose.runOnUiThread {
            text = "13:00"
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        // Information is never delayed: tests and accessibility read the new value on the first frame.
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        assertTrue(tree, compose.onAllNodesWithText("13:00").fetchSemanticsNodes().size == 1)
        val node = compose.onNodeWithTag("t").fetchSemanticsNode()
        assertEquals("13:00", node.config.getOrNull(SemanticsProperties.Text)?.single()?.text)
        // Fixed-width figures: same width, nothing shifts.
        assertEquals(before, compose.onNodeWithTag("t").getBoundsInRoot())
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("13:00").assertExists()
    }

    @Test
    fun rubberBandStretchesAtTheEdgeAndSpringsBack() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides parked) {
                Column {
                    LazyColumn(
                        Modifier.testTag("list").rubberBand().height(300.dp).fillMaxWidth(),
                        flingBehavior = rememberIosFlingBehavior(),
                    ) {
                        items((0 until 30).toList()) { i -> Box(Modifier.testTag("row$i").height(50.dp).fillMaxWidth()) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val top = compose.onNodeWithTag("row0").getBoundsInRoot().top
        compose.onNodeWithTag("list").performTouchInput {
            down(Offset(centerX, 20f))
            repeat(10) {
                moveBy(Offset(0f, 30f))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val stretched = compose.onNodeWithTag("row0").getBoundsInRoot().top - top
        // 300 px of finger travel past the top edge moves the content less than that (the rubber band).
        assertTrue("stretched by $stretched", stretched.value > 10f && stretched.value < 200f)
        compose.onNodeWithTag("list").performTouchInput { up() }
        // The spring back is critically damped: it eases onto the edge, never stopping dead mid-swing.
        val offsets = (0 until 40).map {
            compose.mainClock.advanceTimeByFrame()
            (compose.onNodeWithTag("row0").getBoundsInRoot().top - top).value
        }
        // The finger's speed carries it a little further out first; from its peak it only comes back, never past.
        val peak = offsets.indexOf(offsets.max())
        offsets.drop(peak).zipWithNext().forEach { (a, b) -> assertTrue("one way back, never past the edge: $offsets", b <= a + 0.01f && b >= -0.01f) }
        val lastStep = offsets.zipWithNext().last { (a, b) -> a - b > 0.001f }.let { (a, b) -> a - b }
        assertTrue("lands softly (last step $lastStep dp): $offsets", lastStep < 1f)
        compose.mainClock.advanceTimeBy(1_500)
        assertEquals(top, compose.onNodeWithTag("row0").getBoundsInRoot().top)
        assertFalse(stretched.value.isNaN())
    }
}
