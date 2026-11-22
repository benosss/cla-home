package app.clahome.car

import app.clahome.core.CameraView
import app.clahome.core.Clock
import app.clahome.core.SourceHealth
import app.clahome.core.StockMenu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StockLauncherTest {

    // ---- planner ----

    @Test
    fun primedMcuCommandsAreJustTheBroadcast() {
        assertEquals(listOf(StockStep.Broadcast(StockMenu.OPEN_360)), StockCommandPlanner.plan(StockMenu.OPEN_360, primed = true))
        assertEquals(listOf(StockStep.Broadcast(StockMenu.CLOSE_SCREEN)), StockCommandPlanner.plan(StockMenu.CLOSE_SCREEN, primed = true))
    }

    @Test
    fun theOriginalScreenExpectsTheInjectedHome() {
        val plan = StockCommandPlanner.plan(StockMenu.ORIGINAL, primed = true)
        assertEquals(
            listOf(StockStep.ExpectInjectedHome(StockCommandPlanner.HOME_GUARD_MS), StockStep.Broadcast(StockMenu.ORIGINAL)),
            plan,
        )
    }

    @Test
    fun stockScreensComeToTheFrontAfterTheInjectedHome() {
        for (menu in listOf(StockMenu.PHONE, StockMenu.SETTINGS, StockMenu.BT_MUSIC)) {
            val plan = StockCommandPlanner.plan(menu, primed = true)
            assertEquals(
                menu.name,
                listOf(
                    StockStep.ExpectInjectedHome(StockCommandPlanner.HOME_GUARD_MS),
                    StockStep.Broadcast(menu),
                    StockStep.Wait(StockCommandPlanner.FRONT_DELAY_MS),
                    StockStep.ShowStockLauncher,
                ),
                plan,
            )
        }
    }

    @Test
    fun unprimedCommandsStartTheStockLauncherFirstAndComeBack() {
        val plan = StockCommandPlanner.plan(StockMenu.CLOSE_SCREEN, primed = false)
        assertEquals(
            listOf(
                StockStep.ExpectInjectedHome(StockCommandPlanner.PRIME_MS + StockCommandPlanner.HOME_GUARD_MS),
                StockStep.ShowStockLauncher,
                StockStep.Wait(StockCommandPlanner.PRIME_MS),
                StockStep.Broadcast(StockMenu.CLOSE_SCREEN),
                StockStep.Wait(StockCommandPlanner.FRONT_DELAY_MS),
                StockStep.ShowOurHome,
            ),
            plan,
        )
        // A stock screen stays in front instead.
        assertEquals(StockStep.ShowStockLauncher, StockCommandPlanner.plan(StockMenu.PHONE, primed = false).last())
    }

    @Test
    fun menuClassificationMatchesTheStockReceiver() {
        val viaHome = StockMenu.entries.filter { it.injectsHome }.toSet()
        assertEquals(
            setOf(StockMenu.ORIGINAL, StockMenu.RADIO, StockMenu.PHONE, StockMenu.BT_MUSIC, StockMenu.INSTRUMENT, StockMenu.SETTINGS),
            viaHome,
        )
        assertTrue(CameraView.entries.all { it.menu.opensCamera })
        assertFalse(StockMenu.CLOSE_360.opensCamera)
    }

    // ---- executor ----

    private class Recorder : StockActions {
        val log = mutableListOf<String>()
        var savedPid: Int? = null
        var startable = true
        override fun broadcast(menu: StockMenu) {
            log += "broadcast ${menu.pos}"
        }
        override fun showStockLauncher(): Boolean {
            log += "stock"
            return startable
        }
        override fun showOurHome(): Boolean {
            log += "home"
            return true
        }
        override fun loadPrimedPid(): Int? = savedPid
        override fun savePrimedPid(pid: Int) {
            savedPid = pid
        }
        var savedRequest: Long? = null
        override fun loadStockRequest(): Long? = savedRequest
        override fun saveStockRequest(atMs: Long) {
            savedRequest = atMs
        }
    }

    /** Background work (the command worker) only runs on explicit time advances. */
    private fun TestScope.settle(ms: Long = 10_000) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private class Harness(scope: TestScope) {
        val actions = Recorder()
        val pid = MutableStateFlow<Int?>(2099)
        val health = MutableStateFlow(SourceHealth(source = "logcat", status = SourceHealth.Status.OK, lastFrameAtMs = 0L))
        val clock = Clock { scope.testScheduler.currentTime }
        var mayInterrupt = true
        val stock = StockLauncherImpl(scope.backgroundScope, clock, { health }, { pid }, actions, mayInterrupt = { mayInterrupt })
    }

    @Test
    fun theWatchdogNeverCoversCarPlayOrWazeOrInterruptsWhileDriving() = runTest {
        val h = Harness(this)
        advanceTimeBy(60_000) // the log has been silent for a minute
        h.mayInterrupt = false // another app in front, or moving
        h.stock.ensureRunning()
        settle()
        assertTrue("nothing started over another app or while moving", h.actions.log.isEmpty())
        // Back on our Home, parked: now it may.
        h.mayInterrupt = true
        h.stock.ensureRunning()
        runCurrent()
        assertEquals(listOf("stock"), h.actions.log)
    }

    @Test
    fun theWatchdogGivesUpAfterTwoLaunchesWithoutCarDataAndSaysSo() = runTest {
        val h = Harness(this)
        advanceTimeBy(60_000)
        repeat(StockLauncherImpl.MAX_FAILED_ATTEMPTS) {
            h.stock.ensureRunning()
            settle(StockLauncherImpl.MIN_RELAUNCH_INTERVAL_MS + 1_000) // no frames ever arrive
        }
        assertEquals(StockLauncherImpl.MAX_FAILED_ATTEMPTS, h.actions.log.count { it == "stock" })
        assertTrue(h.stock.stockServiceProblem.value != null)
        h.actions.log.clear()
        settle(StockLauncherImpl.MIN_RELAUNCH_INTERVAL_MS + 1_000)
        h.stock.ensureRunning()
        settle()
        assertTrue("gave up: no more stock-screen flashes", h.actions.log.isEmpty())
        // Live frames again: all well, the note goes.
        h.health.value = h.health.value.copy(lastFrameAtMs = testScheduler.currentTime)
        h.stock.ensureRunning()
        settle()
        assertEquals(null, h.stock.stockServiceProblem.value)
    }

    @Test
    fun theOwnersStockScreenRequestSurvivesAProcessRestart() = runTest {
        val h = Harness(this)
        assertEquals(null, h.stock.lastStockScreenRequestAtMs)
        advanceTimeBy(5_000)
        h.stock.openOriginalScreen()
        val askedAt = testScheduler.currentTime
        assertEquals(askedAt, h.stock.lastStockScreenRequestAtMs)
        settle()
        assertEquals("saved for this boot", askedAt, h.actions.savedRequest)
        // A crash or the low-memory killer: a new process of the same boot still knows (the standby recovery reads it).
        val restarted = StockLauncherImpl(backgroundScope, h.clock, { h.health }, { h.pid }, h.actions)
        assertEquals(askedAt, restarted.lastStockScreenRequestAtMs)
    }

    @Test
    fun firstCommandPrimesTheStockLauncherOncePerStockProcess() = runTest {
        val h = Harness(this)
        h.stock.openOriginalScreen()
        runCurrent()
        assertTrue(h.stock.isInjectedHomeExpected())
        settle()
        assertEquals(listOf("stock", "broadcast main_original", "home"), h.actions.log)
        assertEquals(2099, h.actions.savedPid)

        h.actions.log.clear()
        h.stock.open360(CameraView.LEFT)
        settle()
        assertEquals(listOf("broadcast 360left"), h.actions.log)
        assertTrue(h.stock.cameraViewOpen)
        h.stock.close360()
        settle()
        assertFalse(h.stock.cameraViewOpen)

        // The stock process restarted (e.g. MainService came back as a sticky service): launcherHandler is null.
        h.actions.log.clear()
        h.pid.value = 3150
        h.stock.openSettings()
        settle()
        assertEquals(listOf("stock", "broadcast main_setting", "stock"), h.actions.log)
        assertEquals(3150, h.actions.savedPid)
    }

    @Test
    fun aRememberedPrimeSurvivesOurRestart() = runTest {
        val h = Harness(this)
        h.actions.savedPid = 2099
        h.stock.openPhone()
        settle()
        assertEquals(listOf("broadcast main_phone", "stock"), h.actions.log)
    }

    @Test
    fun theHomeGuardExpires() = runTest {
        val h = Harness(this)
        h.actions.savedPid = 2099
        h.stock.openOriginalScreen()
        runCurrent()
        assertTrue(h.stock.isInjectedHomeExpected())
        advanceTimeBy(StockCommandPlanner.HOME_GUARD_MS + 1)
        assertFalse(h.stock.isInjectedHomeExpected())
    }

    @Test
    fun screenOffIsTrackedAndWokenOnce() = runTest {
        val h = Harness(this)
        h.actions.savedPid = 2099
        h.stock.wakeScreen()
        settle()
        assertTrue("nothing to wake", h.actions.log.isEmpty())

        h.stock.closeScreen()
        settle()
        assertTrue(h.stock.screenOff.value)
        h.stock.wakeScreen()
        h.stock.wakeScreen() // a second key before the first wake ran: still one command
        settle()
        assertEquals(listOf("broadcast main_close_screen", "broadcast main_open_screen"), h.actions.log)
        assertFalse(h.stock.screenOff.value)

        // Switched off, then an ACC cycle: still off through standby, switched on at the wake.
        h.actions.log.clear()
        h.stock.closeScreen()
        settle()
        h.stock.onStandby()
        assertTrue(h.stock.screenOff.value)
        h.stock.onWake()
        settle()
        assertFalse(h.stock.screenOff.value)
        assertEquals(listOf("broadcast main_close_screen", "broadcast main_open_screen"), h.actions.log)
        // A wake with the screen on sends nothing.
        h.actions.log.clear()
        h.stock.onWake()
        settle()
        assertTrue(h.actions.log.isEmpty())
    }

    @Test
    fun ensureRunningStartsTheStockLauncherOnlyWhenTheLogIsSilent() = runTest {
        val h = Harness(this)
        // Fresh frames: MainService runs, nothing to do.
        h.health.value = h.health.value.copy(lastFrameAtMs = testScheduler.currentTime)
        h.stock.ensureRunning()
        settle()
        assertTrue(h.actions.log.isEmpty())

        // Silent for a minute: start the stock launcher, wait for frames, come back.
        advanceTimeBy(60_000)
        h.stock.ensureRunning()
        runCurrent()
        assertEquals(listOf("stock"), h.actions.log)
        assertTrue(h.stock.isInjectedHomeExpected())
        h.health.value = h.health.value.copy(lastFrameAtMs = testScheduler.currentTime)
        settle()
        assertEquals(listOf("stock", "home"), h.actions.log)

        // Rate-limited: at most once per 10 minutes.
        h.actions.log.clear()
        advanceTimeBy(60_000)
        h.stock.ensureRunning()
        settle()
        assertTrue(h.actions.log.isEmpty())
    }
}
