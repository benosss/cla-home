package app.clahome.car

import app.clahome.core.ButtonState
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.Page
import app.clahome.core.UiAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InputMapperTest {

    private val home = InputContext(page = Page.HOME, callActive = false, homeVisible = true)
    private val media = home.copy(page = Page.MEDIA)

    private fun ev(key: InputKey, state: ButtonState, at: Long = 0) = InputEvent(key, state, at)

    @Test
    fun knobTurnSkipsTracksOnHomeAtMostTwicePerSecond() {
        val m = InputMapper()
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 0), home))
        assertNull(m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 90), home))
        assertNull(m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 499), home))
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 500), home))
        assertEquals(UiAction.PrevTrack, m.map(ev(InputKey.TURN_LEFT, ButtonState.DOWN, 1_000), home))
    }

    @Test
    fun fastSpinFromTheCarSkipsOnlyTwice() {
        // 17:06:18.002 - 17:06:18.785: eight detents ~80-180 ms apart (knob-session.log).
        val m = InputMapper()
        val times = listOf(2L, 101, 180, 261, 381, 483, 600, 785)
        val actions = times.mapNotNull { m.map(ev(InputKey.TURN_LEFT, ButtonState.DOWN, it), home) }
        assertEquals(listOf(UiAction.PrevTrack, UiAction.PrevTrack), actions)
    }

    @Test
    fun knobTurnMovesFocusOnOtherPagesWithoutThrottle() {
        val m = InputMapper()
        assertEquals(UiAction.FocusNext, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 0), media))
        assertEquals(UiAction.FocusNext, m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN, 50), media))
        assertEquals(UiAction.FocusPrev, m.map(ev(InputKey.TURN_LEFT, ButtonState.DOWN, 100), media))
    }

    @Test
    fun answerAndHangUpAreTrackKeysOnlyWithoutACall() {
        val m = InputMapper()
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.PICK_UP, ButtonState.UP), home))
        assertEquals(UiAction.PrevTrack, m.map(ev(InputKey.HANG_UP, ButtonState.UP), home))
        val inCall = home.copy(callActive = true)
        assertNull(m.map(ev(InputKey.PICK_UP, ButtonState.UP), inCall))
        assertNull(m.map(ev(InputKey.HANG_UP, ButtonState.UP), inCall))
        // App-wide: also while Home is hidden (e.g. Waze full screen).
        val hidden = home.copy(homeVisible = false)
        assertEquals(UiAction.NextTrack, m.map(ev(InputKey.PICK_UP, ButtonState.UP), hidden))
        assertNull(m.map(ev(InputKey.PICK_UP, ButtonState.LONG_PRESS), home))
    }

    @Test
    fun pressSlideAndButtons() {
        val m = InputMapper()
        assertEquals(UiAction.PlayPause, m.map(ev(InputKey.PRESS, ButtonState.UP), home))
        assertEquals(UiAction.Activate, m.map(ev(InputKey.PRESS, ButtonState.UP), media))
        assertNull(m.map(ev(InputKey.PRESS, ButtonState.DOWN), home))
        assertEquals(UiAction.RailPrev, m.map(ev(InputKey.LEFT, ButtonState.UP), home))
        assertEquals(UiAction.RailNext, m.map(ev(InputKey.RIGHT, ButtonState.UP), media))
        assertNull(m.map(ev(InputKey.UP, ButtonState.UP), home))
        assertEquals(UiAction.ScrollUp, m.map(ev(InputKey.UP, ButtonState.UP), media))
        assertEquals(UiAction.ScrollDown, m.map(ev(InputKey.DOWN, ButtonState.UP), media))
        assertEquals(UiAction.Back, m.map(ev(InputKey.BACK, ButtonState.UP), media))
        assertEquals(UiAction.Home, m.map(ev(InputKey.HOME, ButtonState.UP), media))
        assertNull(m.map(ev(InputKey.VOL_ADD, ButtonState.UP), home))
        assertNull(m.map(ev(InputKey.SPEECH, ButtonState.UP), home))
    }

    @Test
    fun knobDoesNothingWhileHomeIsHidden() {
        val m = InputMapper()
        val hidden = home.copy(homeVisible = false)
        assertNull(m.map(ev(InputKey.TURN_RIGHT, ButtonState.DOWN), hidden))
        assertNull(m.map(ev(InputKey.PRESS, ButtonState.UP), hidden))
        assertNull(m.map(ev(InputKey.BACK, ButtonState.UP), hidden))
    }
}
