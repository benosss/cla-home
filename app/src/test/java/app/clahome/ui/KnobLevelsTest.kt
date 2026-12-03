package app.clahome.ui

import androidx.compose.runtime.snapshots.Snapshot
import app.clahome.core.CallState
import app.clahome.core.OverlayEvent
import app.clahome.core.Page
import app.clahome.core.Samples
import app.clahome.core.UiAction
import app.clahome.core.WarningKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The knob's tab level and page level (REQUIREMENTS F4, owner decision 2026-11-21), on [handleKnob] directly:
 * rail steps, entering a page, moving and activating inside it, Back, overlays, and fast-spin coalescing.
 */
@RunWith(RobolectricTestRunner::class)
class KnobLevelsTest {

    /**
     * KnobFocus is snapshot state, written here outside any composition. Each test runs inside its own mutable snapshot
     * that is never applied, so none of those writes reach the global snapshot: otherwise they leave this Robolectric
     * sandbox with pending global changes, and every later Compose test in it fails with AppNotIdleException.
     */
    @get:Rule
    val isolateSnapshotWrites = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val snapshot = Snapshot.takeMutableSnapshot()
                try {
                    snapshot.enter { base.evaluate() }
                } finally {
                    snapshot.dispose()
                }
            }
        }
    }

    private lateinit var fake: FakeServices
    private lateinit var tabs: KnobTabs
    private lateinit var focus: KnobFocus
    private lateinit var overlayFocus: KnobFocus
    private var overlay: OverlayEvent? = null
    private var now = 0L
    private var activated = mutableListOf<Int>()

    @Before
    fun setUp() {
        fake = FakeServices(RuntimeEnvironment.getApplication())
        tabs = KnobTabs()
        focus = KnobFocus()
        overlayFocus = KnobFocus()
    }

    private fun page() = fake.navigator.page.value

    /** Goes to [p] with a fresh focus, like the UI (a new page always starts at tab level), with [count] items. */
    private fun open(p: Page, count: Int = 3, columns: Int = 1) {
        fake.navigator.navigate(p)
        focus = KnobFocus()
        focus.bind(count, columns) { activated += it }
    }

    /** One knob action [gapMs] after the previous one (deliberate by default); true = a fast spin is pending. */
    private fun knob(action: UiAction, gapMs: Long = 1_000): Boolean {
        now += gapMs
        val before = page()
        val pending = handleKnob(action, fake, focus, overlayFocus, overlay, tabs, now)
        // The UI gives every page a new focus (entering at once after a push that committed a spin): so does this test.
        if (page() != before) {
            focus = KnobFocus().also {
                if (tabs.takeEnter(page())) it.enterOnBind()
                it.bind(3) { i -> activated += i }
            }
        }
        return pending
    }

    @Test
    fun theTurnWalksTheRailOneTabPerDetentWithoutWrapping() {
        open(Page.HOME)
        val order = listOf(Page.MEDIA, Page.CAR, Page.APPS, Page.APPS)
        for (expected in order) {
            assertFalse(knob(UiAction.FocusNext))
            assertEquals(expected, page())
        }
        repeat(6) { knob(UiAction.FocusPrev) }
        assertEquals(Page.HOME, page())
    }

    @Test
    fun slideUpAndDownAreTabStepsToo() {
        open(Page.HOME)
        knob(UiAction.ScrollDown)
        knob(UiAction.ScrollDown)
        assertEquals(Page.CAR, page())
        knob(UiAction.ScrollUp)
        assertEquals(Page.MEDIA, page())
    }

    @Test
    fun offTheRailSettingsCountsAsAppsAndDoesntJumpBackToIt() {
        open(Page.SETTINGS)
        knob(UiAction.FocusNext) // the end of the rail: stays on Settings
        assertEquals(Page.SETTINGS, page())
        knob(UiAction.FocusPrev)
        assertEquals(Page.CAR, page())
    }

    @Test
    fun aPushEntersPhoneCarAppsAndSettingsAndTheTurnThenMovesTheRing() {
        for (p in listOf(Page.PHONE, Page.CAR, Page.APPS, Page.SETTINGS, Page.SPOTIFY_SIGN_IN)) {
            open(p)
            activated.clear()
            knob(UiAction.Activate)
            assertTrue(p.name, focus.inPage)
            assertEquals(0, focus.index) // the ring on the first item
            assertTrue(activated.isEmpty()) // entering opens nothing
            knob(UiAction.FocusNext)
            knob(UiAction.ScrollDown) // a list: one row = one item
            assertEquals(2, focus.index)
            knob(UiAction.FocusPrev)
            knob(UiAction.ScrollUp)
            assertEquals(0, focus.index)
            assertEquals(p, page()) // still on the page
            knob(UiAction.FocusNext)
            knob(UiAction.Activate)
            assertEquals(listOf(1), activated)
        }
    }

    @Test
    fun onTheAppsGridUpAndDownMoveByRows() {
        open(Page.APPS, count = 9, columns = 4)
        knob(UiAction.Activate)
        knob(UiAction.ScrollDown)
        assertEquals(4, focus.index)
        knob(UiAction.ScrollDown)
        assertEquals(8, focus.index)
        knob(UiAction.ScrollUp)
        assertEquals(4, focus.index)
    }

    @Test
    fun backLeavesThePageLevelThenGoesUpAPage() {
        open(Page.SETTINGS)
        knob(UiAction.Activate)
        knob(UiAction.FocusNext)
        knob(UiAction.Back)
        assertFalse(focus.inPage) // the ring is gone
        assertEquals(Page.SETTINGS, page())
        knob(UiAction.Back) // tab level: today's Back
        assertEquals(Page.APPS, page())
        knob(UiAction.FocusPrev) // and the turn switches tabs again
        assertEquals(Page.CAR, page())
    }

    @Test
    fun theMediaPushEntersThePageAndTheTurnMovesInsideIt() {
        open(Page.MEDIA)
        fake.mediaCommands.clear()
        knob(UiAction.Activate)
        assertTrue("the push entered the Media page (owner 2026-11-24)", focus.inPage)
        assertEquals(0, focus.index)
        knob(UiAction.FocusNext)
        assertEquals(Page.MEDIA, page())
        assertEquals(1, focus.index)
        knob(UiAction.Activate)
        assertEquals(listOf(1), activated)
        assertTrue(fake.mediaCommands.isEmpty())
        knob(UiAction.Back)
        assertFalse(focus.inPage)
        knob(UiAction.FocusNext)
        assertEquals("back at tab level the turn walks the rail again", Page.CAR, page())
    }

    @Test
    fun homeHasNoPageLevelAndThePushPlaysOrPauses() {
        for (p in listOf(Page.HOME)) {
            open(p)
            fake.mediaCommands.clear()
            knob(UiAction.Activate) // the mapper sends every push as Activate; here it plays/pauses
            assertFalse(focus.inPage)
            assertTrue(activated.isEmpty())
            assertEquals(listOf("playPause"), fake.mediaCommands)
            knob(UiAction.NextTrack) // transport keys are AppGraph's
            assertEquals(listOf("playPause"), fake.mediaCommands)
            assertEquals(p, page())
        }
    }

    @Test
    fun aPushDuringASpinEntersTheSpinsPageAndNeverTogglesTheMusic() {
        open(Page.HOME)
        fake.mediaCommands.clear()
        knob(UiAction.FocusNext) // Media shows
        assertTrue(knob(UiAction.FocusNext, gapMs = 120)) // Car pending: the page is still Media
        assertEquals(Page.CAR, tabs.pending)
        knob(UiAction.Activate, gapMs = 80) // pushed before the spin was shown
        assertEquals(Page.CAR, page())
        assertTrue("the push entered Car", focus.inPage)
        assertEquals(0, focus.index)
        assertTrue("Media's push would have toggled the music", fake.mediaCommands.isEmpty())
        assertNull(tabs.pending)
        assertNull(tabs.flush(page())) // nothing left for the spin's end
    }

    @Test
    fun aPushDuringASpinThatEndsOnMediaEntersIt() {
        open(Page.APPS)
        fake.mediaCommands.clear()
        knob(UiAction.FocusPrev) // Car shows
        assertTrue(knob(UiAction.FocusPrev, gapMs = 100)) // Media pending
        knob(UiAction.Activate, gapMs = 50)
        assertEquals(Page.MEDIA, page())
        assertTrue(focus.inPage)
        assertTrue(fake.mediaCommands.isEmpty())
    }

    @Test
    fun backDuringASpinDropsItAndActsOnThePageOnScreen() {
        open(Page.HOME)
        knob(UiAction.FocusNext) // Media shows
        assertTrue(knob(UiAction.FocusNext, gapMs = 100)) // Phone pending
        knob(UiAction.Back, gapMs = 50)
        assertEquals(Page.HOME, page()) // up from Media
        assertNull(tabs.pending)
        assertNull(tabs.flush(page()))
    }

    @Test
    fun starGoesHomeFromThePageLevel() {
        open(Page.CAR)
        knob(UiAction.Activate)
        knob(UiAction.Home)
        assertEquals(Page.HOME, page())
        assertFalse(focus.inPage)
    }

    @Test
    fun aClearedRingIsTabLevel() {
        // A touch and the idle timeout clear the ring: the knob is back at tab level.
        open(Page.APPS)
        knob(UiAction.Activate)
        focus.clear()
        knob(UiAction.FocusPrev)
        assertEquals(Page.CAR, page())
    }

    @Test
    fun theCallCardTakesTheKnobOnEveryPage() {
        overlay = OverlayEvent.Call(Samples.incomingCall)
        overlayFocus.bind(2) { activated += 10 + it } // Decline, Answer
        for (p in listOf(Page.HOME, Page.MEDIA, Page.CAR, Page.APPS)) {
            open(p)
            activated.clear()
            knob(UiAction.FocusNext)
            knob(UiAction.ScrollDown)
            assertEquals(p, page()) // no tab change under the card
            assertFalse(focus.inPage)
            knob(UiAction.Activate)
            assertEquals(listOf(11), activated) // Answer
            knob(UiAction.Back) // not dismissible: today's Back (up a page)
        }
    }

    @Test
    fun aWarningTakesTheKnobOffHomeAndMediaAndBackDismissesIt() {
        val warning = OverlayEvent.Warning("lights", WarningKind.LIGHTS_ON_PARKED, "Lights are on")
        fake.overlays.post(warning)
        overlay = warning
        overlayFocus.bind(1) { activated += 10 }
        assertTrue(overlayTakesKnob(warning, Page.CAR))
        assertFalse(overlayTakesKnob(warning, Page.HOME))
        assertFalse(overlayTakesKnob(warning, Page.MEDIA))
        assertFalse(overlayTakesKnob(OverlayEvent.Call(CallState.Active("A", null, 0)), Page.CAR)) // no buttons
        assertTrue(overlayTakesKnob(OverlayEvent.Call(Samples.incomingCall), Page.HOME))

        open(Page.HOME)
        knob(UiAction.FocusNext)
        assertEquals(Page.MEDIA, page())
        open(Page.CAR)
        knob(UiAction.FocusNext)
        assertEquals(Page.CAR, page())
        knob(UiAction.Activate)
        assertEquals(listOf(10), activated)
        knob(UiAction.Back)
        assertNull(fake.overlays.visible.value)
        assertEquals(Page.CAR, page())
    }

    @Test
    fun aFastSpinLandsOnTheRightTabWithoutShowingTheOnesBetween() {
        open(Page.HOME)
        val shown = mutableListOf<Page>()
        // Three detents 60 ms apart: the first shows at once, the rest are coalesced.
        assertFalse(knob(UiAction.FocusNext, gapMs = 1_000))
        shown += page()
        assertTrue(knob(UiAction.FocusNext, gapMs = 60))
        assertTrue(knob(UiAction.FocusNext, gapMs = 60))
        assertEquals(Page.MEDIA, page()) // Car never shows
        now += tabs.windowMs
        tabs.flush(page())?.let(fake.navigator::navigate)
        assertEquals(Page.APPS, page()) // Home + 3 detents
        assertEquals(listOf(Page.MEDIA), shown)
    }

    @Test
    fun aFastSpinPastTheEndIsClamped() {
        open(Page.MEDIA)
        knob(UiAction.FocusNext)
        repeat(7) { knob(UiAction.FocusNext, gapMs = 40) }
        assertEquals(Page.CAR, page())
        assertEquals(Page.APPS, tabs.flush(page()))
        open(Page.APPS)
        knob(UiAction.FocusPrev)
        repeat(9) { knob(UiAction.FocusPrev, gapMs = 40) }
        assertEquals(Page.HOME, tabs.flush(page()) ?: page())
    }
}

/** [KnobTabs] on its own: pure timing and clamping. */
class KnobTabsTest {

    @Test
    fun deliberateStepsShowAtOnce() {
        val t = KnobTabs(windowMs = 200)
        assertEquals(Page.MEDIA, t.step(Page.HOME, 1, 0))
        assertEquals(Page.CAR, t.step(Page.MEDIA, 1, 200))
        assertEquals(Page.MEDIA, t.step(Page.CAR, -1, 600))
        assertNull(t.flush(Page.MEDIA))
    }

    @Test
    fun aSpinCountsEveryDetentAndShowsOnlyTheLastTab() {
        val t = KnobTabs(windowMs = 200)
        // The car's fast spin: eight detents ~80-180 ms apart (knob-session.log), clockwise from Home.
        val times = listOf(2L, 101, 180, 261, 381, 483, 600, 785)
        var page = Page.HOME
        val shown = mutableListOf<Page>()
        for (at in times) t.step(page, 1, at)?.let { page = it; shown += it }
        assertEquals(listOf(Page.MEDIA), shown)
        assertTrue(t.spinning)
        assertEquals(Page.APPS, t.flush(Page.MEDIA)) // clamped at the end of the rail
        assertNull(t.flush(Page.APPS)) // once
    }

    @Test
    fun theFinalTabEqualsTheDetentCount() {
        for (detents in 1..6) {
            val t = KnobTabs(windowMs = 200)
            var page = Page.HOME
            repeat(detents) { i -> t.step(page, 1, i * 50L)?.let { page = it } }
            t.flush(page)?.let { page = it }
            assertEquals("$detents detents", Page.rail[detents.coerceAtMost(Page.rail.lastIndex)], page)
        }
    }

    @Test
    fun aTouchDuringASpinWins() {
        val t = KnobTabs(windowMs = 200)
        assertEquals(Page.MEDIA, t.step(Page.HOME, 1, 0))
        assertNull(t.step(Page.MEDIA, 1, 50))
        // The driver taps Car on the rail before the spin is shown: the spin's tab is dropped.
        assertNull(t.flush(Page.CAR))
        // And a later step counts from what is on screen.
        assertEquals(Page.APPS, t.step(Page.CAR, 1, 1_000))
    }

    @Test
    fun aStepWithinTheWindowAfterATouchCountsFromTheScreen() {
        val t = KnobTabs(windowMs = 200)
        assertEquals(Page.MEDIA, t.step(Page.HOME, 1, 0))
        assertNull(t.step(Page.MEDIA, 1, 50)) // pending Phone
        // The driver tapped Apps: the spin's Phone is dropped and this step shows at once, from Apps.
        assertEquals(Page.CAR, t.step(Page.APPS, -1, 100))
        assertNull(t.flush(Page.CAR))
    }

    @Test
    fun aSpinThatWasNeverFlushedCountsFromTheScreen() {
        // The spin's flush died with a lifecycle stop: a step a second later counts from the page on screen.
        val t = KnobTabs(windowMs = 200)
        assertEquals(Page.MEDIA, t.step(Page.HOME, 1, 0))
        assertNull(t.step(Page.MEDIA, 1, 100)) // Car pending, never flushed
        assertEquals(Page.CAR, t.step(Page.MEDIA, 1, 1_100))
        assertNull(t.flush(Page.CAR))
    }

    @Test
    fun cancelDropsAPendingSpin() {
        val t = KnobTabs(windowMs = 200)
        assertEquals(Page.MEDIA, t.step(Page.HOME, 1, 0))
        assertNull(t.step(Page.MEDIA, 1, 100))
        assertEquals(Page.CAR, t.pending)
        t.cancel()
        assertNull(t.pending)
        assertNull(t.flush(Page.MEDIA))
        // The next detent, even within the window, counts from the screen and shows at once.
        assertEquals(Page.CAR, t.step(Page.MEDIA, 1, 150))
    }

    @Test
    fun theEndsOfTheRailAreNoOps() {
        val t = KnobTabs(windowMs = 200)
        assertNull(t.step(Page.HOME, -1, 0))
        assertNull(t.step(Page.APPS, 1, 1_000))
        assertNull(t.step(Page.SETTINGS, 1, 2_000))
        assertEquals(Page.CAR, t.step(Page.SETTINGS, -1, 3_000))
        assertNull(t.flush(Page.CAR))
    }
}
