package app.clahome.system

import app.clahome.core.DataUsage
import app.clahome.core.Maneuver
import app.clahome.core.NextTurn
import app.clahome.core.StockMenu
import app.clahome.core.WeatherCondition
import app.clahome.core.WeatherState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SystemLogicTest {

    // ---- ZLink / stock screens (B12, B13) ----

    @Test
    fun carPlayShowingItselfRightAfterConnectWithoutATapIsUnrequested() {
        val connected = 10_000L
        // Within the guard window, no tap: unrequested.
        assertTrue(ControlRules.isUnrequestedZlink(connected + 3_000, connected, lastTapAtMs = null))
        // The user tapped the CarPlay tile shortly before: allowed.
        assertFalse(ControlRules.isUnrequestedZlink(connected + 3_000, connected, lastTapAtMs = connected - 5_000))
        // An old tap doesn't count.
        assertTrue(ControlRules.isUnrequestedZlink(connected + 3_000, connected, lastTapAtMs = connected - 60_000))
        // Long after connecting (e.g. CarPlay's own call screen): never fought.
        assertFalse(ControlRules.isUnrequestedZlink(connected + ControlRules.ZLINK_CONNECT_GUARD_MS + 1, connected, null))
        // No connect seen: never fought.
        assertFalse(ControlRules.isUnrequestedZlink(connected, null, null))
        assertTrue(ControlRules.isZlinkShown("MAIN_PAGE_SHOW"))
        assertTrue(ControlRules.isZlinkShown("ENTER"))
        assertFalse(ControlRules.isZlinkShown("CONNECTED"))
    }

    @Test
    fun onlyMenusWithStockUiAreBroughtToFront() {
        assertEquals(setOf(StockMenu.SETTINGS, StockMenu.PHONE, StockMenu.BT_MUSIC, StockMenu.INSTRUMENT), ControlRules.UI_MENUS)
        assertFalse(StockMenu.CLOSE_SCREEN in ControlRules.UI_MENUS)
        assertFalse(StockMenu.ORIGINAL in ControlRules.UI_MENUS) // hardware layer switch, no Android UI
        assertFalse(StockMenu.OPEN_360 in ControlRules.UI_MENUS)
    }

    // ---- Data usage (H9) ----

    private val london: TimeZone = TimeZone.getTimeZone("Europe/London")

    private fun wall(y: Int, m: Int, d: Int, h: Int = 12): Long = Calendar.getInstance(london).apply {
        clear()
        set(y, m - 1, d, h, 0, 0)
    }.timeInMillis

    @Test
    fun billingPeriodStartsAtLocalMidnightOnTheCycleDay() {
        assertEquals(wall(2026, 11, 1, 0), BillingPeriod.start(wall(2026, 11, 20), london))
        assertEquals(wall(2026, 11, 1, 0), BillingPeriod.start(wall(2026, 11, 1, 0), london))
        // Cycle day 15: before the 15th it is last month's period.
        assertEquals(wall(2026, 10, 15, 0), BillingPeriod.start(wall(2026, 11, 3), london, cycleDay = 15))
        assertEquals(wall(2026, 11, 15, 0), BillingPeriod.start(wall(2026, 11, 20), london, cycleDay = 15))
        // January wraps to December of the previous year; out-of-range days are clamped.
        assertEquals(wall(2025, 12, 28, 0), BillingPeriod.start(wall(2026, 1, 3), london, cycleDay = 31))
    }

    @Test
    fun dataUsageWarningLevels() {
        val gb = 1L shl 30
        val noLimit = DataUsage(usedBytes = 50 * gb, periodStartWallMs = 0, limitBytes = null, updatedAtWallMs = 0)
        assertNull(noLimit.fraction)
        assertFalse(noLimit.warning)
        val ok = noLimit.copy(usedBytes = 7 * gb, limitBytes = 10 * gb)
        assertEquals(0.7f, ok.fraction!!, 1e-4f)
        assertFalse(ok.warning)
        assertTrue(ok.copy(usedBytes = 8 * gb).warning)
        assertFalse(ok.copy(usedBytes = 8 * gb).exceeded)
        assertTrue(ok.copy(usedBytes = 11 * gb).exceeded)
    }

    // ---- Weather cache rules (H5) ----

    private fun weather(atWall: Long, stale: Boolean = false) =
        WeatherState(9f, WeatherCondition.CLOUDY, "Cloudy", updatedAtWallMs = atWall, stale = stale)

    @Test
    fun weatherRefreshAndCacheRules() {
        val now = 1_800_000_000_000L
        assertTrue(WeatherRules.needsRefresh(null, now))
        assertFalse(WeatherRules.needsRefresh(weather(now - 60_000), now))
        assertTrue(WeatherRules.needsRefresh(weather(now - WeatherRules.REFRESH_MS), now))
        assertTrue(WeatherRules.needsRefresh(weather(now - 60_000, stale = true), now))
        // Wall clock behind the cached timestamp (cold boot before network time): expired, not fresh forever.
        assertTrue(WeatherRules.needsRefresh(weather(now + 3_600_000), now))
        assertEquals(WeatherRules.RETRY_MS, WeatherRules.nextCheckMs(weather(now + 3_600_000), now))
        assertEquals(WeatherRules.REFRESH_MS - 60_000, WeatherRules.nextCheckMs(weather(now - 60_000), now))
        assertEquals(WeatherRules.RETRY_MS, WeatherRules.nextCheckMs(null, now))

        assertFalse(WeatherRules.fromCache(weather(now - 60_000), now)!!.stale)
        assertTrue(WeatherRules.fromCache(weather(now - WeatherRules.REFRESH_MS - 1), now)!!.stale)
        assertTrue(WeatherRules.fromCache(weather(now + 1_000), now)!!.stale)
        assertNull(WeatherRules.fromCache(weather(now - WeatherRules.MAX_CACHE_AGE_MS - 1), now))
    }

    // ---- Next turn (C3) ----

    @Test
    fun nextTurnTracksEachWazeNotificationAndClearsWhenNavigationEnds() {
        val src = WazeNextTurnSource()
        assertNull(src.nextTurn.value)
        val turn = NextTurn(Maneuver.RIGHT, "300 m", "Queen Victoria Street", updatedAtMs = 10)
        src.post("nav", turn)
        assertEquals(turn, src.nextTurn.value)
        // Waze's separate "running" notification doesn't parse: it must not clear the chip.
        src.post("running", null)
        assertEquals(turn, src.nextTurn.value)
        // The navigation notification turns into "Drive safely" (no longer a turn): the chip goes.
        src.post("nav", null)
        assertNull(src.nextTurn.value)
        // Newest of several wins; clear() empties everything.
        src.post("a", turn)
        src.post("b", turn.copy(distanceLabel = "100 m", updatedAtMs = 20))
        assertEquals("100 m", src.nextTurn.value?.distanceLabel)
        src.clear()
        assertNull(src.nextTurn.value)
    }

    @Test
    fun nextTurnParserHandlesCommonWazeShapes() {
        assertEquals(Maneuver.LEFT, NextTurnParser.parse("Turn left", "In 150 m · Fleet Street", 0)!!.maneuver)
        assertEquals("0.5 mi", NextTurnParser.parse("Exit right onto I-95", "0.5 mi", 0)!!.distanceLabel)
        assertEquals(Maneuver.ARRIVE, NextTurnParser.parse("You will arrive", "200 m", 0)!!.maneuver)
        assertNull(NextTurnParser.parse("Waze", "Drive safely", 0))
    }

    @Test
    fun motorwayExitsTakeTheirSideAndABareExitIsNeverARightTurn() {
        // UK motorway exits are on the left (C3): the side comes from the text.
        assertEquals(Maneuver.SLIGHT_LEFT, NextTurnParser.maneuver("Exit left"))
        assertEquals(Maneuver.SLIGHT_LEFT, NextTurnParser.maneuver("Take the exit on the left"))
        assertEquals(Maneuver.SLIGHT_LEFT, NextTurnParser.maneuver("Keep left to take the exit"))
        assertEquals(Maneuver.SLIGHT_RIGHT, NextTurnParser.maneuver("Exit right onto I-95"))
        assertEquals(Maneuver.EXIT, NextTurnParser.maneuver("Take exit 12"))
        assertEquals("a roundabout exit is still the roundabout", Maneuver.ROUNDABOUT, NextTurnParser.maneuver("At the roundabout, take the 2nd exit"))
        assertEquals(app.clahome.ui.theme.Icons.ExitLeft, app.clahome.ui.components.maneuverIcon(Maneuver.EXIT))
        assertEquals(app.clahome.ui.theme.Icons.SlightLeft, app.clahome.ui.components.maneuverIcon(Maneuver.SLIGHT_LEFT))
        assertTrue(app.clahome.ui.components.maneuverIcon(Maneuver.EXIT) != app.clahome.ui.theme.Icons.TurnRight)
    }
}
