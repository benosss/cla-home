package app.clahome.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {

    @Test
    fun positionExtrapolatesWhilePlayingAndClampsToDuration() {
        val m = Samples.media.copy(positionMs = 10_000, positionUpdatedAtMs = 1_000, durationMs = 20_000)
        assertEquals(15_000, m.positionAt(6_000))
        assertEquals(20_000, m.positionAt(60_000))
        assertEquals(10_000, m.copy(isPlaying = false).positionAt(60_000))
    }

    @Test
    fun handoffNoticeIsTimeBound() {
        val m = Samples.media.copy(handoffNoticeUntilMs = 5_000)
        assertTrue(m.showsHandoffNotice(4_999))
        assertFalse(m.showsHandoffNotice(5_000))
    }

    @Test
    fun inputNamesMapFromTheStockLog() {
        assertEquals(InputKey.TURN_LEFT, InputKey.fromLogName("TURN_LEFT"))
        assertEquals(InputKey.OTHER, InputKey.fromLogName("K_NAV"))
        assertEquals(InputKey.OTHER, InputKey.fromLogName("OTHER"))
        assertEquals(ButtonState.UP, ButtonState.fromLogName("BTN_UP"))
        assertEquals(ButtonState.UNKNOWN, ButtonState.fromLogName("??"))
    }

    @Test
    fun railHasTheFiveRailPagesInOrder() {
        assertEquals(listOf(Page.HOME, Page.MEDIA, Page.PHONE, Page.CAR, Page.APPS), Page.rail)
    }

    @Test
    fun onlyTrackActionsAreMediaTransport() {
        val transport = listOf(UiAction.NextTrack, UiAction.PrevTrack, UiAction.PlayPause)
        assertTrue(transport.all { it.isMediaTransport })
        assertFalse(UiAction.Activate.isMediaTransport)
    }
}
