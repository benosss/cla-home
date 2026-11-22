package app.clahome.ui

import android.os.Bundle
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.clahome.ui.components.FocusRingLayer
import app.clahome.ui.components.focusRing
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.clahome.core.DrivingState
import app.clahome.core.Page
import app.clahome.core.SpeedSource
import app.clahome.core.UiAction
import app.clahome.ui.components.FocusRingProbe
import app.clahome.ui.components.NO_CLIP
import app.clahome.ui.components.visibleClip
import app.clahome.ui.pages.AppTile
import app.clahome.ui.pages.AppsPage
import app.clahome.ui.pages.launchTile
import app.clahome.ui.pages.scaleUpOptions
import app.clahome.ui.theme.LocalAnimate
import app.clahome.ui.theme.LocalWallClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * The navigation moments of docs/MOTION.md on the real UI and a paused clock: the rail pill, page changes, the
 * knob focus ring, the settles and the app launch zoom. Every moment is interrupted halfway at least once to show
 * that it carries on from where it is, without a jump.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavMotionTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var fake: FakeServices
    private val owner = TestLifecycleOwner()

    @Before
    fun setUp() {
        fake = FakeServices(RuntimeEnvironment.getApplication())
    }

    private fun show(page: Page, moving: Boolean = false, boot: Boolean = false) {
        fake.drivingState.value = if (moving) MOVING else PARKED
        fake.navigator.navigate(page)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalAnimate provides true,
                LocalWallClock provides { WALL_MS },
                LocalLifecycleOwner provides owner,
                LocalBootGate provides BootGate { boot },
            ) {
                UiModule.Root(fake)
            }
        }
        if (!boot) settle()
    }

    private fun settle() = compose.mainClock.advanceTimeBy(2_000)

    private fun frame() = compose.mainClock.advanceTimeByFrame()

    private fun <T> probe(key: SemanticsPropertyKey<() -> T>, pick: (List<SemanticsNode>) -> SemanticsNode = { it.single() }): () -> T {
        val node = pick(compose.onAllNodes(SemanticsMatcher.keyIsDefined(key), useUnmergedTree = true).fetchSemanticsNodes())
        val read = node.config[key]
        return { read() }
    }

    private fun pillY() = probe(RailPillY)()

    /** The rail's item column starts 60 px down the screen (card at 24, padding 36). */
    private fun itemTop(label: String) = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.top - 60f

    private fun knob(action: UiAction) {
        fake.uiActions.tryEmit(action)
    }

    /**
     * One knob detent at tab level (REQUIREMENTS F4: turn = next/previous rail tab). The knob coalesces detents closer
     * than 200 ms on the env clock, which FakeServices holds still, so only the first detent of a test goes through the
     * knob; later rail steps use [railStep], the same navigation the knob ends in.
     */
    private fun turn(delta: Int) = knob(if (delta > 0) UiAction.FocusNext else UiAction.FocusPrev)

    /** A rail step through the navigator: what a knob detent does once it is shown. */
    private fun railStep(delta: Int) = fake.navigator.navigate(NavigatorImpl.railNeighbour(fake.navigator.page.value, delta))

    private fun tap(label: String) {
        compose.onNodeWithContentDescription(label).performClick()
    }

    // ---- Rail ----

    @Test
    fun theRailPillRestsExactlyOnTheActiveItem() {
        show(Page.MEDIA)
        assertEquals(itemTop("Media"), pillY(), 0.01f)
        tap("Car")
        settle()
        assertEquals(itemTop("Car"), pillY(), 0.01f)
    }

    @Test
    fun thePillGlidesOnSnappyWithASmallOvershootParked() {
        show(Page.MEDIA)
        val from = pillY()
        tap("Apps")
        val to = itemTop("Apps")
        val ys = (0 until 30).map { frame(); pillY() }
        // It starts at once (within a frame or two of the tap) and moves without a jump.
        assertTrue("moving by the third frame: ${ys.take(3)}", abs(ys[2] - from) > 1f)
        assertSmooth(listOf(from) + ys, maxStep = 0.3f * (to - from))
        val overshoot = ys.max() - to
        assertTrue("parked: snappy overshoots a little ($overshoot px)", overshoot > 0.5f && overshoot < 0.08f * (to - from))
        settle()
        assertEquals(to, pillY(), 0.01f)
    }

    @Test
    fun movingThePillNeverOvershoots() {
        show(Page.MEDIA, moving = true)
        tap("Apps")
        val to = itemTop("Apps")
        val ys = (0 until 40).map { frame(); pillY() }
        assertTrue("moving: critically damped, max ${ys.max()} vs $to", ys.max() <= to + 0.01f)
    }

    @Test
    fun aSecondChangeHalfwayGlidesOnFromWhereThePillIs() {
        show(Page.MEDIA)
        val ys = mutableListOf(pillY())
        // Through the navigator, so no input injection moves the paused clock between frames.
        fake.navigator.navigate(Page.APPS)
        repeat(5) { frame(); ys += pillY() }
        // Reverse halfway: back to Phone.
        fake.navigator.navigate(Page.PHONE)
        repeat(40) { frame(); ys += pillY() }
        // It moved on the very first frame and every frame after, and the reverse is neither a jump nor a stall.
        assertTrue("moving on the first frame: $ys", ys[1] > ys[0] + 1f)
        // Media to Apps is 230 px: snappy peaks near 3 px/ms, under 60 px per 16 ms test frame.
        assertSmooth(ys, maxStep = 60f)
        assertNoJerk(ys, maxChange = 30f)
        // It kept its downward speed for a moment (momentum), then came back.
        assertTrue("momentum after the retarget: $ys", ys[6] > ys[5] + 1f)
        settle()
        assertEquals(itemTop("Phone"), pillY(), 0.01f)
    }

    @Test
    fun leavingHomeTheItemsGlideToTheirPlacesUnderTheClock() {
        show(Page.HOME)
        val homeTop = itemTop("Media")
        turn(1)
        val tops = mutableListOf(homeTop)
        repeat(30) { frame(); tops += itemTop("Media") }
        settle()
        val pagedTop = itemTop("Media")
        assertTrue("Media moves down under the clock: $homeTop -> $pagedTop", pagedTop > homeTop + 20f)
        assertSmooth(tops, maxStep = 12f)
        assertEquals(pagedTop, tops.last(), 1f)
        // The pill rides along and ends on Media.
        assertEquals(itemTop("Media"), pillY(), 0.01f)
    }

    @Test
    fun duringAFastKnobSpinThePillFollowsEveryDetentBeforeThePageChanges() {
        show(Page.HOME)
        turn(1) // Media shows at once
        frame()
        turn(1) // the env clock stands still: coalesced, Phone pending
        frame()
        repeat(6) { frame() } // ~100 ms: well inside the 200 ms spin window
        assertEquals("the page waits for the spin's end", Page.MEDIA, fake.navigator.page.value)
        assertTrue("the pill is on its way to Phone: ${pillY()} vs ${itemTop("Phone")}", pillY() > itemTop("Media") + 20f)
        settle()
        assertEquals(Page.PHONE, fake.navigator.page.value)
        assertEquals(itemTop("Phone"), pillY(), 0.01f)
    }

    @Test
    fun movingTheItemsTakeTheirPlacesAtOnceWhenTheClockComesAndThePillDoesntJump() {
        show(Page.HOME, moving = true)
        val homeTop = itemTop("Phone")
        val from = pillY()
        fake.navigator.navigate(Page.MEDIA)
        val tops = mutableListOf<Float>()
        val pills = mutableListOf(from)
        repeat(20) { frame(); tops += itemTop("Phone"); pills += pillY() }
        settle()
        val pagedTop = itemTop("Phone")
        assertTrue("the clock makes room: $homeTop -> $pagedTop", pagedTop > homeTop + 10f)
        // No glide beside the driver: the items are in place from the first frame.
        tops.forEach { assertEquals(pagedTop, it, 0.5f) }
        // The pill glides on from where it was drawn, critically damped, to Media.
        assertSmooth(pills, maxStep = 60f)
        assertTrue("no overshoot while moving: $pills", pills.max() <= itemTop("Media") + 0.01f)
        assertEquals(itemTop("Media"), pillY(), 0.01f)
    }

    // ---- Pages ----

    private fun topOf(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun leftOf(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

    @Test
    fun goingDownTheRailTheNewPageRises() {
        show(Page.CAR)
        turn(1) // Car -> Apps
        val early = firstFramesOf("Play Store") { topOf(it) }
        settle()
        val rest = topOf("Play Store")
        assertTrue("enters from below: $early vs $rest", early > rest + 4f && early <= rest + 24.5f)
    }

    /** [read] of [text] on the first frames it is on screen (its third frame, where the move is well under way). */
    private fun firstFramesOf(text: String, read: (String) -> Float): Float {
        var seen = 0
        repeat(10) {
            frame()
            if (runCatching { read(text) }.isSuccess && ++seen == 3) return read(text)
        }
        throw AssertionError("$text never showed")
    }

    @Test
    fun goingUpTheRailTheNewPageDropsAndAMoveHalfwayReversesSmoothly() {
        show(Page.APPS)
        turn(-1) // Apps -> Car
        frame()
        frame()
        val rest = run { settle(); topOf("Original screen") }
        railStep(1) // back to Apps
        settle()
        railStep(-1)
        val tops = mutableListOf<Float>()
        repeat(3) { frame(); tops += topOf("Original screen") }
        assertTrue("enters from above: ${tops.last()} vs $rest", tops.last() < rest - 2f)
        // Halfway, back down the rail: the Car page leaves from where it is.
        railStep(1)
        repeat(6) {
            frame()
            runCatching { topOf("Original screen") }.getOrNull()?.let { tops += it }
        }
        assertSmooth(tops, maxStep = 10f)
    }

    @Test
    fun appsToSettingsIsAPushFromTheRightAndBackFromTheLeft() {
        show(Page.APPS)
        fake.navigator.navigate(Page.SETTINGS)
        val early = firstFramesOf("Sound") { leftOf(it) }
        settle()
        val rest = leftOf("Sound")
        assertTrue("Settings comes in from the right: $early vs $rest", early > rest + 10f && early <= rest + 120.5f)
        knob(UiAction.Back)
        val back = firstFramesOf("Play Store") { leftOf(it) }
        settle()
        val home = leftOf("Play Store")
        assertTrue("Apps comes back from the left: $back vs $home", back < home - 10f)
    }

    @Test
    fun movingPagesOnlyCrossfade() {
        show(Page.CAR, moving = true)
        turn(1)
        val first = firstFramesOf("Play Store") { topOf(it) }
        repeat(10) {
            frame()
            assertEquals(first, topOf("Play Store"), 0.01f)
        }
        fake.navigator.navigate(Page.SETTINGS)
        val left = firstFramesOf("Sound") { leftOf(it) }
        repeat(10) {
            frame()
            assertEquals(left, leftOf("Sound"), 0.01f)
        }
    }

    @Test
    fun aPageChangeRecomposesABoundedNumberOfTimes() {
        show(Page.HOME)
        RecomposeProbe.reset()
        RecomposeProbe.enabled = true
        try {
            turn(1)
            repeat(40) { frame() } // the whole glide, shift and fade, ~640 ms
            val media = RecomposeProbe.count("Page:MEDIA")
            val root = RecomposeProbe.count("Root")
            assertTrue("the Media page composed $media times during the change", media in 1..4)
            assertTrue("Root recomposed $root times during the change", root <= 2)
            // And the ring never recomposes a page once it has arrived (Media has no page level, so on Apps: the
            // knob's push enters the page, then two turns glide the ring).
            railStep(1)
            railStep(1)
            railStep(1)
            settle()
            RecomposeProbe.reset()
            knob(UiAction.Activate)
            repeat(30) { frame() }
            knob(UiAction.FocusNext)
            repeat(30) { frame() }
            knob(UiAction.FocusNext)
            repeat(30) { frame() }
            assertTrue("focus glide recomposed Apps ${RecomposeProbe.count("Page:APPS")} times", RecomposeProbe.count("Page:APPS") <= 4)
        } finally {
            RecomposeProbe.enabled = false
        }
    }

    @Test
    fun pageDirections() {
        assertEquals(PageChange(PageMove.SHIFT, 1), pageChange(Page.HOME, Page.MEDIA))
        assertEquals(PageChange(PageMove.SHIFT, -1), pageChange(Page.CAR, Page.HOME))
        assertEquals(PageChange(PageMove.SHIFT, 1), pageChange(Page.PHONE, Page.APPS))
        assertEquals(PageChange(PageMove.PUSH, 1), pageChange(Page.APPS, Page.SETTINGS))
        assertEquals(PageChange(PageMove.PUSH, -1), pageChange(Page.SETTINGS, Page.APPS))
        assertEquals(PageChange(PageMove.PUSH, 1), pageChange(Page.SETTINGS, Page.SPOTIFY_SIGN_IN))
        assertEquals(PageChange(PageMove.PUSH, -1), pageChange(Page.SPOTIFY_SIGN_IN, Page.APPS))
        // Off the rail counts as its rail page: Settings is under Apps, the last item.
        assertEquals(PageChange(PageMove.SHIFT, -1), pageChange(Page.SETTINGS, Page.HOME))
        assertEquals(PageChange(PageMove.SHIFT, -1), pageChange(Page.SPOTIFY_SIGN_IN, Page.MEDIA))
        assertEquals(PageChange(PageMove.FADE, 0), pageChange(Page.CAR, Page.CAR))
    }

    // ---- Knob focus ring ----

    private fun ring(): FloatArray = probe(FocusRingProbe) { nodes -> nodes.maxBy { it.boundsInRoot.width } }()

    private fun tileBounds(label: String): Rect {
        // The tile is the clickable around the label.
        val n = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        var p: SemanticsNode? = n
        while (p != null && p.boundsInRoot.width < 300f) p = p.parent
        return p!!.boundsInRoot
    }

    @Test
    fun theRingAppearsOnTheFirstTurnSettlingFrom104AndIsVisibleAtOnce() {
        show(Page.APPS)
        assertEquals(0f, ring()[5], 0f)
        knob(UiAction.Activate) // the push enters the page: the ring appears on Waze
        var first = ring()
        repeat(6) { if (first[5] == 0f) { frame(); first = ring() } }
        assertTrue("fading in from the first frames: alpha ${first[5]}", first[5] > 0.1f)
        assertTrue("settling from 1.04: ${first[4]}", first[4] > 1.005f && first[4] <= 1.04f)
        settle()
        val rest = ring()
        val waze = tileBounds("Waze")
        assertEquals(waze.left, rest[0], 0.5f)
        assertEquals(waze.top, rest[1], 0.5f)
        assertEquals(waze.right, rest[2], 0.5f)
        assertEquals(1f, rest[4], 0.001f)
        assertEquals(1f, rest[5], 0.001f)
    }

    @Test
    fun theRingGlidesFullyVisibleAndATurnHalfwayGlidesOn() {
        show(Page.APPS)
        knob(UiAction.Activate) // enters on Waze
        settle()
        val start = ring()[0]
        knob(UiAction.FocusNext) // -> Spotify
        val lefts = mutableListOf(start)
        repeat(4) {
            frame()
            val r = ring()
            lefts += r[0]
            assertEquals("fully visible while gliding", 1f, r[5], 0.001f)
            assertEquals("no settle scale while gliding", 1f, r[4], 0.001f)
        }
        knob(UiAction.FocusNext) // -> YT Music, halfway
        repeat(30) {
            frame()
            val r = ring()
            lefts += r[0]
            assertEquals(1f, r[5], 0.001f)
        }
        assertSmooth(lefts, maxStep = 160f)
        assertNoJerk(lefts, maxChange = 80f)
        assertTrue("no frame of standstill at the second turn: $lefts", lefts[5] > lefts[4] + 5f)
        assertTrue("it moved right the whole time (momentum kept)", lefts.zipWithNext().take(8).all { (a, b) -> b >= a - 0.5f })
        settle()
        assertEquals(tileBounds("YT Music").left, ring()[0], 0.5f)
    }

    @Test
    fun theRingStaysUpWhileFocusMovesIntoARowThatIsStillBeingComposed() {
        var focused by mutableIntStateOf(4)
        val parked = app.clahome.ui.motion.MotionPolicy(moving = false, reduceMotion = false, animate = true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides true, app.clahome.ui.motion.LocalMotion provides parked) {
                FocusRingLayer(Modifier.size(800.dp, 400.dp), inPage = { focused >= 0 }) {
                    val grid = rememberLazyGridState()
                    // Like the Apps page: the focused tile is scrolled into view, so a row below is composed late.
                    LaunchedEffect(focused) { if (focused >= 0) grid.scrollToItem(focused) }
                    LazyVerticalGrid(GridCells.Fixed(4), state = grid, modifier = Modifier.size(800.dp, 200.dp)) {
                        items(16) { i -> Box(Modifier.padding(8.dp).focusRing(focused == i, 12).height(84.dp)) }
                    }
                }
            }
        }
        settle()
        assertEquals(1f, ring()[5], 0.001f)
        setFocused { focused = 12 } // two rows down: not composed yet
        val alphas = (0 until 40).map { frame(); ring()[5] }
        assertTrue("fully visible on every frame: $alphas", alphas.all { it >= 0.99f })
        settle()
        assertEquals(1f, ring()[5], 0.001f)
        // And when the knob leaves the page level it does fade out.
        setFocused { focused = -1 }
        settle()
        assertEquals(0f, ring()[5], 0.003f)
    }

    private fun setFocused(write: () -> Unit) = compose.runOnUiThread {
        write()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
    }

    @Test
    fun aTouchFadesTheRingOut() {
        show(Page.APPS)
        knob(UiAction.Activate)
        settle()
        compose.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(8f, 8f)); up() }
        frame()
        frame()
        val fading = ring()[5]
        assertTrue("fading: $fading", fading in 0.01f..0.99f)
        settle()
        assertEquals(0f, ring()[5], 0.003f)
    }

    @Test
    fun theRingIsCutOffOnlyWhereAListCutsItsItemOff() {
        val item = Rect(100f, 600f, 500f, 900f)
        // Fully in view: the ring (6 px outside the item) isn't clipped at all.
        assertEquals(NO_CLIP, visibleClip(item, item))
        // The grid's viewport ends at 702: clipped there, and only there.
        val cut = visibleClip(item, Rect(100f, 600f, 500f, 702f))
        assertEquals(702f, cut.bottom, 0f)
        assertTrue(cut.top < -1_000f && cut.left < -1_000f && cut.right > 10_000f)
        // Scrolled out of sight: nothing is drawn.
        assertTrue(visibleClip(item, Rect.Zero).isEmpty)
    }

    // ---- Settles ----

    private fun settleProbe(page: Boolean) = probe(SettleProbe) { nodes -> if (page) nodes.maxBy { it.boundsInRoot.width } else nodes.minBy { it.boundsInRoot.width } }

    @Test
    fun backFromAnotherAppThePageSettlesInParked() {
        show(Page.HOME)
        val page = settleProbe(page = true)
        assertTrue(page().contentEquals(floatArrayOf(1f, 1f)))
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        // Set before the first frame after the return is drawn.
        assertEquals(SETTLE_SCALE, page()[0], 0.0001f)
        assertEquals(SETTLE_ALPHA, page()[1], 0.0001f)
        val values = (0 until 30).map { frame(); page() }
        assertSmooth(values.map { it[1] }, maxStep = 0.25f)
        assertTrue("scale never goes under 1 (smooth: no overshoot)", values.all { it[0] >= 1f - 0.0001f })
        settle()
        assertTrue(page().contentEquals(floatArrayOf(1f, 1f)))
        // The rail doesn't settle on a return: page content only.
        assertTrue(settleProbe(page = false)().contentEquals(floatArrayOf(1f, 1f)))
    }

    @Test
    fun backFromAnotherAppWhileMovingIsAlphaOnly() {
        show(Page.HOME, moving = true)
        val page = settleProbe(page = true)
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        assertEquals(1f, page()[0], 0f)
        assertEquals(SETTLE_ALPHA, page()[1], 0.0001f)
        settle()
        assertTrue(page().contentEquals(floatArrayOf(1f, 1f)))
    }

    @Test
    fun aReturnHalfwayThroughASettleCarriesOn() {
        show(Page.HOME)
        val page = settleProbe(page = true)
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        repeat(6) { frame() }
        assertTrue(page()[1] > SETTLE_ALPHA)
        // A page change halfway doesn't restart or cut the settle.
        turn(1)
        val alphas = (0 until 20).map { frame(); page()[1] }
        assertTrue(alphas.zipWithNext().all { (a, b) -> b >= a - 0.0001f })
        settle()
        assertEquals(1f, page()[1], 0f)
    }

    @Test
    fun theBootSettleStaggersTheRailTheInfoColumnAndTheMusicCard() {
        show(Page.HOME, boot = true)
        val rail = settleProbe(page = false)
        val regions = probe(BootRegionsProbe)
        // The first frame: all three start a touch large and faded.
        assertTrue(rail().contentEquals(floatArrayOf(SETTLE_SCALE, SETTLE_ALPHA)))
        assertTrue(regions().contentEquals(floatArrayOf(SETTLE_SCALE, SETTLE_ALPHA, SETTLE_SCALE, SETTLE_ALPHA)))
        compose.mainClock.advanceTimeBy(80)
        // The rail moves first, then the info column, then the music card: 30 ms apart.
        val r = rail()[1]
        val (_, info, _, music) = regions().toList()
        assertTrue("rail $r > info $info > music $music", r > info && info >= music)
        settle()
        assertTrue(rail().contentEquals(floatArrayOf(1f, 1f)))
        assertTrue(regions().contentEquals(floatArrayOf(1f, 1f, 1f, 1f)))
    }

    @Test
    fun noBootSettleWhileMoving() {
        show(Page.HOME, moving = true, boot = true)
        assertTrue(settleProbe(page = false)().contentEquals(floatArrayOf(1f, 1f)))
        assertTrue(probe(BootRegionsProbe)().contentEquals(floatArrayOf(1f, 1f, 1f, 1f)))
    }

    @Test
    fun theBootGateClaimsOncePerBoot() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(PrefsBootGate { "boot-a" }.claim(app))
        val sameProcess = PrefsBootGate { "boot-a" }
        assertTrue(sameProcess.claim(app).not())
        // A new process later in the same boot: already claimed.
        assertFalse(PrefsBootGate { "boot-a" }.claim(app))
        // The next boot.
        val next = PrefsBootGate { "boot-b" }
        assertTrue(next.claim(app))
        assertFalse(next.claim(app))
    }

    // ---- App launch ----

    @Test
    fun theLaunchZoomsUpFromTheTileRect() {
        val view = View(RuntimeEnvironment.getApplication())
        val b = scaleUpOptions(view, Rect(448f, 24f, 864f, 348f))
        assertEquals(ANIM_SCALE_UP, b.getInt("android:activity.animType"))
        assertEquals(448, b.getInt("android:activity.animStartX"))
        assertEquals(24, b.getInt("android:activity.animStartY"))
        assertEquals(416, b.getInt("android:activity.animWidth"))
        assertEquals(324, b.getInt("android:activity.animHeight"))
    }

    @Test
    fun tappingALaunchTileStartsItWithItsOwnBounds() {
        var options: Bundle? = null
        var plain = 0
        val tiles: List<AppTile> = listOf(
            launchTile("Maps", null, fullScreen = true) { options = it },
            AppTile("Radio", null, fullScreen = false) { plain++ },
        )
        compose.setContent {
            CompositionLocalProvider(LocalAnimate provides false) {
                Box { AppsPage(tiles, moving = false) }
            }
        }
        compose.onNodeWithText("Maps").performClick()
        compose.waitForIdle()
        val b = assertNotNullBundle(options)
        val tile = tileBounds("Maps")
        assertEquals(Math.round(tile.left), b.getInt("android:activity.animStartX"))
        assertEquals(Math.round(tile.top), b.getInt("android:activity.animStartY"))
        assertEquals(Math.round(tile.width), b.getInt("android:activity.animWidth"))
        assertEquals(Math.round(tile.height), b.getInt("android:activity.animHeight"))
        // Tiles that don't start an activity just run their action.
        compose.onNodeWithText("Radio").performClick()
        compose.waitForIdle()
        assertEquals(1, plain)
    }

    private fun assertNotNullBundle(b: Bundle?): Bundle {
        assertNotNull("the launch got ActivityOptions", b)
        return b!!
    }

    /** No frame-to-frame change of speed bigger than [maxChange] px per frame: no jump, and no frame of standstill. */
    private fun assertNoJerk(values: List<Float>, maxChange: Float) {
        val steps = values.zipWithNext { a, b -> b - a }
        steps.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("speed $a -> $b at frame $i in $values", abs(b - a) <= maxChange) }
    }

    /** No frame-to-frame jump bigger than [maxStep]. */
    private fun assertSmooth(values: List<Float>, maxStep: Float) {
        values.zipWithNext().forEachIndexed { i, (a, b) -> assertTrue("jump of ${b - a} at frame $i in $values", abs(b - a) <= maxStep) }
    }

    private companion object {
        val PARKED = DrivingState(speedKmh = 0, moving = false, night = false, speedSource = SpeedSource.CAN)
        val MOVING = DrivingState(speedKmh = 48, moving = true, night = false, speedSource = SpeedSource.CAN)
        const val WALL_MS = 1_795_194_300_000L - 4_980_000L

        /** ActivityOptions.ANIM_SCALE_UP (hidden). */
        const val ANIM_SCALE_UP = 2
    }
}
