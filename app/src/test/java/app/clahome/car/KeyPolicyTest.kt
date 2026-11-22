package app.clahome.car

import app.clahome.core.ButtonState
import app.clahome.core.CallState
import app.clahome.core.InputContext
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.Page
import app.clahome.core.UiAction
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyPolicyTest {

    private val home = KeyContext(InputContext(page = Page.HOME, callActive = false, homeVisible = true))
    private val carPage = home.copy(input = home.input.copy(page = Page.CAR))
    private fun up(k: InputKey, at: Long = 0) = InputEvent(k, ButtonState.UP, at)
    private fun down(k: InputKey, at: Long = 0) = InputEvent(k, ButtonState.DOWN, at)

    @Test
    fun normalKeysGoThroughTheMapper() {
        val p = KeyPolicy()
        assertEquals(KeyOutcome(UiAction.FocusNext), p.handle(down(InputKey.TURN_RIGHT), home))
        assertEquals(KeyOutcome(UiAction.ScrollDown), p.handle(up(InputKey.DOWN), home))
        assertEquals(KeyOutcome(UiAction.Activate), p.handle(up(InputKey.PRESS), home)) // the UI plays/pauses (handleKnob)
        assertEquals(KeyOutcome(UiAction.Activate), p.handle(up(InputKey.PRESS), carPage))
        assertEquals(KeyOutcome(UiAction.NextTrack), p.handle(up(InputKey.RIGHT), carPage))
        assertEquals(KeyOutcome(UiAction.NextTrack), p.handle(up(InputKey.PICK_UP, at = 1_000), carPage))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.SPEECH), home)) // unused (owner decision)
        assertEquals(KeyOutcome(), p.handle(up(InputKey.VOL_ADD), home)) // stock volume; overlay only
    }

    @Test
    fun answerAndHangUpBelongToTheStockLauncherDuringACall() {
        val p = KeyPolicy()
        val ringing = home.copy(call = CallState.Ringing("Alex", "0123"), input = home.input.copy(callActive = true))
        // Android visible: the stock launcher answers / hangs up itself; we do nothing (no double handling).
        assertEquals(KeyOutcome(), p.handle(up(InputKey.PICK_UP), ringing))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.HANG_UP), ringing))
        // Nor do the knob slides skip the music under the call.
        assertEquals(KeyOutcome(), p.handle(up(InputKey.RIGHT), ringing))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.LEFT), ringing))
    }

    @Test
    fun inReverseTheWheelStillAnswersAndHangsUp() {
        val p = KeyPolicy()
        val ringing = home.copy(
            call = CallState.Ringing(null, "0123"),
            input = home.input.copy(callActive = true),
            androidCovered = true,
            reverseGear = true,
        )
        // The stock handleKey drops every key while reversing, so we answer through its BT service.
        assertEquals(KeyOutcome(effect = KeyEffect.ANSWER_CALL), p.handle(up(InputKey.PICK_UP), ringing))
        assertEquals(KeyOutcome(effect = KeyEffect.HANG_UP_CALL), p.handle(up(InputKey.HANG_UP), ringing))
        val talking = ringing.copy(call = CallState.Active(null, "0123", sinceMs = 0))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.PICK_UP), talking)) // already answered
        assertEquals(KeyOutcome(effect = KeyEffect.HANG_UP_CALL), p.handle(up(InputKey.HANG_UP), talking))
        // Same on the original Audio 20 screen.
        val original = talking.copy(reverseGear = false)
        assertEquals(KeyOutcome(effect = KeyEffect.HANG_UP_CALL), p.handle(up(InputKey.HANG_UP), original))
    }

    @Test
    fun underAHardwareLayerThePageStaysPutButTheWheelTrackKeysWork() {
        val p = KeyPolicy()
        val reversing = carPage.copy(androidCovered = true, reverseGear = true)
        assertEquals(KeyOutcome(), p.handle(up(InputKey.BACK), reversing))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.HOME), reversing))
        assertEquals(KeyOutcome(), p.handle(down(InputKey.TURN_LEFT), reversing))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.UP), reversing))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.PRESS), reversing))
        assertEquals(KeyOutcome(UiAction.NextTrack), p.handle(up(InputKey.PICK_UP), reversing))
        assertEquals(KeyOutcome(UiAction.PrevTrack), p.handle(up(InputKey.HANG_UP), reversing))
        // On the original screen the knob drives the Mercedes menus: its slides and push don't also skip or pause our
        // music (and nothing moves under the layer).
        val original = home.copy(androidCovered = true)
        assertEquals(KeyOutcome(), p.handle(up(InputKey.RIGHT, at = 5_000), original))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.LEFT, at = 6_000), original))
        assertEquals(KeyOutcome(), p.handle(up(InputKey.PRESS), original))
        assertEquals(KeyOutcome(UiAction.NextTrack), p.handle(up(InputKey.PICK_UP), original))
    }

    @Test
    fun knobBackOrStarClosesA360ViewWeOpened() {
        val p = KeyPolicy()
        val camera = carPage.copy(cameraViewOpen = true)
        assertEquals(KeyOutcome(effect = KeyEffect.CLOSE_CAMERA), p.handle(up(InputKey.BACK), camera))
        assertEquals(KeyOutcome(effect = KeyEffect.CLOSE_CAMERA), p.handle(up(InputKey.HOME), camera))
        // Other knob keys don't move the hidden page.
        assertEquals(KeyOutcome(), p.handle(up(InputKey.LEFT), camera))
        // Never in reverse gear: that is the real reverse camera.
        val reverse = camera.copy(reverseGear = true, androidCovered = true)
        assertEquals(KeyOutcome(), p.handle(up(InputKey.BACK), reverse))
    }

    @Test
    fun anyKeyWakesAScreenWeSwitchedOff() {
        val p = KeyPolicy()
        val off = home.copy(screenOff = true)
        assertEquals(KeyOutcome(effect = KeyEffect.WAKE_SCREEN), p.handle(down(InputKey.TURN_RIGHT), off))
        assertEquals(KeyOutcome(effect = KeyEffect.WAKE_SCREEN), p.handle(up(InputKey.PICK_UP), off))
        assertEquals(KeyOutcome(effect = KeyEffect.WAKE_SCREEN), p.handle(down(InputKey.VOL_ADD), off))
        assertEquals(KeyOutcome(), p.handle(InputEvent(InputKey.PRESS, ButtonState.LONG_PRESS, 0), off))
    }

    @Test
    fun knobStarBringsUsBackFromAStockScreen() {
        val p = KeyPolicy()
        val stockInFront = home.copy(input = home.input.copy(homeVisible = false))
        assertEquals(KeyOutcome(effect = KeyEffect.SHOW_OUR_HOME), p.handle(up(InputKey.HOME), stockInFront))
        // Other knob keys belong to whatever is in front (the stock launcher injected them there).
        assertEquals(KeyOutcome(), p.handle(up(InputKey.BACK), stockInFront))
        assertEquals(KeyOutcome(), p.handle(down(InputKey.TURN_RIGHT), stockInFront))
        // The wheel's track keys still work app-wide.
        assertEquals(KeyOutcome(UiAction.PrevTrack), p.handle(up(InputKey.HANG_UP), stockInFront))
    }
}
