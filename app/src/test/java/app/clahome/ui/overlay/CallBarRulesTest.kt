package app.clahome.ui.overlay

import app.clahome.core.CallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When our call bar covers the stock call window (owner request 2026-11-24). */
class CallBarRulesTest {

    private val ringing = CallState.Ringing("Alex Morgan", "+44 7700 900123")

    @Test
    fun everyCallStateButIdleShowsTheBar() {
        assertTrue(CallBarRules.shown(ringing, reverse = false, standby = false, stockInFront = false))
        assertTrue(CallBarRules.shown(CallState.Dialing(null, "+44 7700 900123"), reverse = false, standby = false, stockInFront = false))
        assertTrue(CallBarRules.shown(CallState.Active("Alex Morgan", null, sinceMs = 0), reverse = false, standby = false, stockInFront = false))
        assertFalse(CallBarRules.shown(CallState.Idle, reverse = false, standby = false, stockInFront = false))
    }

    @Test
    fun reverseStandbyAndTheStockPhoneScreenHideIt() {
        assertFalse(CallBarRules.shown(ringing, reverse = true, standby = false, stockInFront = false))
        assertFalse(CallBarRules.shown(ringing, reverse = false, standby = true, stockInFront = false))
        assertFalse(CallBarRules.shown(ringing, reverse = false, standby = false, stockInFront = true))
    }

    @Test
    fun theBarCoversTheStockWindowWithRoomForItsRoundedCorners() {
        // The stock window: 1050 x 150 px, top centre, 30 px down (FloatSystemCallDialog at DPIMultiple 1.5).
        assertEquals(435, CallBarGeometry.STOCK_X)
        assertTrue(CallBarGeometry.X <= CallBarGeometry.STOCK_X && CallBarGeometry.Y <= CallBarGeometry.STOCK_TOP)
        assertTrue(CallBarGeometry.X + CallBarGeometry.W >= CallBarGeometry.STOCK_X + CallBarGeometry.STOCK_W)
        assertTrue(CallBarGeometry.Y + CallBarGeometry.H >= CallBarGeometry.STOCK_TOP + CallBarGeometry.STOCK_H)
        // The stock window's corner lies inside our rounded corner's arc.
        val r = CallBarGeometry.RADIUS.toDouble()
        val m = CallBarGeometry.MARGIN.toDouble()
        assertTrue(Math.hypot(r - m, r - m) <= r)
    }
}
