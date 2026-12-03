package app.clahome.car

import app.clahome.core.ButtonState
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.Page
import app.clahome.core.UiAction
import app.clahome.core.knobPressPlaysMusic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** REQUIREMENTS F4, owner decision 2026-11-21: one test per row of the knob/wheel table. */
class InputMapperTest {

    private val home = InputContext(page = Page.HOME, callActive = false, homeVisible = true)
    private val media = home.copy(page = Page.MEDIA)
    private val pages = Page.entries.map { home.copy(page = it) }

    private fun ev(key: InputKey, state: ButtonState, at: Long = 0) = InputEvent(key, state, at)

    @Test
    fun turnIsATabOrFocusStepOnEveryPageWithoutThrottle() {
        // Turn: clockwise = next tab down the rail (or next item inside a page: the UI decides), one per detent.
        val m = InputMapper()
        for (ctx in pages) {
            assertEquals(UiAction.FocusNext, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 0), ctx))
            assertEquals(UiAction.FocusNext, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 20), ctx))
            assertEquals(UiAction.FocusPrev, m.map(ev(InputKey.TURN_LEFT, ButtonState.DOWN, 40), ctx))
        }
        // Turns are logged as BTN_DOWN only; anything else is not a detent.
        assertNull(m.map(ev(InputKey.TURN_RIGHT, ButtonState.UP), home))
    }

    @Test
    fun fastSpinFromTheCarGivesOneStepPerDetent() {
        // 17:06:18.002 - 17:06:18.785: eight detents ~80-180 ms apart (knob-session.log). The UI coalesces the tabs.
        val m = InputMapper()
        val times = listOf(2L, 101, 180, 261, 381, 483, 600, 785)
        val actions = times.mapNotNull { m.map(ev(InputKey.TURN_LEFT, ButtonState.DOWN, it), home) }
        assertEquals(List(8) { UiAction.FocusPrev }, actions)
    }

    @Test
    fun slideUpAndDownAreTabOrRowStepsOnEveryPage() {
        val m = InputMapper()
        for (ctx in pages) {
            assertEquals(UiAction.ScrollUp, m.map(ev(InputKey.UP, ButtonState.UP), ctx))
            assertEquals(UiAction.ScrollDown, m.map(ev(InputKey.DOWN, ButtonState.UP), ctx))
        }
        assertNull(m.map(ev(InputKey.DOWN, ButtonState.DOWN), home)) // once, on release
    }

    @Test
    fun slideLeftAndRightSkipTracksOnEveryPageAtMostTwicePerSecond() {
        val m = InputMapper()
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.RIGHT, ButtonState.UP, 0), home))
        assertNull(m.map(ev(InputKey.RIGHT, ButtonState.UP, 90), media))
        assertNull(m.map(ev(InputKey.LEFT, ButtonState.UP, 499), home))
        assertEquals(UiAction.PrevTrack, m.map(ev(InputKey.LEFT, ButtonState.UP, 500), home.copy(page = Page.APPS)))
        var t = 1_000L
        for (ctx in pages) {
            assertEquals(UiAction.NextTrack, m.map(ev(InputKey.RIGHT, ButtonState.UP, t), ctx))
            assertEquals(UiAction.PrevTrack, m.map(ev(InputKey.LEFT, ButtonState.UP, t + 500), ctx))
            t += 1_000
        }
    }

    @Test
    fun slidesDontSkipTracksDuringACall() {
        val m = InputMapper()
        val inCall = home.copy(callActive = true)
        assertNull(m.map(ev(InputKey.RIGHT, ButtonState.UP), inCall))
        assertNull(m.map(ev(InputKey.LEFT, ButtonState.UP), inCall.copy(page = Page.CAR)))
        // A suppressed slide doesn't use up the throttle.
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.RIGHT, ButtonState.UP, 10), home))
    }

    @Test
    fun thePushIsAlwaysActivateAndTheUiDecidesWhatItDoes() {
        // The UI plays/pauses on Home and Media (handleKnob), after committing a fast knob spin: deciding it here, from
        // the page a spin is only passing through, would toggle the music instead of entering the spin's page.
        val m = InputMapper()
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS, ButtonState.UP), home))
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS, ButtonState.UP), media))
        for (p in listOf(Page.PHONE, Page.CAR, Page.APPS, Page.SETTINGS, Page.SPOTIFY_SIGN_IN)) {
            assertEquals(p.name, UiAction.Activate, m.map(ev(InputKey.PRESS, ButtonState.UP), home.copy(page = p)))
        }
        assertNull(m.map(ev(InputKey.PRESS, ButtonState.DOWN), home))
        assertTrue(knobPressPlaysMusic(Page.HOME))
        assertFalse("the push enters the Media page (owner 2026-11-24)", knobPressPlaysMusic(Page.MEDIA))
        assertFalse(knobPressPlaysMusic(Page.SETTINGS))
    }

    @Test
    fun theCallCardTakesThePushOnHomeAndMedia() {
        val m = InputMapper()
        val card = home.copy(callActive = true, callCardShown = true)
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS, ButtonState.UP), card))
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS, ButtonState.UP), card.copy(page = Page.MEDIA)))
        assertEquals(UiAction.FocusNext, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN), card))
    }

    @Test
    fun backAndStar() {
        val m = InputMapper()
        for (ctx in pages) {
            assertEquals(UiAction.Back, m.map(ev(InputKey.BACK, ButtonState.UP), ctx))
            assertEquals(UiAction.Home, m.map(ev(InputKey.HOME, ButtonState.UP), ctx))
        }
    }

    @Test
    fun answerAndHangUpAreTrackKeysOnlyWithoutACall() {
        val m = InputMapper()
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.PICK_UP, ButtonState.UP), home))
        assertEquals(UiAction.PrevTrack, m.map(ev(InputKey.HANG_UP, ButtonState.UP), home))
        // Not throttled (one press each).
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.PICK_UP, ButtonState.UP), home.copy(page = Page.CAR)))
        val inCall = home.copy(callActive = true)
        assertNull(m.map(ev(InputKey.PICK_UP, ButtonState.UP), inCall))
        assertNull(m.map(ev(InputKey.HANG_UP, ButtonState.UP), inCall))
        // App-wide: also while Home is hidden (e.g. Waze full screen).
        val hidden = home.copy(homeVisible = false)
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.PICK_UP, ButtonState.UP), hidden))
        assertNull(m.map(ev(InputKey.PICK_UP, ButtonState.LONG_PRESS), home))
    }

    @Test
    fun volumeMuteAndSpeechStayStock() {
        val m = InputMapper()
        for (k in listOf(InputKey.VOL_ADD, InputKey.VOL_DES, InputKey.MUTE, InputKey.SPEECH, InputKey.OTHER)) {
            assertNull(m.map(ev(k, ButtonState.UP), home))
            assertNull(m.map(ev(k, ButtonState.DOWN), home))
        }
    }

    @Test
    fun knobDoesNothingWhileHomeIsHidden() {
        val m = InputMapper()
        val hidden = home.copy(homeVisible = false)
        for (k in listOf(InputKey.PRESS, InputKey.LEFT, InputKey.RIGHT, InputKey.UP, InputKey.DOWN, InputKey.BACK, InputKey.HOME)) {
            assertNull(k.name, m.map(ev(k, ButtonState.UP), hidden))
        }
        assertNull(m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN), hidden))
    }
}
