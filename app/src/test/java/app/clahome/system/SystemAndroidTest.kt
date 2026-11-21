package app.clahome.system

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import app.clahome.core.AppServices
import app.clahome.core.ButtonState
import app.clahome.core.InputEvent
import app.clahome.core.InputKey
import app.clahome.core.InputSource
import app.clahome.core.Packages
import app.clahome.core.RelayState
import app.clahome.core.RelayStatus
import app.clahome.core.StockEvent
import app.clahome.core.StockEventSource
import app.clahome.core.Page
import app.clahome.core.StockHooks
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import app.clahome.core.StockStatus
import app.clahome.core.WazeStrategy
import app.clahome.system.sendtocar.NtfySendToCarRelay
import app.clahome.system.sendtocar.NtfyTopicStore
import app.clahome.system.sendtocar.TopicLoad
import app.clahome.system.waze.WazeHostImpl
import app.clahome.ui.FakeServices
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class SystemAndroidTest {

    private val app = RuntimeEnvironment.getApplication()

    private class Recorder : StockLauncher {
        val menus = mutableListOf<StockMenu>()
        override fun changeMenu(menu: StockMenu) {
            menus += menu
        }

        override fun ensureRunning() = Unit
    }

    /** A recording stock launcher that, like the car area's, also implements [StockHooks]. */
    private class HookedRecorder : StockLauncher, StockHooks {
        val menus = mutableListOf<StockMenu>()
        var injectedHomeExpected = false
        override val screenOff = MutableStateFlow(false)
        override fun changeMenu(menu: StockMenu) {
            menus += menu
            if (menu == StockMenu.CLOSE_SCREEN) screenOff.value = true
        }
        override fun ensureRunning() = Unit
        override fun isInjectedHomeExpected() = injectedHomeExpected
        override fun wakeScreen() {
            screenOff.value = false
        }
    }

    private class HookedGraph(base: FakeServices) : AppServices by base {
        val recorder = HookedRecorder()
        val inputEvents = MutableSharedFlow<InputEvent>(extraBufferCapacity = 4)
        override val stockLauncher: StockLauncher = recorder
        override val input: InputSource = object : InputSource {
            override val events = inputEvents
        }
    }

    /** FakeServices with recording stock commands and controllable input / stock events. */
    private class Graph(base: FakeServices) : AppServices by base {
        val recorder = Recorder()
        val inputEvents = MutableSharedFlow<InputEvent>(extraBufferCapacity = 4)
        val stockEventFlow = MutableSharedFlow<StockEvent>(extraBufferCapacity = 4)
        override val stockLauncher: StockLauncher = recorder
        override val input: InputSource = object : InputSource {
            override val events = inputEvents
        }
        override val stockEvents: StockEventSource = object : StockEventSource {
            override val events = stockEventFlow
            override val status = MutableStateFlow(StockStatus())
            override fun onBroadcast(intent: Intent) = Unit
        }
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun install(pkg: String, launchable: Boolean = true) {
        val info = PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        }
        shadowOf(app.packageManager).installPackage(info)
        if (launchable) {
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            shadowOf(app.packageManager).addResolveInfoForIntent(
                launch,
                android.content.pm.ResolveInfo().apply {
                    activityInfo = android.content.pm.ActivityInfo().apply {
                        packageName = pkg
                        name = "$pkg.Main"
                        applicationInfo = info.applicationInfo
                    }
                },
            )
        }
    }

    @Test
    fun stockUiMenusAreBroughtInFrontOfOurHome() {
        val graph = Graph(FakeServices(app))
        val controls = SystemControlsImpl(graph)
        controls.openSoundSettings()
        assertEquals(listOf(StockMenu.SETTINGS), graph.recorder.menus)
        idle(100)
        assertNull("not before the stock HOME key + 200 ms", shadowOf(app).nextStartedActivity)
        idle(ControlRules.BRING_TO_FRONT_DELAY_MS)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals("com.touchus.benchilauncher/.Launcher", started.component!!.flattenToShortString())
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        // Commands without stock UI are only broadcast.
        controls.openStockScreen(StockMenu.OPEN_360)
        idle(ControlRules.BRING_TO_FRONT_DELAY_MS + 100)
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(StockMenu.OPEN_360, graph.recorder.menus.last())
    }

    @Test
    fun screenOffWakesOnTheNextWheelOrKnobInput() {
        val graph = Graph(FakeServices(app))
        val controls = SystemControlsImpl(graph)
        controls.screenOff()
        idle()
        assertEquals(listOf(StockMenu.CLOSE_SCREEN), graph.recorder.menus)
        graph.inputEvents.tryEmit(InputEvent(InputKey.TURN_RIGHT, ButtonState.DOWN, atMs = 1, raw = ""))
        idle()
        assertEquals(listOf(StockMenu.CLOSE_SCREEN, StockMenu.OPEN_SCREEN), graph.recorder.menus)
        // Only once.
        graph.inputEvents.tryEmit(InputEvent(InputKey.TURN_RIGHT, ButtonState.DOWN, atMs = 2, raw = ""))
        idle()
        assertEquals(2, graph.recorder.menus.size)
    }

    @Test
    fun withTheCarStockLauncherStockScreensAndScreenOffAreHandledOnce() {
        // The car area's StockLauncher already fronts the stock screen and wakes the screen: nothing twice.
        val graph = HookedGraph(FakeServices(app))
        val controls = SystemControlsImpl(graph)
        controls.openSoundSettings()
        idle(ControlRules.BRING_TO_FRONT_DELAY_MS + 500)
        assertEquals(listOf(StockMenu.SETTINGS), graph.recorder.menus)
        assertNull(shadowOf(app).nextStartedActivity)

        controls.screenOff()
        idle()
        graph.inputEvents.tryEmit(InputEvent(InputKey.TURN_RIGHT, ButtonState.DOWN, atMs = 1, raw = ""))
        idle()
        assertEquals(listOf(StockMenu.SETTINGS, StockMenu.CLOSE_SCREEN), graph.recorder.menus)
    }

    @Test
    fun theHomeKeyTheStockLauncherInjectsKeepsThePage() {
        val base = FakeServices(app)
        val graph = HookedGraph(base)
        val delegate = HomeActivityDelegateImpl(graph)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).get()
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

        base.navigator.navigate(Page.CAR)
        graph.recorder.injectedHomeExpected = true // e.g. right after "Original screen" (G4)
        delegate.onNewIntent(activity, home)
        assertEquals(Page.CAR, base.navigator.page.value)

        graph.recorder.injectedHomeExpected = false // the user pressed HOME
        delegate.onNewIntent(activity, home)
        assertEquals(Page.HOME, base.navigator.page.value)

        base.navigator.navigate(Page.MEDIA)
        delegate.onNewIntent(activity, Intent(Intent.ACTION_VIEW)) // not a HOME intent
        assertEquals(Page.MEDIA, base.navigator.page.value)
    }

    @Test
    fun carPlayOpensOnTapAndAnUnrequestedAutoLaunchIsSentBack() {
        val graph = Graph(FakeServices(app))
        val controls = SystemControlsImpl(graph)
        assertFalse(controls.isCarPlayAvailable())
        assertFalse(controls.openCarPlay())
        install(Packages.ZLINK)
        assertTrue(controls.isCarPlayAvailable())

        controls.start()
        idle()
        graph.stockEventFlow.tryEmit(StockEvent.Zlink("CONNECTED", "carplay_wired"))
        graph.stockEventFlow.tryEmit(StockEvent.Zlink("MAIN_PAGE_SHOW", "carplay_wired"))
        idle()
        val home = shadowOf(app).nextStartedActivity
        assertNotNull("ZLink came up on its own: back to our Home", home)
        assertTrue(home.hasCategory(Intent.CATEGORY_HOME))
        assertEquals(Packages.SELF, home.`package`)

        // After a tap it is left alone.
        graph.stockEventFlow.tryEmit(StockEvent.Zlink("CONNECTED", "carplay_wired"))
        assertTrue(controls.openCarPlay())
        assertEquals(Packages.ZLINK, shadowOf(app).nextStartedActivity.`package` ?: Packages.ZLINK)
        graph.stockEventFlow.tryEmit(StockEvent.Zlink("MAIN_PAGE_SHOW", "carplay_wired"))
        idle()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun wazeHostSkipsEmbeddingWithoutMultiDisplayAndNavigatesFullScreen() {
        val graph = FakeServices(app)
        val host = WazeHostImpl(graph)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("waze://?q=Abbey%20Road&navigate=yes")).setPackage(Packages.WAZE)
        assertFalse("Waze missing", host.navigate(intent))

        install(Packages.WAZE)
        host.setPreferredStrategy(WazeStrategy.ACTIVITY_VIEW)
        // No activities_on_secondary_displays feature and no freeform support on this ROM: the tile.
        assertEquals(WazeStrategy.TILE, host.strategy.value)
        val log = host.diagnostics.value.log
        assertTrue(log.any { it.contains("ACTIVITY_VIEW unavailable") && it.contains("multi-display") })
        assertTrue(log.any { it.contains("FREEFORM unavailable") })

        assertTrue(host.navigate(intent))
        val started = shadowOf(app).nextStartedActivity
        assertEquals("waze", started.data?.scheme)
        assertEquals(Packages.WAZE, started.`package`)
    }

    @Test
    fun freeformFallbackPinsWazeToThePanelBoundsInAFreeformWindow() {
        // C2: no multi-display feature, freeform enabled at deploy time: Waze in a freeform window over the panel.
        android.provider.Settings.Global.putInt(app.contentResolver, "enable_freeform_support", 1)
        install(Packages.WAZE)
        val host = WazeHostImpl(FakeServices(app))
        host.setPreferredStrategy(WazeStrategy.FREEFORM)
        assertEquals(WazeStrategy.FREEFORM, host.strategy.value)
        val panel = android.graphics.Rect(1168, 24, 1896, 696)
        host.setPanelBounds(panel)
        val started = shadowOf(app).nextStartedActivityForResult
        assertEquals(Packages.WAZE, started.intent.`package` ?: started.intent.component?.packageName)
        val options = started.options!!
        @Suppress("DEPRECATION")
        assertEquals(panel, options.getParcelable<android.graphics.Rect>("android:activity.launchBounds"))
        assertEquals(5, options.getInt("android.activity.windowingMode")) // WINDOWING_MODE_FREEFORM
        // Off Home: the panel goes away, our Home comes back above the freeform window.
        host.setPanelBounds(null)
        assertTrue(shadowOf(app).nextStartedActivity.hasCategory(Intent.CATEGORY_HOME))
    }

    @Test
    fun appGraphWiresTheRealSystemServices() {
        val graph = (app as app.clahome.ClaHomeApp).graph
        assertTrue(graph.systemControls is SystemControlsImpl)
        assertTrue(graph.dataUsage is DataUsageProviderImpl)
        assertTrue(graph.sendToCar is NtfySendToCarRelay)
        assertTrue(graph.nextTurn is WazeNextTurnSource)
        assertNull("not read until collected", graph.dataUsage.state.value)
        // The relay's status is readable without building anything (no topic value is touched or printed here).
        assertNotNull(graph.sendToCar.status.value)
    }

    @Test
    fun relayIsDisabledWithoutATopicAndNeverInventsAPublishUrl() {
        val graph = FakeServices(app)
        // Nothing provisioned in this app's device-protected storage: the real store finds no file.
        val real = NtfySendToCarRelay(graph)
        assertEquals("disabled before the first read", RelayState.DISABLED, real.status.value.state)
        assertNull(real.publishUrl())
        assertNull(real.reloadTopic())
        assertEquals(RelayStatus(RelayState.DISABLED, lastError = "Not set up: run deploy/provision-ntfy.sh"), real.status.value)
        assertNull(real.publishUrl())

        val off = NtfySendToCarRelay(graph) { TopicLoad.Missing }
        off.start() // reads the topic (inline IO in the fake graph), starts no stream
        assertEquals(RelayState.DISABLED, off.status.value.state)
        assertEquals(TopicLoad.Missing.disabledReason, off.status.value.lastError)
        assertNull(off.publishUrl())
        off.start() // idempotent
        assertEquals(RelayState.DISABLED, off.status.value.state)

        val bad = NtfySendToCarRelay(graph) { TopicLoad.Invalid }
        assertNull(bad.reloadTopic())
        assertEquals(TopicLoad.Invalid.disabledReason, bad.status.value.lastError)
        assertNull(bad.publishUrl())

        val broken = NtfySendToCarRelay(graph) { throw IllegalStateException("disk") }
        assertNull(broken.reloadTopic())
        assertEquals(TopicLoad.Unreadable.disabledReason, broken.status.value.lastError)
        graph.env.scope.cancel() // stops the started relay's signal collectors
    }

    @Test
    fun relayReadsTheProvisionedTopicFromDeviceProtectedStorage() {
        val graph = FakeServices(app)
        val fake = "fake_topic_for_tests_0123456789a" // 32 chars, never the real one
        val file = File(app.createDeviceProtectedStorageContext().filesDir, NtfyTopicStore.FILE_NAME)
        try {
            file.writeText("$fake\n") // as deploy/provision-ntfy.sh leaves it
            val relay = NtfySendToCarRelay(graph)
            assertNull("nothing is read on construction", relay.publishUrl())
            assertEquals(fake, relay.reloadTopic())
            assertEquals("https://ntfy.sh/$fake", relay.publishUrl())
            assertEquals(RelayStatus(RelayState.CONNECTING), relay.status.value)
            val statusText = relay.status.value.toString()
            assertTrue("status text must not hold the topic", !statusText.contains(fake))

            // Removed (or broken) on the unit: disabled again at the next read, and the QR goes away.
            file.writeText("not a topic")
            assertNull(relay.reloadTopic())
            assertNull(relay.publishUrl())
            assertEquals(RelayState.DISABLED, relay.status.value.state)
            assertEquals(TopicLoad.Invalid.disabledReason, relay.status.value.lastError)

            // Provisioned again without a reinstall.
            val rotated = "rotated_fake_topic_0123456789abcdef"
            file.writeText(rotated)
            assertEquals(rotated, relay.reloadTopic())
            assertEquals("https://ntfy.sh/$rotated", relay.publishUrl())
        } finally {
            file.delete()
        }
    }
}
