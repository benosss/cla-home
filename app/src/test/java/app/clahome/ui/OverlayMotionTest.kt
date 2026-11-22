package app.clahome.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import app.clahome.core.CallState
import app.clahome.core.Climate
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.OverlayEvent
import app.clahome.core.SafetyIssue
import app.clahome.core.Samples
import app.clahome.core.WarningKind
import app.clahome.ui.components.NextTurnChipSlot
import app.clahome.ui.components.distanceRolls
import app.clahome.ui.motion.Distances
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.Springs
import app.clahome.ui.overlay.CallMorphFrame
import app.clahome.ui.overlay.CallMorphKey
import app.clahome.ui.overlay.CallSide
import app.clahome.ui.overlay.OverlayActions
import app.clahome.ui.overlay.OverlayFrame
import app.clahome.ui.overlay.OverlayFrameKey
import app.clahome.ui.overlay.OverlayLayer
import app.clahome.ui.overlay.OverlayMoves
import app.clahome.ui.overlay.OverlayPlace
import app.clahome.ui.overlay.VolumeLevelKey
import app.clahome.ui.overlay.overlayTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * docs/MOTION.md "Catalogue" for the overlays, on the real Compose runtime with a paused clock: where each overlay
 * comes from and goes to, the alert legibility rule, replacement, in-place updates and retargeting halfway.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayMotionTest {

    @get:Rule
    val compose = createComposeRule()

    private val parked = MotionPolicy(moving = false, reduceMotion = false, animate = true)
    private val moving = MotionPolicy(moving = true, reduceMotion = false, animate = true)
    private val reduced = MotionPolicy(moving = false, reduceMotion = true, animate = true)

    // Each write tells the recomposer at once (as the app's main thread does), so the change shows on the next frame
    // of the paused clock instead of one frame later.
    private val eventState = mutableStateOf<OverlayEvent?>(null)
    private var event: OverlayEvent?
        get() = eventState.value
        set(value) {
            eventState.value = value
            Snapshot.sendApplyNotifications()
        }
    private val turnState = mutableStateOf<NextTurn?>(null)
    private var turn: NextTurn?
        get() = turnState.value
        set(value) {
            turnState.value = value
            Snapshot.sendApplyNotifications()
        }

    private val policyState = mutableStateOf(parked)
    private val generation = mutableIntStateOf(0)
    private var started = false

    private val safety = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT), 32)
    private val warning = OverlayEvent.Warning("tyre", WarningKind.LOW_TYRE, "Low tyre pressure", "Front right 1.8 bar")
    private val climate = OverlayEvent.ClimateFeedback(Climate(21.5f, 22f, fan = 4, auto = true, ac = true, recirc = false, defrost = false))
    private val ringing = OverlayEvent.Call(Samples.incomingCall)
    private val active = OverlayEvent.Call(CallState.Active(Samples.incomingCall.name, Samples.incomingCall.number, sinceMs = 0))
    private fun volume(level: Int) = OverlayEvent.VolumeFeedback(level = level, max = 30, muted = false)

    /**
     * A fresh overlay layer under [policy], already showing [initial] (at rest). Calling it again in the same test
     * starts over: the layer is composed anew, so nothing carries over from the previous run.
     */
    private fun show(policy: MotionPolicy, initial: OverlayEvent? = null) {
        event = initial
        policyState.value = policy
        generation.intValue++
        Snapshot.sendApplyNotifications()
        if (!started) {
            started = true
            compose.mainClock.autoAdvance = false
            val now = mutableStateOf(0L)
            val actions = OverlayActions(answer = {}, hangUp = {}, dismiss = {})
            compose.setContent {
                key(generation.intValue) {
                    CompositionLocalProvider(LocalMotion provides policyState.value) {
                        Box(Modifier.fillMaxSize()) { OverlayLayer(eventState.value, now, actions, KnobFocus(), route = null, wazeOnScreen = true) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(FRAME * 2)
    }

    /** The element tagged [name], or null if it isn't on screen. */
    private fun frame(name: String): OverlayFrame? {
        val nodes = compose.onAllNodesWithTag(overlayTag(name), useUnmergedTree = true).fetchSemanticsNodes()
        return nodes.firstOrNull()?.config?.get(OverlayFrameKey)?.invoke()
    }

    /** The element tagged [name]'s bounds in screen px. */
    private fun bounds(name: String) =
        compose.onAllNodesWithTag(overlayTag(name), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot

    private fun level(): Float =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(VolumeLevelKey), useUnmergedTree = true).fetchSemanticsNodes().single().config[VolumeLevelKey]()

    /** Steps the clock frame by frame for [ms], recording [read] after each frame (time from the first step). */
    private fun <T> run(ms: Long, read: () -> T): List<Pair<Long, T>> {
        val out = mutableListOf<Pair<Long, T>>()
        var t = 0L
        while (t < ms) {
            compose.mainClock.advanceTimeBy(FRAME)
            t += FRAME
            out += t to read()
        }
        return out
    }

    // ---- Pure: where things come from and go (docs/MOTION.md "Tokens" distances) ----

    @Test
    fun distancesFollowTheTable() {
        val pill = OverlayMoves.of(OverlayPlace.PILL, parked)
        assertEquals(-96f, pill.fromY) // from off the top edge (16 + 80)
        assertEquals(Springs.Snappy, pill.arriveToken)
        assertEquals(-96f, pill.toY)
        // Safety and warnings drop on snappy's response but never overshoot, parked too.
        val alert = OverlayMoves.of(OverlayPlace.PILL, parked, alert = true).arriveToken
        assertEquals(Springs.Snappy.responseSec, alert.responseSec)
        assertEquals(1f, alert.dampingRatio)
        assertEquals(-40f, OverlayMoves.of(OverlayPlace.PILL, moving).fromY) // moving: 40 px with a fade
        assertEquals(-136f, OverlayMoves.of(OverlayPlace.CALL_BANNER, parked).fromY)
        assertEquals(-40f, OverlayMoves.of(OverlayPlace.CALL_BANNER, moving).toY)

        val vol = OverlayMoves.of(OverlayPlace.VOLUME, moving)
        assertEquals(132f, vol.fromX) // off the right edge, moving too (it is small)
        assertEquals(132f, vol.toX)

        assertEquals(1.06f, OverlayMoves.of(OverlayPlace.CALL_CARD, parked).fromScale)
        assertEquals(1.03f, OverlayMoves.of(OverlayPlace.CALL_CARD, moving).fromScale)
        assertEquals(Distances.EXIT_SCALE, OverlayMoves.of(OverlayPlace.CALL_CARD, parked).toScale)
        assertEquals(Springs.Smooth, OverlayMoves.of(OverlayPlace.CALL_CARD, parked).arriveToken)

        val dim = OverlayMoves.of(OverlayPlace.BACKDROP, parked, replacedBy = OverlayPlace.PILL)
        assertEquals(OverlayMoves.of(OverlayPlace.BACKDROP, parked).copy(arriveToken = dim.arriveToken), dim)
        assertEquals(1f, dim.fromScale)
        assertEquals(1f, dim.toScale)
    }

    @Test
    fun replacementArrivesOnSmoothAndNeverCrossesInTheTopSlot() {
        val incoming = OverlayMoves.of(OverlayPlace.PILL, parked, replaced = OverlayPlace.PILL)
        assertEquals(Springs.Smooth, incoming.arriveToken)
        assertEquals(-40f, incoming.fromY)
        val leaving = OverlayMoves.of(OverlayPlace.PILL, parked, replacedBy = OverlayPlace.PILL)
        assertEquals(0f, leaving.toY) // it doesn't rise through the new one...
        assertEquals(0.96f, leaving.toScale) // ...it recedes in place
        // Different places: each goes its own way.
        assertEquals(132f, OverlayMoves.of(OverlayPlace.VOLUME, parked, replacedBy = OverlayPlace.CALL_CARD).toX)
        assertEquals(Springs.Smooth, OverlayMoves.of(OverlayPlace.VOLUME, parked, replaced = OverlayPlace.PILL).arriveToken)
    }

    @Test
    fun reduceMotionIsAlphaOnly() {
        OverlayPlace.entries.forEach { place ->
            val m = OverlayMoves.of(place, reduced, replaced = OverlayPlace.PILL, replacedBy = OverlayPlace.PILL)
            assertEquals(0f, m.fromX, 0f)
            assertEquals(0f, m.fromY, 0f)
            assertEquals(1f, m.fromScale, 0f)
            assertEquals(0f, m.toX, 0f)
            assertEquals(0f, m.toY, 0f)
            assertEquals(1f, m.toScale, 0f)
        }
    }

    // ---- Alerts: legible within 150 ms, never overshooting (docs/MOTION.md "Driving rules") ----

    @Test
    fun safetyAndWarningAreLegibleWithin150msParkedAndMoving() {
        for (policy in listOf(parked, moving)) {
            for ((alert, name) in listOf(safety to "safety", warning to "warning")) {
                show(policy)
                event = alert
                val frames = run(600) { frame(name)!! }
                val early = frames.last { it.first <= 2 * FRAME }.second
                assertTrue("$name ${policy.mode}: starts at once (${early.alpha})", early.alpha > 0.05f)
                val at150 = frames.last { it.first <= 150 }.second
                assertTrue("$name ${policy.mode}: alpha ${at150.alpha} at 150 ms", at150.alpha >= 0.9f)
                frames.forEach { (t, f) ->
                    assertTrue("$name ${policy.mode}: alpha overshoots at $t ms (${f.alpha})", f.alpha <= 1f + 1e-4f)
                    assertTrue("$name ${policy.mode}: drops past its place at $t ms (${f.translationY})", f.translationY <= 1e-3f)
                }
                assertEquals(0f, frames.last().second.translationY, 0.5f)
            }
        }
    }

    @Test
    fun aSafetyAlertReplacingAnotherPillIsStillLegibleWithin150ms() {
        for (policy in listOf(parked, moving)) {
            show(policy, initial = climate)
            event = safety
            val frames = run(300) { frame("safety")!! }
            assertTrue(frames.last { it.first <= 150 }.second.alpha >= 0.9f)
        }
    }

    // ---- Banners drop from the top and go back up ----

    @Test
    fun bannersDropFromOffTheTopParkedAnd40pxMoving() {
        show(parked)
        event = warning
        val parkedFrames = run(500) { frame("warning")!! }
        assertTrue(parkedFrames.first().second.translationY < -60f) // came from off screen (-96)
        show(moving)
        event = warning
        val movingFrames = run(500) { frame("warning")!! }
        val y0 = movingFrames.first().second.translationY
        assertTrue("moving starts within 40 px: $y0", y0 >= -40f && y0 < -15f)
        // Monotonic while moving: critically damped, no bounce.
        movingFrames.zipWithNext().forEach { (a, b) -> assertTrue(b.second.translationY >= a.second.translationY - 1e-3f) }
    }

    @Test
    fun aDismissedBannerSlidesBackUpOnExit() {
        show(parked, initial = warning)
        event = null
        val frames = run(600) { frame("warning") }
        val shown = frames.mapNotNull { it.second }
        assertTrue(shown.isNotEmpty())
        shown.zipWithNext().forEach { (a, b) -> assertTrue(b.translationY <= a.translationY + 1e-3f) }
        assertTrue(shown.last().translationY < -40f || shown.last().alpha < 0.05f)
        assertNull("gone once it has left", frames.last().second)
    }

    @Test
    fun aBannerDismissedWhileDroppingAndPostedAgainNeverJumps() {
        for (policy in listOf(parked, moving)) {
            show(policy)
            event = warning
            val ys = mutableListOf<Float>()
            val alphas = mutableListOf<Float>()
            for (step in 0 until 45) {
                when (step) {
                    4 -> event = null // dismissed halfway down
                    9 -> event = warning // and back while it is still rising
                }
                compose.mainClock.advanceTimeBy(FRAME)
                frame("warning")?.let {
                    ys += it.translationY
                    alphas += it.alpha
                }
            }
            assertEquals("${policy.mode}: on screen throughout", 45, ys.size)
            ys.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("${policy.mode}: y jumps at frame $i: $a -> $b", abs(b - a) < 24f) }
            alphas.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("${policy.mode}: alpha jumps at frame $i: $a -> $b", abs(b - a) < 0.35f) }
            assertEquals(0f, ys.last(), 0.5f)
            assertEquals(1f, alphas.last(), 0.01f)
        }
    }

    // ---- The call ----

    @Test
    fun theCallCardArrivesFrom106ParkedAnd103MovingOverAFadingDim() {
        for ((policy, from) in listOf(parked to 1.06f, moving to 1.03f)) {
            show(policy)
            event = ringing
            val frames = run(600) { frame("call-card")!! to frame("call-dim")!! }
            // Frame 1 composes the card; frame 2 is its first animated frame (already one step in).
            val (card0, dim0) = frames[1].second
            assertTrue("${policy.mode}: card starts near $from (${card0.scale})", card0.scale > from - 0.01f && card0.scale <= from)
            assertTrue(dim0.alpha in 0.01f..0.9f)
            frames.forEach { (_, f) ->
                assertEquals("the backdrop never scales", 1f, f.second.scale, 0f)
                assertEquals(0f, f.second.translationY, 0f)
            }
            // Smooth is critically damped: the scale only shrinks, to exactly 1.
            frames.zipWithNext().forEach { (a, b) -> assertTrue(b.second.first.scale <= a.second.first.scale + 1e-4f) }
            assertEquals(1f, frames.last().second.first.scale, 0.001f)
            assertTrue(frames.last { it.first <= 150 }.second.first.alpha >= 0.9f)
            // At rest the card keeps its own width and the dim stops at the Waze panel (G3: never dim the map).
            val card = bounds("call-card")
            assertEquals(640f, card.width, 1f)
            assertEquals(196f, card.left, 1f)
            assertEquals(1032f, bounds("call-dim").right, 1f)
        }
    }

    @Test
    fun aDeclinedCallFadesOutAt096() {
        show(parked, initial = ringing)
        event = null
        val frames = run(600) { frame("call-card") }
        val shown = frames.mapNotNull { it.second }
        assertTrue(shown.last().scale < 0.97f)
        shown.zipWithNext().forEach { (a, b) -> assertTrue(b.alpha <= a.alpha + 1e-4f) }
        assertNull(frames.last().second)
    }

    @Test
    fun answeringMorphsParkedAndCrossfadesMoving() {
        // Parked: the shared morph carries the card into the banner; the banner never drops in from the top.
        show(parked, initial = ringing)
        event = active
        val parkedFrames = run(900) { frame("call-banner") to frame("call-dim") }
        parkedFrames.mapNotNull { it.second.first }.forEach { assertEquals(0f, it.translationY, 0f) }
        assertNotNull(parkedFrames.last().second.first)
        assertNull("the dim has gone", parkedFrames.last().second.second)
        val dims = parkedFrames.mapNotNull { it.second.second }
        dims.zipWithNext().forEach { (a, b) -> assertTrue(b.alpha <= a.alpha + 1e-4f) }

        // Moving: a crossfade in place.
        show(moving, initial = ringing)
        event = active
        val movingFrames = run(600) { frame("call-banner") to frame("call-card") }
        val banner0 = movingFrames[1].second.first!!
        assertTrue("fades in (${banner0.alpha})", banner0.alpha in 0.01f..0.9f)
        assertEquals(0f, banner0.translationY, 0f)
        assertEquals(1f, banner0.scale, 0f)
        movingFrames.mapNotNull { it.second.second }.forEach { assertEquals("no scale while crossfading", 1f, it.scale, 0f) }
        assertNull(movingFrames.last().second.second)
    }

    /** Each morph side on screen now (the card's and the banner's contents). */
    private fun morph(): Map<CallSide, CallMorphFrame> =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(CallMorphKey), useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.config[CallMorphKey]() }.associateBy { it.side }

    @Test
    fun parkedTheCardsSurfaceTurnsIntoTheBannersWhileTheContentsCrossfade() {
        show(parked, initial = ringing)
        val card = bounds("call-card")
        event = active
        val frames = run(1_000) { morph() }
        // The banner's surface starts exactly where the card is and ends exactly where the banner lives.
        val first = frames.first { it.second[CallSide.BANNER] != null }.second.getValue(CallSide.BANNER)
        assertTrue(first.morphing)
        assertEquals(card.left, first.bounds.left, 2f)
        assertEquals(card.top, first.bounds.top, 2f)
        assertEquals(card.width, first.bounds.width, 2f)
        assertEquals(card.height, first.bounds.height, 4f)
        val last = frames.last().second.getValue(CallSide.BANNER)
        assertFalse("settled", last.morphing)
        assertEquals(androidx.compose.ui.geometry.Rect(24f, 24f, 1008f, 136f), last.bounds)
        assertNull("the card has gone", frames.last().second[CallSide.CARD])
        // One continuous movement: no jumps, and the gentle token barely overshoots (at most 2 px).
        val banner = frames.mapNotNull { it.second[CallSide.BANNER] }
        banner.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("width jumps at frame $i", abs(b.bounds.width - a.bounds.width) < 80f)
            assertTrue("height jumps at frame $i", abs(b.bounds.height - a.bounds.height) < 80f)
        }
        banner.forEach { assertTrue("overshoots: ${it.bounds}", it.bounds.width <= 984f + 2f && it.bounds.height >= 112f - 2f) }
        // The contents crossfade: the card's fade out while the banner's fade in.
        val cardAlphas = frames.mapNotNull { it.second[CallSide.CARD]?.contentAlpha }
        cardAlphas.zipWithNext().forEach { (a, b) -> assertTrue(b <= a + 1e-4f) }
        val bannerAlphas = banner.map { it.contentAlpha }
        bannerAlphas.zipWithNext().forEach { (a, b) -> assertTrue(b >= a - 1e-4f) }
        assertEquals(1f, bannerAlphas.last(), 0.002f)
    }

    @Test
    fun aCallThatEndsHalfwayThroughTheMorphLeavesFromWhereItIs() {
        show(parked, initial = ringing)
        event = active
        val widths = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        for (step in 0 until 40) {
            if (step == 8) event = null
            compose.mainClock.advanceTimeBy(FRAME)
            morph()[CallSide.BANNER]?.let { widths += it.bounds.width }
            frame("call-banner")?.let { ys += it.translationY }
        }
        widths.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("morph jumps at frame $i: $a -> $b", abs(b - a) < 80f) }
        ys.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("y jumps at frame $i: $a -> $b", abs(b - a) < 40f) }
        assertTrue("it rose back up", ys.last() < -20f || frame("call-banner") == null)
    }

    @Test
    fun anEndedCallBannerSlidesBackUp() {
        show(parked, initial = active)
        event = null
        val shown = run(600) { frame("call-banner") }.mapNotNull { it.second }
        shown.zipWithNext().forEach { (a, b) -> assertTrue(b.translationY <= a.translationY + 1e-3f) }
        assertTrue(shown.last().translationY < -60f || shown.last().alpha < 0.05f)
    }

    // ---- Volume ----

    @Test
    fun theVolumeBarSlidesInFromTheRightEdgeAndOutAgain() {
        show(parked)
        event = volume(10)
        val inFrames = run(500) { frame("volume")!! }
        assertTrue(inFrames.first().second.translationX > 60f)
        assertEquals(0f, inFrames.last().second.translationX, 0.5f)
        inFrames.forEach { assertEquals(0f, it.second.translationY, 0f) }
        event = null
        val outFrames = run(600) { frame("volume") }.mapNotNull { it.second }
        outFrames.zipWithNext().forEach { (a, b) -> assertTrue(b.translationX >= a.translationX - 1e-3f) }
        assertTrue(outFrames.last().translationX > 60f || outFrames.last().alpha < 0.05f)
    }

    @Test
    fun theLevelGlidesThroughQuickChangesWithoutRestartingOrReEntering() {
        show(parked, initial = volume(10))
        run(600) { }
        val start = level()
        assertEquals(10f / 30f, start, 0.002f)
        // Quick clicks up, then a turn back down halfway: one continuous glide.
        val samples = mutableListOf<Float>()
        val frames = mutableListOf<OverlayFrame>()
        for (step in 0 until 40) {
            when (step) {
                0 -> event = volume(14)
                3 -> event = volume(18)
                6 -> event = volume(22)
                9 -> event = volume(6)
            }
            compose.mainClock.advanceTimeBy(FRAME)
            samples += level()
            frames += frame("volume")!!
        }
        samples.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("jump at frame $i: $a -> $b", abs(b - a) < 0.06f) }
        assertTrue("rose before turning back", samples.max() > 16f / 30f)
        assertEquals(6f / 30f, samples.last(), 0.01f)
        // The same overlay updating never re-enters: it stays in place and opaque.
        frames.forEach {
            assertEquals(1f, it.alpha, 1e-4f)
            assertEquals(0f, it.translationX, 0.5f)
        }
    }

    @Test
    fun aVolumeBarLeavingAndComingBackHalfwayNeverJumps() {
        show(parked)
        event = volume(10)
        val xs = mutableListOf<Float>()
        val alphas = mutableListOf<Float>()
        for (step in 0 until 45) {
            when (step) {
                5 -> event = null // leave while still arriving
                10 -> event = volume(12) // and come back while leaving
            }
            compose.mainClock.advanceTimeBy(FRAME)
            frame("volume")?.let {
                xs += it.translationX
                alphas += it.alpha
            }
        }
        assertEquals("on screen throughout", 45, xs.size)
        xs.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("x jumps at frame $i: $a -> $b", abs(b - a) < 30f) }
        alphas.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("alpha jumps at frame $i: $a -> $b", abs(b - a) < 0.35f) }
        assertEquals(0f, xs.last(), 0.5f)
    }

    @Test
    fun aCallDeclinedWhileStillArrivingShrinksFromWhereItIs() {
        show(parked)
        event = ringing
        val scales = mutableListOf<Float>()
        for (step in 0 until 30) {
            if (step == 6) event = null
            compose.mainClock.advanceTimeBy(FRAME)
            frame("call-card")?.let { scales += it.scale }
        }
        scales.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("scale jumps at frame $i: $a -> $b", abs(b - a) < 0.02f) }
        assertTrue(scales.last() < 1f)
    }

    // ---- Replacement and in-place updates ----

    @Test
    fun aHigherPriorityOverlayReplacesWithoutTwoOpaqueCards() {
        for (policy in listOf(parked, moving)) {
            show(policy, initial = climate)
            event = safety
            val frames = run(600) { frame("climate") to frame("safety") }
            frames.forEach { (t, f) ->
                val (old, new) = f
                if (old != null && new != null) assertFalse("${policy.mode}: both opaque at $t ms", old.alpha > 0.98f && new.alpha > 0.98f)
            }
            // The old one recedes in place (same slot); the new one drops only 40 px, on smooth.
            val oldFrames = frames.mapNotNull { it.second.first }
            assertTrue(oldFrames.isNotEmpty())
            oldFrames.forEach { assertEquals(0f, it.translationY, 0f) }
            val new0 = frames.first().second.second!!
            assertTrue("new arrives from 40 px above (${new0.translationY})", new0.translationY in -40f..-10f)
            assertNull(frames.last().second.first)
        }
    }

    @Test
    fun aCallReplacingTheVolumeBarSendsItOutRight() {
        show(parked, initial = volume(12))
        event = ringing
        val frames = run(600) { frame("volume") to frame("call-card") }
        val vol = frames.mapNotNull { it.second.first }
        assertTrue(vol.last().translationX > 20f || vol.last().alpha < 0.05f)
        frames.forEach { (t, f) ->
            val (old, new) = f
            if (old != null && new != null) assertFalse("both opaque at $t ms", old.alpha > 0.98f && new.alpha > 0.98f)
        }
    }

    @Test
    fun aClimateUpdateAnimatesInPlace() {
        show(parked, initial = climate)
        run(400) { }
        event = OverlayEvent.ClimateFeedback(climate.climate.copy(leftC = 22.5f, fan = 6))
        run(400) { frame("climate")!! }.forEach { (_, f) ->
            assertEquals(1f, f.alpha, 1e-4f)
            assertEquals(0f, f.translationY, 1e-3f)
            assertEquals(1f, f.scale, 1e-4f)
        }
    }

    @Test
    fun reduceMotionCrossfadesOnly() {
        show(reduced)
        event = ringing
        val frames = run(400) { frame("call-card")!! }
        frames.forEach { assertEquals(1f, it.second.scale, 0f) }
        assertTrue(frames.first().second.alpha < 1f)
        event = warning
        run(400) { frame("warning") }.mapNotNull { it.second }.forEach { assertEquals(0f, it.translationY, 0f) }
    }

    // ---- Next-turn chip ----

    @Test
    fun distanceRollsOnlyForSlowUpdatesOfTheSameInstruction() {
        val a = NextTurn(Maneuver.RIGHT, "300 m", "High Street", 10_000)
        assertTrue(distanceRolls(a, a.copy(distanceLabel = "250 m", updatedAtMs = 11_500)))
        assertFalse("faster than once a second snaps", distanceRolls(a, a.copy(distanceLabel = "250 m", updatedAtMs = 10_400)))
        assertFalse("a new instruction snaps", distanceRolls(a, a.copy(maneuver = Maneuver.LEFT, distanceLabel = "250 m", updatedAtMs = 12_000)))
        assertFalse("a new street snaps", distanceRolls(a, a.copy(street = "Mill Lane", distanceLabel = "250 m", updatedAtMs = 12_000)))
        assertFalse("a new unit snaps", distanceRolls(a.copy(distanceLabel = "1.1 km"), a.copy(distanceLabel = "900 m", updatedAtMs = 12_000)))
        assertFalse("the same label doesn't roll", distanceRolls(a, a.copy(updatedAtMs = 12_000)))
    }

    @Test
    fun theChipSlotFadesInAndOutWhileWhatIsBelowSlidesWithoutJumping() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides parked) {
                Box(Modifier.fillMaxSize()) {
                    NextTurnChipSlot(turnState.value) { androidx.compose.foundation.text.BasicText("Up next") }
                }
            }
        }
        compose.mainClock.advanceTimeBy(FRAME)
        assertTrue(compose.onAllNodesWithText("300 m").fetchSemanticsNodes().isEmpty())
        assertEquals(0f, belowTop(), 0.5f)

        turn = NextTurn(Maneuver.RIGHT, "300 m", "High Street", 0)
        val down = run(700) { belowTop() }.map { it.second }
        assertEquals(1, compose.onAllNodesWithText("300 m").fetchSemanticsNodes().size)
        down.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("slides down only, at frame $i: $a -> $b", b >= a - 0.5f)
            assertTrue("no jump at frame $i: $a -> $b", b - a < 30f)
        }
        assertEquals("room for the 88 px chip and the 28 px gap", 116f, down.last(), 1f)

        turn = null
        compose.mainClock.advanceTimeBy(FRAME * 3)
        assertEquals("still leaving, with the last turn", 1, compose.onAllNodesWithText("300 m").fetchSemanticsNodes().size)
        val up = run(800) { belowTop() }.map { it.second }
        up.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("no jump at frame $i: $a -> $b", abs(b - a) < 30f) }
        assertEquals(0f, up.last(), 0.5f)
        assertTrue(compose.onAllNodesWithText("300 m").fetchSemanticsNodes().isEmpty())
    }

    /** Top of the "Up next" text below the chip slot, in px. */
    private fun belowTop(): Float = compose.onAllNodesWithText("Up next").fetchSemanticsNodes().single().boundsInRoot.top

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithText(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true)

    private companion object {
        const val FRAME = 16L
    }
}
