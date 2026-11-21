package app.clahome.system

import android.content.ComponentName
import android.content.Intent
import app.clahome.core.AppDispatchers
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.ButtonState
import app.clahome.core.Clock
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.InputSource
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.Samples
import app.clahome.core.StockHooks
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import app.clahome.system.StockFrontRules.Decision
import app.clahome.ui.FakeServices
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Every exclusion of the stock-menu guard, as a pure decision (Robolectric only for ComponentName). */
@RunWith(RobolectricTestRunner::class)
class StockFrontRulesTest {

    private val launcher = StockFrontRules.GUARDED
    private val t0 = 100_000L

    private fun decide(
        now: Long = t0 + 800,
        top: ComponentName? = launcher,
        changedAt: Long? = t0,
        homeInFront: Boolean = true,
        stockCommand: Boolean = false,
        input: Long? = null,
        action: Long? = null,
    ) = StockFrontRules.decide(now, top, changedAt, homeInFront, stockCommand, input, action)

    @Test
    fun theStockLauncherRightAfterAClimateChangeUnaskedGoesBackHome() {
        assertEquals(Decision.RETURN_HOME, decide())
        assertEquals(Decision.RETURN_HOME, decide(now = t0 + StockFrontRules.CLIMATE_WINDOW_MS))
    }

    @Test
    fun onlyTheStockLauncherActivityIsGuarded() {
        assertEquals(Decision.NOT_GUARDED, decide(top = null))
        assertEquals(Decision.NOT_GUARDED, decide(top = ComponentName(Packages.STOCK_LAUNCHER, "com.touchus.benchilauncher.DspActivity")))
        assertEquals(Decision.NOT_GUARDED, decide(top = ComponentName(Packages.WAZE, "com.waze.FreeMapAppActivity")))
        assertEquals(ComponentName("com.touchus.benchilauncher", "com.touchus.benchilauncher.Launcher"), launcher)
    }

    @Test
    fun onlyWithinTwoSecondsOfAClimateChange() {
        assertEquals(Decision.OUTSIDE_WINDOW, decide(now = t0 + StockFrontRules.CLIMATE_WINDOW_MS + 1))
        assertEquals(Decision.OUTSIDE_WINDOW, decide(changedAt = null))
        assertEquals(Decision.OUTSIDE_WINDOW, decide(now = t0 - 1))
    }

    @Test
    fun neverWhenOurHomeWasNotInFrontOrOurStockHookRunsOrTheDriverPressedAKey() {
        assertEquals(Decision.HOME_WAS_NOT_IN_FRONT, decide(homeInFront = false))
        assertEquals(Decision.STOCK_COMMAND, decide(stockCommand = true))
        assertEquals(Decision.OWNER_INPUT, decide(input = t0 - 1_000))
        assertEquals(Decision.RETURN_HOME, decide(input = t0 + 800 - StockFrontRules.OWNER_INPUT_GRACE_MS))
    }

    @Test
    fun atMostOnceInTenSeconds() {
        assertEquals(Decision.RATE_LIMITED, decide(action = t0 - 5_000))
        assertEquals(Decision.RETURN_HOME, decide(action = t0 + 800 - StockFrontRules.MIN_ACTION_INTERVAL_MS))
    }
}

/** The guard running against fake flows and a virtual clock. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StockFrontGuardTest {

    private val app = RuntimeEnvironment.getApplication()

    private class Hooks : StockLauncher, StockHooks {
        var commandRunning = false
        override val screenOff = MutableStateFlow(false)
        override fun changeMenu(menu: StockMenu) = Unit
        override fun ensureRunning() = Unit
        override fun isInjectedHomeExpected() = commandRunning
        override fun wakeScreen() = Unit
    }

    private class Rig(val test: TestScope, base: FakeServices) {
        val hooks = Hooks()
        val keys = MutableSharedFlow<InputEvent>(extraBufferCapacity = 4)
        val car = base.car
        val home = base.homeVisible
        var top: ComponentName? = ComponentName(Packages.SELF, "app.clahome.HomeActivity")
        var returns = 0
        val graph = object : AppServices by base {
            override val env = AppEnvironment(
                base.env.context,
                test.backgroundScope,
                Clock { test.testScheduler.currentTime },
                AppDispatchers(
                    main = StandardTestDispatcher(test.testScheduler),
                    default = StandardTestDispatcher(test.testScheduler),
                    io = StandardTestDispatcher(test.testScheduler),
                ),
            )
            override val stockLauncher: StockLauncher = hooks
            override val input = object : InputSource {
                override val events = keys
            }
        }

        init {
            StockFrontGuard(graph, topActivity = { top }, returnHome = { returns++ }).start(test.backgroundScope)
            test.runCurrent()
        }

        fun climate(on: Boolean) {
            car.value = car.value.copy(climate = Samples.carParked.climate!!.copy(on = on))
            test.runCurrent()
        }

        fun stockPopsUpAfter(ms: Long) {
            test.advanceTimeBy(ms)
            top = StockFrontRules.GUARDED
            test.advanceTimeBy(StockFrontRules.POLL_MS + 1)
        }
    }

    private fun rig(test: TestScope) = Rig(test, FakeServices(app)).also {
        it.climate(on = true) // the first report after start: not a change
    }

    @Test
    fun theAcOffFromTheCarsButtonsThenTheStockMenuGoesBackToHome() = runTest {
        val r = rig(this)
        r.climate(on = false)
        r.stockPopsUpAfter(600)
        assertEquals(1, r.returns)
        // It stays put after that: one decision per climate change.
        advanceTimeBy(5_000)
        assertEquals(1, r.returns)
    }

    @Test
    fun theFirstClimateReportIsNotAChange() = runTest {
        val r = Rig(this, FakeServices(app))
        r.top = StockFrontRules.GUARDED
        r.climate(on = true)
        advanceTimeBy(3_000)
        assertEquals(0, r.returns)
    }

    @Test
    fun ourOwnStockHookIsLeftAlone() = runTest {
        val r = rig(this)
        r.hooks.commandRunning = true // e.g. the Car page's "Original screen" just ran
        r.climate(on = false)
        r.stockPopsUpAfter(900)
        assertEquals(0, r.returns)
    }

    @Test
    fun aWheelOrKnobKeyJustBeforeIsLeftAlone() = runTest {
        val r = rig(this)
        r.keys.emit(InputEvent(InputKey.entries.first(), ButtonState.entries.first(), atMs = testScheduler.currentTime))
        runCurrent()
        r.climate(on = false)
        r.stockPopsUpAfter(500)
        assertEquals(0, r.returns)
    }

    @Test
    fun laterThanTwoSecondsOrWithHomeNotInFrontIsLeftAlone() = runTest {
        val r = rig(this)
        r.climate(on = false)
        r.stockPopsUpAfter(StockFrontRules.CLIMATE_WINDOW_MS + 300)
        assertEquals(0, r.returns)

        r.top = ComponentName(Packages.WAZE, "com.waze.FreeMapAppActivity")
        r.home.value = false // Waze full screen
        r.climate(on = true)
        r.stockPopsUpAfter(400)
        assertEquals(0, r.returns)
    }

    @Test
    fun neverTwiceInTenSeconds() = runTest {
        val r = rig(this)
        r.climate(on = false)
        r.stockPopsUpAfter(300)
        assertEquals(1, r.returns)
        r.top = ComponentName(Packages.SELF, "app.clahome.HomeActivity")
        advanceTimeBy(3_000)
        r.climate(on = true)
        r.stockPopsUpAfter(300)
        assertEquals("rate limited", 1, r.returns)
        r.top = ComponentName(Packages.SELF, "app.clahome.HomeActivity")
        advanceTimeBy(StockFrontRules.MIN_ACTION_INTERVAL_MS)
        r.climate(on = false)
        r.stockPopsUpAfter(300)
        assertEquals(2, r.returns)
    }
}

/** Our HOME coming back over the stock pop-up keeps the page it was on (G4); a normal HOME press goes Home. */
@RunWith(RobolectricTestRunner::class)
class KeepPageHomeIntentTest {

    @Test
    fun theGuardsHomeIntentKeepsThePage() {
        val fake = FakeServices(RuntimeEnvironment.getApplication())
        val delegate = HomeActivityDelegateImpl(fake)
        val activity = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        fake.navigator.navigate(Page.MEDIA)

        val keep = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).putExtra(HomeActivityDelegateImpl.EXTRA_KEEP_PAGE, true)
        delegate.onNewIntent(activity, keep)
        assertEquals(Page.MEDIA, fake.navigator.page.value)

        delegate.onNewIntent(activity, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        assertEquals(Page.HOME, fake.navigator.page.value)
        assertTrue(HomeActivityDelegateImpl.EXTRA_KEEP_PAGE.startsWith(Packages.SELF))
    }
}
