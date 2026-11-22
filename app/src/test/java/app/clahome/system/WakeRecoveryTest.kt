package app.clahome.system

import android.content.Intent
import app.clahome.core.AppDispatchers
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.Clock
import app.clahome.core.Packages
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.StockStatus
import app.clahome.ui.FakeServices
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Standby recovery (spec round 3, §10): after the stock launcher force-stops us at ACC off and stays in front, the
 * next wake brings CLA Home back once, unless the owner opened a stock screen, a call or reverse is up, or something
 * other than the stock launcher is in front.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WakeRecoveryTest {

    /** The unit as the recovery sees it, recording each bring-to-front. */
    private class Screen : WakeScreen {
        var top: String? = Packages.STOCK_LAUNCHER
        var home = false
        var standby = false
        var call = false
        var reverse = false
        var ownerAskedAtMs: Long? = null
        var broughtHome = 0
        override fun topPackage() = top
        override fun homeVisible() = home
        override fun standby() = standby
        override fun callActive() = call
        override fun reverseActive() = reverse
        override fun ownerStockRequestAtMs() = ownerAskedAtMs
        override fun bringHomeToFront() {
            broughtHome++
            home = true
            top = Packages.SELF
        }
    }

    private var now = 100_000L
    private val clock = Clock { now }

    // ---- The rules ----

    @Test
    fun aWakeWithTheStockLauncherInFrontBringsHomeBackOnce() {
        val screen = Screen()
        val r = WakeRecovery(clock, screen)
        r.onWake()
        assertEquals(WakeDecision.BROUGHT_HOME, r.check())
        assertEquals(1, screen.broughtHome)
        // At most once per wake: a second check without a new wake does nothing, even if the stock screen is back.
        screen.home = false
        screen.top = Packages.STOCK_LAUNCHER
        assertEquals(WakeDecision.NOT_ARMED, r.check())
        assertEquals(1, screen.broughtHome)
    }

    @Test
    fun theOwnersStockScreenACallReverseAndOtherAppsAreLeftAlone() {
        fun decide(setup: Screen.() -> Unit): Pair<WakeDecision, Int> {
            val screen = Screen().apply(setup)
            val r = WakeRecovery(clock, screen)
            r.onWake()
            return r.check() to screen.broughtHome
        }
        assertEquals(WakeDecision.OWNER_OPENED_STOCK to 0, decide { ownerAskedAtMs = now - 5_000 })
        assertEquals(WakeDecision.CALL to 0, decide { call = true })
        assertEquals(WakeDecision.REVERSE to 0, decide { reverse = true })
        assertEquals(WakeDecision.STANDBY to 0, decide { standby = true })
        assertEquals(WakeDecision.HOME_IN_FRONT to 0, decide { home = true })
        assertEquals(WakeDecision.OTHER_APP_IN_FRONT to 0, decide { top = Packages.ZLINK })
        // An old request (before this wake's window) no longer counts; an unreadable stack counts as the stock one.
        assertEquals(WakeDecision.BROUGHT_HOME to 1, decide { ownerAskedAtMs = now - WakeRecovery.OWNER_INTENT_MS - 1 })
        assertEquals(WakeDecision.BROUGHT_HOME to 1, decide { top = null })
    }

    @Test
    fun aStandbyDisarmsAPendingCheck() {
        val screen = Screen()
        val r = WakeRecovery(clock, screen)
        r.onWake()
        r.onStandby()
        assertEquals(WakeDecision.NOT_ARMED, r.check())
        assertEquals(0, screen.broughtHome)
    }

    // ---- The sequence on the car ----

    private class Events : StockEventSource {
        val flow = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8)
        val state = MutableStateFlow(StockStatus())
        override val events = flow
        override val status = state
        override fun onBroadcast(intent: Intent) = Unit
    }

    private fun runner(test: TestScope, screen: Screen, events: Events): WakeRecoveryRunner {
        val fake = FakeServices(RuntimeEnvironment.getApplication())
        val dispatcher = StandardTestDispatcher(test.testScheduler)
        val graph = object : AppServices by fake {
            override val env = AppEnvironment(fake.env.context, test.backgroundScope, clock, AppDispatchers(dispatcher, dispatcher, dispatcher))
            override val stockEvents: StockEventSource = events
        }
        return WakeRecoveryRunner(graph, screen).also { it.start(test.backgroundScope) }
    }

    @Test
    fun standbyKillRestartThenWakeBringsHomeOnceAfterTheSettle() = kotlinx.coroutines.test.runTest {
        val screen = Screen()
        val events = Events()
        // ACC off (`onEnterStandbyMode`): the stock launcher force-stops us and shows its Launcher. Android restarts
        // our process at once, in standby: the rebuilt ACC state says so.
        events.state.value = StockStatus(standby = true, restored = true)
        screen.standby = true
        runner(this, screen, events)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("nothing while in standby", 0, screen.broughtHome)

        // ACC on: `wakeUpFromAcc end`, then the `onWakeUp` line / wakeUp broadcast.
        screen.standby = false
        events.state.value = StockStatus(standby = false, restored = true)
        events.flow.emit(StockEvent.Wake)
        advanceTimeBy(WakeRecovery.SETTLE_MS - 100)
        runCurrent()
        assertEquals("waits for the stock launcher to settle", 0, screen.broughtHome)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, screen.broughtHome)

        // A repeated wake signal finds Home in front: still once.
        events.flow.emit(StockEvent.Wake)
        advanceTimeBy(WakeRecovery.SETTLE_MS + 100)
        runCurrent()
        assertEquals(1, screen.broughtHome)
    }

    @Test
    fun aWakeWhileOurProcessWasDownIsCaughtAtTheProcessStart() = kotlinx.coroutines.test.runTest {
        // The 8 s off/on: our service comes back after the car is awake again, so no live wake event reaches us.
        val screen = Screen()
        val events = Events()
        runner(this, screen, events)
        // The ACC state saved at the ACC off says standby; the log seed then shows the car awake again.
        events.state.value = StockStatus(standby = false, restored = true, standbyBeforeStart = true)
        advanceTimeBy(WakeRecovery.SETTLE_MS + 100)
        runCurrent()
        assertEquals(1, screen.broughtHome)
    }

    @Test
    fun aProcessRestartWhileAwakeWithNoStandbyBeforeItLeavesTheScreenAlone() = kotlinx.coroutines.test.runTest {
        // A crash or the low-memory killer while the owner is on the stock radio screen: no standby this boot (or a
        // wake our running process already handled), so the restart must not pull Home over their screen.
        val screen = Screen()
        val events = Events()
        runner(this, screen, events)
        events.state.value = StockStatus(standby = false, restored = true, standbyBeforeStart = false)
        advanceTimeBy(WakeRecovery.RESTORE_TIMEOUT_MS + WakeRecovery.SETTLE_MS)
        runCurrent()
        assertEquals(0, screen.broughtHome)
    }

    @Test
    fun theOwnerOpeningTheStockScreenMeansNoBringToFront() = kotlinx.coroutines.test.runTest {
        val screen = Screen()
        val events = Events()
        events.state.value = StockStatus(standby = true, restored = true)
        screen.standby = true
        runner(this, screen, events)
        runCurrent()
        screen.standby = false
        events.flow.emit(StockEvent.Wake)
        runCurrent()
        // Within the settle, the owner taps "Original screen" (or the Mercedes tile).
        now += 1_000
        screen.ownerAskedAtMs = now
        advanceTimeBy(WakeRecovery.SETTLE_MS + 100)
        runCurrent()
        assertEquals(0, screen.broughtHome)
    }

    @Test
    fun aStandbyDuringTheSettleCancelsTheCheck() = kotlinx.coroutines.test.runTest {
        val screen = Screen()
        val events = Events()
        events.state.value = StockStatus(standby = true, restored = true)
        runner(this, screen, events)
        runCurrent()
        events.flow.emit(StockEvent.Wake)
        runCurrent()
        events.flow.emit(StockEvent.Standby)
        advanceTimeBy(WakeRecovery.SETTLE_MS + 100)
        runCurrent()
        assertEquals(0, screen.broughtHome)
    }
}
