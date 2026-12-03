package app.clahome.system.carplay

import app.clahome.core.CarPlayFailure
import app.clahome.core.CarPlayPhase
import app.clahome.core.CarPlayState
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.StockStatus
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** CarPlay on demand (REQUIREMENTS B12): the tap state machine and the re-hide rules, against a fake ZLink. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CarPlayControllerTest {

    private class FakeZlink : ZlinkPackage {
        var installed = true
        var hidden: Boolean? = true
        var allowed = true

        /** After an unhide, isLaunchable() says no this many times (the package manager catching up). */
        var resolveDelayPolls = 2
        var neverResolves = false
        private var pending = 0
        val setHiddenCalls = mutableListOf<Boolean>()

        override fun isInstalled() = installed
        override fun isHidden() = if (installed) hidden else null
        override fun setHidden(hidden: Boolean): Boolean {
            setHiddenCalls += hidden
            if (!allowed) return false
            this.hidden = hidden
            if (!hidden) pending = resolveDelayPolls
            return true
        }
        override fun isLaunchable(): Boolean {
            if (!installed || hidden == true || neverResolves) return false
            if (pending > 0) {
                pending--
                return false
            }
            return true
        }
    }

    private class FakeStore(var bootId: String? = null, var connected: Boolean = false) : CarPlayStore {
        override fun load(bootId: String): Boolean? = if (bootId == this.bootId) connected else null
        override fun save(bootId: String, connected: Boolean) {
            this.bootId = bootId
            this.connected = connected
        }
    }

    private class FakeEvents : StockEventSource {
        override val events = MutableSharedFlow<StockEvent>(extraBufferCapacity = 8)
        override val status = MutableStateFlow(StockStatus(restored = true))
        override fun onBroadcast(intent: Intent) = Unit
    }

    private val zlink = FakeZlink()
    private val events = FakeEvents()
    private var store = FakeStore(bootId = BOOT) // same boot by default: a process restart, not a boot
    private var launchResult = true
    private var launches = 0

    private fun TestScope.controller(start: Boolean = true): CarPlayController {
        val d = StandardTestDispatcher(testScheduler)
        return CarPlayController(
            scope = CoroutineScope(backgroundScope.coroutineContext + d),
            io = d,
            main = d,
            stockEvents = { events },
            zlink = zlink,
            store = store,
            launch = {
                launches++
                launchResult
            },
            bootId = { BOOT },
        ).also {
            if (start) {
                it.start()
                runCurrent()
            }
        }
    }

    /** Everything here runs in backgroundScope, which advanceUntilIdle() doesn't wait for: run the clock instead. */
    private fun TestScope.settle() {
        advanceTimeBy(SETTLE_MS)
        runCurrent()
    }

    private fun TestScope.emit(e: StockEvent) {
        events.events.tryEmit(e)
        runCurrent()
    }

    private val CarPlayController.phase get() = state.value.phase

    // ---- a tap -------------------------------------------------------------------------------------------------

    @Test
    fun aTapUnhidesWaitsForTheLauncherActivityThenOpens() = runTest {
        val c = controller()
        assertEquals(CarPlayPhase.READY, c.phase)
        assertTrue("hidden at rest", zlink.hidden == true)

        c.open()
        runCurrent()
        assertEquals(CarPlayPhase.STARTING, c.phase) // "Starting CarPlay…" on the tile
        assertEquals(listOf(false), zlink.setHiddenCalls)
        assertEquals(0, launches)
        assertTrue(c.isUserSession())

        advanceTimeBy(CarPlayRules.RESOLVE_POLL_MS * 3)
        runCurrent()
        assertEquals(1, launches)
        assertEquals(CarPlayPhase.READY, c.phase)
        assertTrue("the tap is a user session until standby", c.isUserSession())
    }

    @Test
    fun aSecondTapWhileStartingIsIgnored() = runTest {
        val c = controller()
        c.open()
        runCurrent()
        c.open()
        c.open()
        settle()
        assertEquals(1, launches)
        assertEquals(listOf(false), zlink.setHiddenCalls)
    }

    @Test
    fun aVisibleZlinkOpensWithoutTouchingItsHiddenState() = runTest {
        zlink.hidden = false
        val c = controller()
        c.open()
        settle()
        assertEquals(1, launches)
        assertTrue(zlink.setHiddenCalls.isEmpty())
    }

    @Test
    fun aRefusedUnhideSaysSoThenClears() = runTest {
        zlink.allowed = false // MANAGE_USERS not granted
        val c = controller()
        c.open()
        runCurrent()
        assertEquals(CarPlayState(CarPlayPhase.FAILED, CarPlayFailure.NOT_ALLOWED), c.state.value)
        assertEquals(0, launches)
        assertFalse(c.isUserSession())
        advanceTimeBy(CarPlayRules.FAILURE_SHOWN_MS + 1)
        runCurrent()
        assertEquals(CarPlayPhase.READY, c.phase)
    }

    @Test
    fun aLauncherActivityThatNeverResolvesFailsAfterTheBound() = runTest {
        zlink.neverResolves = true
        val c = controller()
        c.open()
        advanceTimeBy(CarPlayRules.RESOLVE_TIMEOUT_MS - 200)
        runCurrent()
        assertEquals(CarPlayPhase.STARTING, c.phase)
        advanceTimeBy(400)
        runCurrent()
        assertEquals(CarPlayState(CarPlayPhase.FAILED, CarPlayFailure.DIDNT_APPEAR), c.state.value)
        assertEquals(0, launches)
    }

    @Test
    fun aLaunchThatFailsSaysSoAndATapRetries() = runTest {
        launchResult = false
        val c = controller()
        c.open()
        advanceTimeBy(CarPlayRules.RESOLVE_POLL_MS * 3)
        runCurrent()
        assertEquals(CarPlayState(CarPlayPhase.FAILED, CarPlayFailure.LAUNCH_FAILED), c.state.value)
        launchResult = true
        c.open() // retry at once, without waiting for the failure to clear
        advanceTimeBy(CarPlayRules.RESOLVE_POLL_MS)
        runCurrent()
        assertEquals(2, launches)
        assertEquals(CarPlayPhase.READY, c.phase)
        advanceTimeBy(CarPlayRules.FAILURE_SHOWN_MS * 2)
        assertEquals(CarPlayPhase.READY, c.phase)
    }

    @Test
    fun noZlinkOnTheUnitMeansMissingAndNothingOpens() = runTest {
        zlink.installed = false
        val c = controller()
        settle()
        assertEquals(CarPlayPhase.MISSING, c.phase)
        c.open()
        settle()
        assertEquals(CarPlayPhase.MISSING, c.phase)
        assertEquals(0, launches)
        assertTrue(zlink.setHiddenCalls.isEmpty())
    }

    // ---- sessions and re-hiding --------------------------------------------------------------------------------

    @Test
    fun standbyHidesZlinkEvenWithASessionConnected() = runTest {
        // Owner, 2026-11-25: CarPlay only when tapped, else our Home. A ZLink left visible for a connected session came
        // back by itself at the next start.
        val c = controller()
        c.open()
        settle()
        assertEquals(false, zlink.hidden)

        emit(StockEvent.Zlink("CONNECTED", "carplay_wired"))
        assertEquals(CarPlayPhase.CONNECTED, c.phase)
        assertEquals(true, store.connected) // survives the force-stop after ACC off
        emit(StockEvent.Standby)
        assertEquals("the car is off: the drive's CarPlay is over", true, zlink.hidden)
        assertFalse(c.isUserSession())

        emit(StockEvent.Zlink("DISCONNECT", "carplay_wired"))
        assertEquals(true, zlink.hidden)
        assertEquals(listOf(false, true), zlink.setHiddenCalls)
        assertEquals(false, store.connected)
        assertEquals(CarPlayPhase.READY, c.phase)
    }

    @Test
    fun standbyWithoutASessionHidesAtOnce() = runTest {
        val c = controller()
        c.open()
        settle()
        emit(StockEvent.Standby)
        assertEquals(true, zlink.hidden)
        assertEquals(listOf(false, true), zlink.setHiddenCalls)
        assertEquals(CarPlayPhase.READY, c.phase)
    }

    @Test
    fun aSessionDroppingWhileDrivingKeepsZlinkVisible() = runTest {
        val c = controller()
        c.open()
        settle()
        emit(StockEvent.Zlink("CONNECTED", "carplay_wireless"))
        emit(StockEvent.Zlink("DISCONNECT", "carplay_wireless")) // a wireless hiccup mid-drive
        assertEquals(false, zlink.hidden)
        assertTrue("still the session the driver asked for", c.isUserSession())
    }

    @Test
    fun theNextDriveStartsOnHomeEvenIfThePhoneStayedConnected() = runTest {
        val c = controller()
        c.open()
        settle()
        emit(StockEvent.Zlink("CONNECTED", "carplay_wireless"))
        emit(StockEvent.Standby)
        emit(StockEvent.Wake) // the iPhone is still linked: CarPlay stays away until the tile is tapped
        assertEquals(true, zlink.hidden)
        emit(StockEvent.Zlink("DISCONNECT", "carplay_wireless"))
        emit(StockEvent.Zlink("CONNECTED", "carplay_wireless")) // it reconnects by itself while driving
        assertEquals(true, zlink.hidden)
        assertFalse(c.isUserSession())

        // A tap in this drive brings it back.
        c.open()
        settle()
        assertEquals(false, zlink.hidden)
        assertEquals(2, launches)
    }

    @Test
    fun wakeIsTheSafetyNetForAMissedHide() = runTest {
        val c = controller()
        c.open()
        settle()
        emit(StockEvent.Zlink("CONNECTED", "carplay_wired"))
        zlink.allowed = false // the hide at standby fails
        emit(StockEvent.Standby)
        assertEquals(false, zlink.hidden)
        zlink.allowed = true
        emit(StockEvent.Wake)
        assertEquals("connected, but not tapped in this drive", true, zlink.hidden)
        assertEquals(CarPlayPhase.CONNECTED, c.phase)
    }

    @Test
    fun aSessionNobodyTappedForIsHiddenWhenItEnds() = runTest {
        zlink.hidden = false // e.g. a hide that failed
        val c = controller()
        settle()
        emit(StockEvent.Zlink("CONNECTED", "carplay_wireless"))
        emit(StockEvent.Zlink("DISCONNECT", "carplay_wireless"))
        assertEquals(true, zlink.hidden)
        assertEquals(CarPlayPhase.READY, c.phase)
    }

    @Test
    fun standbyDuringATapDropsTheTap() = runTest {
        zlink.neverResolves = true
        val c = controller()
        c.open()
        runCurrent()
        assertEquals(CarPlayPhase.STARTING, c.phase)
        emit(StockEvent.Standby)
        assertEquals(CarPlayPhase.READY, c.phase)
        assertEquals(true, zlink.hidden)
        settle()
        assertEquals(0, launches)
        assertEquals(CarPlayPhase.READY, c.phase)
    }

    @Test
    fun theFirstStartOfABootHidesAVisibleZlink() = runTest {
        store = FakeStore(bootId = "an-earlier-boot", connected = true) // a session connected at the last standby
        zlink.hidden = false
        controller()
        settle()
        assertEquals(true, zlink.hidden)
        assertEquals(BOOT, store.bootId)
        assertEquals(false, store.connected)
    }

    @Test
    fun theFirstStartOfABootLeavesAHiddenZlinkAlone() = runTest {
        store = FakeStore()
        controller()
        settle()
        assertTrue(zlink.setHiddenCalls.isEmpty())
    }

    @Test
    fun aRestartInStandbyFinishesTheHideTheForceStopInterrupted() = runTest {
        zlink.hidden = false
        events.status.value = StockStatus(standby = true, restored = true)
        controller()
        settle()
        assertEquals(true, zlink.hidden)
    }

    @Test
    fun aRestartInStandbyHidesZlinkEvenWithASessionConnected() = runTest {
        zlink.hidden = false
        store = FakeStore(bootId = BOOT, connected = true)
        events.status.value = StockStatus(standby = true, restored = true)
        controller()
        settle()
        assertEquals(true, zlink.hidden)
    }

    @Test
    fun aRestartWhileDrivingLeavesZlinkAsItIs() = runTest {
        zlink.hidden = false
        events.status.value = StockStatus(standby = false, restored = false)
        controller()
        advanceTimeBy(CarPlayRules.RESTORE_WAIT_MS / 2)
        events.status.value = StockStatus(standby = false, restored = true)
        settle()
        assertTrue(zlink.setHiddenCalls.isEmpty())
    }

    // ---- the pure rules ----------------------------------------------------------------------------------------

    @Test
    fun rehideRules() {
        val visible = CarPlayModel(hidden = false)
        for (t in RehideTrigger.entries) {
            assertTrue(t.name, CarPlayRules.shouldRehide(t, visible))
            assertTrue("unknown state counts as visible", CarPlayRules.shouldRehide(t, visible.copy(hidden = null)))
            assertTrue("a session nobody tapped for", CarPlayRules.shouldRehide(t, visible.copy(connected = true)))
            assertFalse("already hidden", CarPlayRules.shouldRehide(t, visible.copy(hidden = true)))
            assertFalse("not installed", CarPlayRules.shouldRehide(t, visible.copy(installed = false)))
            assertFalse("a tap is starting it", CarPlayRules.shouldRehide(t, visible.copy(phase = OpenPhase.UNHIDING)))
            assertFalse("a tap is starting it", CarPlayRules.shouldRehide(t, visible.copy(phase = OpenPhase.LAUNCHING)))
        }
        // Tapped in this drive: only switching the car off (or the session ending while it is off) hides it.
        val tapped = visible.copy(userSession = true, connected = true, phase = OpenPhase.OPEN)
        assertTrue(CarPlayRules.shouldRehide(RehideTrigger.STANDBY, tapped))
        assertFalse(CarPlayRules.shouldRehide(RehideTrigger.BOOT, tapped))
        assertFalse(CarPlayRules.shouldRehide(RehideTrigger.WAKE, tapped))
        assertFalse("a wireless hiccup mid-drive", CarPlayRules.shouldRehide(RehideTrigger.DISCONNECT, tapped))
        assertTrue(CarPlayRules.shouldRehide(RehideTrigger.DISCONNECT, tapped.copy(standby = true)))
    }

    @Test
    fun tileStates() {
        assertEquals(CarPlayPhase.MISSING, CarPlayRules.publicState(CarPlayModel(installed = false, connected = true)).phase)
        assertEquals(CarPlayPhase.STARTING, CarPlayRules.publicState(CarPlayModel(phase = OpenPhase.LAUNCHING, connected = true)).phase)
        assertEquals(
            CarPlayState(CarPlayPhase.FAILED, CarPlayFailure.DIDNT_APPEAR),
            CarPlayRules.publicState(CarPlayModel(phase = OpenPhase.FAILED, failure = CarPlayFailure.DIDNT_APPEAR)),
        )
        assertEquals(CarPlayPhase.CONNECTED, CarPlayRules.publicState(CarPlayModel(phase = OpenPhase.OPEN, connected = true)).phase)
        assertEquals(CarPlayState(), CarPlayRules.publicState(CarPlayModel(phase = OpenPhase.OPEN)))
        assertNull(CarPlayRules.publicState(CarPlayModel()).failure)
        assertEquals("wired", CarPlayRules.connectionKind("carplay_wired"))
        assertEquals("wireless", CarPlayRules.connectionKind("carplay_wireless"))
        assertEquals("other", CarPlayRules.connectionKind("Anything; from a spoofing app"))
    }

    private companion object {
        const val BOOT = "boot-1"
        const val SETTLE_MS = 30_000L
    }
}
