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
        var playing = false
        var resumed = 0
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
        override fun musicPlaying() = playing
        override fun resumeMusic() {
            resumed++
            playing = true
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
        // Waze full screen at the wake (it was full screen at the ACC off): Home first, the panel takes Waze back.
        assertEquals(WakeDecision.BROUGHT_HOME to 1, decide { top = Packages.WAZE })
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

    // ---- The stock media restore (car test 2026-11-23) ----

    @Test
    fun theAppTheStockLauncherReopensGetsHomeBroughtBackOverItAndTheMusicResumes() {
        // The cold start: recoverMedia reopened the unit's FM radio app full screen.
        val screen = Screen().apply { top = "com.android.fmradio" }
        val r = WakeRecovery(clock, screen)
        r.onMediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP)
        assertEquals(WakeDecision.BROUGHT_HOME, r.check(final = false))
        assertEquals(1, screen.broughtHome)
        assertEquals(1, screen.resumed)
        // Done: the final check has nothing left to do.
        assertEquals(WakeDecision.NOT_ARMED, r.check(final = true))
        assertEquals(1, screen.broughtHome)
        assertEquals(1, screen.resumed)
    }

    @Test
    fun aPlainWakeStillLeavesAnotherAppAloneButARestoreDoesNot() {
        val plain = Screen().apply { top = Packages.SPOTIFY }
        WakeRecovery(clock, plain).apply { onWake() }.check().let { assertEquals(WakeDecision.OTHER_APP_IN_FRONT, it) }
        assertEquals(0, plain.broughtHome)
        assertEquals(0, plain.resumed)

        // The stock wake: the wake signal, then recoverMedia 1.5 s later reopens Spotify.
        val restored = Screen().apply { top = Packages.SPOTIFY }
        val r = WakeRecovery(clock, restored)
        r.onWake()
        r.onMediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP)
        assertEquals(WakeDecision.BROUGHT_HOME, r.check())
        assertEquals(1, restored.broughtHome)
    }

    @Test
    fun aRestoreLeavesCarPlayCallsReverseAndTheOwnersStockScreenAlone() {
        fun decide(setup: Screen.() -> Unit): Triple<WakeDecision, Int, Int> {
            val screen = Screen().apply { top = Packages.SPOTIFY }.apply(setup)
            val r = WakeRecovery(clock, screen)
            r.onMediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP)
            return Triple(r.check(final = true), screen.broughtHome, screen.resumed)
        }
        assertEquals(Triple(WakeDecision.OTHER_APP_IN_FRONT, 0, 0), decide { top = Packages.ZLINK })
        assertEquals(Triple(WakeDecision.CALL, 0, 0), decide { call = true })
        assertEquals(Triple(WakeDecision.REVERSE, 0, 0), decide { reverse = true })
        assertEquals(Triple(WakeDecision.STANDBY, 0, 0), decide { standby = true })
        assertEquals(Triple(WakeDecision.OWNER_OPENED_STOCK, 0, 0), decide { top = Packages.STOCK_LAUNCHER; ownerAskedAtMs = now - 1_000 })
        // Music already playing (a Spotify handoff got there first): no extra play.
        assertEquals(Triple(WakeDecision.BROUGHT_HOME, 1, 0), decide { playing = true })
    }

    @Test
    fun otherMusicTypesArmNothing() {
        // 0 = nothing was playing at the ACC off; 1/2/3/7 are the stock launcher's own media screens.
        for (type in listOf(0, 1, 2, 3, 7)) {
            val screen = Screen().apply { top = Packages.SPOTIFY }
            val r = WakeRecovery(clock, screen)
            r.onMediaRestore(type)
            assertEquals("musicType $type", WakeDecision.NOT_ARMED, r.check())
            assertEquals(0, screen.resumed)
        }
    }

    @Test
    fun anEarlyCheckWithHomeInFrontResumesTheMusicAndWaitsForTheReopenedApp() {
        val screen = Screen().apply { home = true; top = Packages.SELF }
        val r = WakeRecovery(clock, screen)
        r.onMediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP)
        assertEquals(WakeDecision.HOME_IN_FRONT, r.check(final = false))
        assertEquals(1, screen.resumed)
        // The reopened app shows late: the final check still brings Home back, without a second play.
        screen.home = false
        screen.top = Packages.YT_MUSIC
        assertEquals(WakeDecision.BROUGHT_HOME, r.check(final = true))
        assertEquals(1, screen.broughtHome)
        assertEquals(1, screen.resumed)
    }

    @Test
    fun aStandbyCancelsAPendingRestore() {
        val screen = Screen().apply { top = Packages.SPOTIFY }
        val r = WakeRecovery(clock, screen)
        r.onMediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP)
        r.onStandby()
        assertEquals(WakeDecision.NOT_ARMED, r.check())
        assertEquals(0, screen.broughtHome)
        assertEquals(0, screen.resumed)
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

    @Test
    fun aColdStartRestoreBringsHomeBackAfterTheFirstCheck() = kotlinx.coroutines.test.runTest {
        // 12-23 10:05: no standby this boot; about 20 s after boot recoverMedia reopened the FM radio app.
        val screen = Screen()
        val events = Events()
        events.state.value = StockStatus(standby = false, restored = true)
        runner(this, screen, events)
        runCurrent()
        screen.top = "com.android.fmradio"
        events.flow.emit(StockEvent.MediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP))
        advanceTimeBy(WakeRecovery.RESTORE_CHECKS_MS[0] - 100)
        runCurrent()
        assertEquals(0, screen.broughtHome)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, screen.broughtHome)
        assertEquals(1, screen.resumed)
        advanceTimeBy(WakeRecovery.RESTORE_CHECKS_MS.last())
        runCurrent()
        assertEquals(1, screen.broughtHome)
        assertEquals(1, screen.resumed)
    }

    @Test
    fun aWakeThenTheStockRestoreBringsHomeBackOverTheReopenedApp() = kotlinx.coroutines.test.runTest {
        val screen = Screen()
        val events = Events()
        events.state.value = StockStatus(standby = true, restored = true)
        screen.standby = true
        runner(this, screen, events)
        runCurrent()
        // ACC on: the wake signal, and 1.5 s later recoverMedia reopens Spotify in front of the stock Launcher.
        screen.standby = false
        events.flow.emit(StockEvent.Wake)
        advanceTimeBy(1_500)
        runCurrent()
        screen.top = Packages.SPOTIFY
        events.flow.emit(StockEvent.MediaRestore(StockEvent.MediaRestore.THIRD_PARTY_APP))
        advanceTimeBy(WakeRecovery.RESTORE_CHECKS_MS.last() + 100)
        runCurrent()
        assertEquals(1, screen.broughtHome)
        assertEquals(1, screen.resumed)
    }
}
