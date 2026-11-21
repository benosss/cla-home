package app.clahome.ui

import androidx.compose.ui.graphics.Color
import app.clahome.core.CallState
import app.clahome.core.OverlayEvent
import app.clahome.core.Radar
import app.clahome.core.SafetyIssue
import app.clahome.ui.overlay.OutsideOverlayRules
import app.clahome.ui.overlay.OverlayGeometry
import app.clahome.ui.overlay.safetySubline
import app.clahome.ui.pages.AppTile
import app.clahome.ui.pages.SettingsRow
import app.clahome.ui.pages.cappedWhileMoving
import app.clahome.ui.pages.enabled
import app.clahome.ui.pages.phoneOpensWhile
import app.clahome.ui.pages.seekPosition
import app.clahome.ui.theme.Icons
import app.clahome.ui.theme.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lockouts and overlay placement rules added after the expert review (A12, G1, B8, B16, A8, A11). */
class DrivingLockoutRulesTest {

    private val safety = OverlayEvent.SafetyAlert(listOf(SafetyIssue.DOOR_REAR_LEFT), 50)

    @Test
    fun safetyAlertsAndTheVolumePillShowOverOtherAppsButNeverOverHome() {
        assertEquals(safety, OutsideOverlayRules.shown(safety, homeVisible = false, standby = false))
        val volume = OverlayEvent.VolumeFeedback(5, 30, false)
        assertEquals(volume, OutsideOverlayRules.shown(volume, homeVisible = false, standby = false))
        assertNull("Home draws its own", OutsideOverlayRules.shown(safety, homeVisible = true, standby = false))
        assertNull(OutsideOverlayRules.shown(safety, homeVisible = false, standby = true))
        assertNull("the stock call window covers calls outside Home", OutsideOverlayRules.shown(OverlayEvent.Call(CallState.Ringing("A", null)), false, false))
        // The window is exactly the safety pill, centred at the top of the screen like on the pages without the map.
        val b = OutsideOverlayRules.bounds(safety)
        assertEquals(listOf(580, 16, 760, 80), b.toList())
        assertEquals(960, b[0] + b[2] / 2)
    }

    @Test
    fun theVolumePillCoversTheRailAndNeverTheMap() {
        // B8: the driver's side is the right edge, where the rail is. The pill (x 1788-1892) sits inside the rail card
        // (x 1784-1896, y 24-696), so it never touches the Waze panel (which ends at x 1760) or its buttons.
        val g = OverlayGeometry
        assertEquals(1788, g.VOLUME_X)
        assertTrue(g.VOLUME_X >= Tokens.RAIL_X && g.VOLUME_X + g.VOLUME_W <= Tokens.RAIL_X + Tokens.RAIL_W)
        assertTrue(g.VOLUME_X > Tokens.WAZE_X + Tokens.WAZE_W)
        assertTrue(g.VOLUME_TOP >= Tokens.PAD && g.VOLUME_TOP + g.VOLUME_H <= Tokens.PAD + Tokens.USABLE_H)
        // Tall enough to hide every rail item (they run from y 60 to y 660 inside the card's padding).
        assertTrue(g.VOLUME_TOP <= Tokens.PAD + 36 && g.VOLUME_TOP + g.VOLUME_H >= Tokens.SCREEN_H - Tokens.PAD - 36)
    }

    @Test
    fun theMovingCapAlwaysKeepsThePinnedTilesAndSettings() {
        val pinned = (1..6).map { AppTile("P$it", null, fullScreen = true) {} }
        val others = (1..40).map { AppTile("O$it", null, fullScreen = true) {} }
        val settings = AppTile("Settings", Icons.Settings, fullScreen = false) {}
        val capped = cappedWhileMoving(pinned + others + settings, max = 24, pinned = 6)
        assertEquals(24, capped.size)
        assertEquals("Settings", capped.last().label)
        assertEquals(pinned.map { it.label }, capped.take(6).map { it.label })
        val few = pinned + settings
        assertEquals(few, cappedWhileMoving(few, max = 24, pinned = 6))
    }

    @Test
    fun stockFullScreensLockWhileMoving() {
        val sound = SettingsRow("Sound", "x", Icons.Sliders, lockedWhileMoving = true) {}
        val screenOff = SettingsRow("Screen off", "x", Icons.Power) {}
        assertTrue(sound.enabled(moving = false))
        assertFalse(sound.enabled(moving = true))
        assertTrue("screen off stays available", screenOff.enabled(moving = true))
        // The stock phone screen (dialpad, whole contacts list): parked, or during a call.
        assertTrue(phoneOpensWhile(moving = false, call = CallState.Idle))
        assertFalse(phoneOpensWhile(moving = true, call = CallState.Idle))
        assertTrue(phoneOpensWhile(moving = true, call = CallState.Active("A", null, 0)))
    }

    @Test
    fun seekingMapsTheWholeStripAndClamps() {
        assertEquals(0L, seekPosition(-5f, 400f, 200_000))
        assertEquals(100_000L, seekPosition(200f, 400f, 200_000))
        assertEquals(200_000L, seekPosition(900f, 400f, 200_000))
        assertEquals(0L, seekPosition(10f, 0f, 200_000))
    }

    @Test
    fun theObstacleLineMatchesTheColourOfTheClosestArc() {
        fun radar(rearLeft: Int) = Radar(12, 12, 12, 12, rearLeft, 12, 12, 12)
        assertEquals(Attention.CRITICAL, radarAttention(radar(2)))
        assertEquals(Attention.WARNING, radarAttention(radar(4)))
        assertEquals(Attention.WARNING, radarAttention(radar(6)))
    }

    @Test
    fun theSafetySublineIsNeverBrighterThanTheNightWhites() {
        assertEquals(Color(0xFFF2C4C4).red, safetySubline(Color.White).red, 0.01f)
        val night = safetySubline(Color(0xFFE0E0E0))
        assertTrue(night.red <= 0xE0 / 255f + 1e-3f && night.green < night.red)
    }
}
