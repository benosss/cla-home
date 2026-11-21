package app.clahome.system

import android.Manifest
import android.net.wifi.WifiManager
import android.os.Looper
import android.telephony.TelephonyManager
import app.clahome.core.AppDispatchers
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.QuickControlsState
import app.clahome.core.QuickToggleAction
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleState
import app.clahome.core.StockLauncher
import app.clahome.core.StockMenu
import app.clahome.ui.FakeServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The quick-controls panel's state rules (Wi-Fi, mobile data, phone Bluetooth). */
class QuickToggleRulesTest {

    private val ready = RadioSnapshot(
        wifiState = WifiManager.WIFI_STATE_ENABLED,
        simState = TelephonyManager.SIM_STATE_READY,
        dataEnabled = false,
        mayChangeData = true,
    )

    @Test
    fun theRealStatesShowAndBothRadiosCanBeSwitched() {
        val s = QuickToggleRules.state(ready, PhoneSide(phoneName = "iPhone"))
        assertEquals(QuickToggleState(QuickToggleKind.WIFI, on = true, detail = "On"), s.wifi)
        assertEquals(QuickToggleState(QuickToggleKind.MOBILE_DATA, on = false, detail = "Off"), s.mobileData)
        assertEquals(true, s.phoneBluetooth.on)
        assertEquals("iPhone connected", s.phoneBluetooth.detail)
        assertEquals(QuickToggleAction.OPEN_STOCK_SCREEN, s.phoneBluetooth.action)
        assertTrue(s.all.all { it.enabled })
        assertEquals(listOf(QuickToggleKind.WIFI, QuickToggleKind.MOBILE_DATA, QuickToggleKind.PHONE_BLUETOOTH), s.all.map { it.kind })
    }

    @Test
    fun aTapAsksForTheOppositeAndUnknownCountsAsOff() {
        assertFalse(QuickToggleRules.target(QuickToggleState(QuickToggleKind.WIFI, on = true, detail = "On")))
        assertTrue(QuickToggleRules.target(QuickToggleState(QuickToggleKind.WIFI, on = false, detail = "Off")))
        assertTrue(QuickToggleRules.target(QuickToggleState(QuickToggleKind.WIFI, on = null, detail = "Unknown")))
    }

    @Test
    fun wifiIsBusyWhileSwitchingAndBlockedWhereAndroidBlocksIt() {
        val turningOn = QuickToggleRules.wifi(ready.copy(wifiState = WifiManager.WIFI_STATE_ENABLING))
        assertTrue(turningOn.busy)
        assertEquals("Turning on…", turningOn.detail)
        assertTrue(QuickToggleRules.wifi(ready.copy(wifiState = WifiManager.WIFI_STATE_DISABLING)).busy)

        val airplane = QuickToggleRules.wifi(ready.copy(airplaneOn = true))
        assertFalse(airplane.enabled)
        assertEquals("Airplane mode is on", airplane.detail)
        val hotspot = QuickToggleRules.wifi(ready.copy(hotspotOn = true))
        assertFalse(hotspot.enabled)
        assertEquals("Wi-Fi hotspot is on", hotspot.detail)
        assertFalse(QuickToggleRules.wifi(ready.copy(wifiPresent = false)).enabled)

        val unknown = QuickToggleRules.wifi(ready.copy(wifiState = WifiManager.WIFI_STATE_UNKNOWN))
        assertNull(unknown.on)
        assertTrue(unknown.enabled)
    }

    @Test
    fun mobileDataSaysWhyItCantBeUsed() {
        fun detail(r: RadioSnapshot) = QuickToggleRules.mobileData(r).also { assertFalse(it.enabled) }.detail
        assertEquals("No SIM", detail(ready.copy(simState = TelephonyManager.SIM_STATE_ABSENT)))
        assertEquals("SIM is locked", detail(ready.copy(simState = TelephonyManager.SIM_STATE_PIN_REQUIRED)))
        assertEquals("SIM not ready", detail(ready.copy(simState = TelephonyManager.SIM_STATE_UNKNOWN)))
        assertEquals("Airplane mode is on", detail(ready.copy(airplaneOn = true)))
        // MODIFY_PHONE_STATE missing: a /data update can't gain it, a full install can.
        assertEquals("Needs deploy/install.sh", detail(ready.copy(mayChangeData = false)))
        assertEquals("No mobile data on this unit", detail(ready.copy(telephonyPresent = false)))
        assertEquals(true, QuickToggleRules.mobileData(ready.copy(dataEnabled = true)).on)
    }

    @Test
    fun aRefusedSwitchSaysSoButStaysUsable() {
        val s = QuickToggleRules.state(ready, PhoneSide(), failed = setOf(QuickToggleKind.WIFI, QuickToggleKind.MOBILE_DATA))
        assertEquals("Couldn't switch Wi-Fi", s.wifi.detail)
        assertTrue(s.wifi.enabled)
        assertEquals("Couldn't switch mobile data", s.mobileData.detail)
        assertTrue(s.mobileData.enabled)
    }

    @Test
    fun phoneBluetoothOpensTheStockPhoneScreenWhichLocksWhileMovingExceptInACall() {
        val parked = QuickToggleRules.phoneBluetooth(PhoneSide(phoneName = null))
        assertTrue(parked.enabled)
        assertEquals(false, parked.on)
        assertEquals("No phone connected", parked.detail)

        val moving = QuickToggleRules.phoneBluetooth(PhoneSide(phoneName = "iPhone", moving = true))
        assertFalse(moving.enabled)
        assertTrue(moving.lockedWhileMoving)
        assertEquals("When parked", moving.detail)

        val inCall = QuickToggleRules.phoneBluetooth(PhoneSide(phoneName = "iPhone", moving = true, inCall = true))
        assertTrue("the phone screen is allowed during a call (A12)", inCall.enabled)
    }

    @Test
    fun wifiAndMobileDataStayUsableWhileMoving() {
        val s = QuickToggleRules.state(ready, PhoneSide(moving = true))
        assertTrue(s.wifi.enabled)
        assertTrue(s.mobileData.enabled)
    }
}

@RunWith(RobolectricTestRunner::class)
class QuickTogglesAndroidTest {

    private val app = RuntimeEnvironment.getApplication()

    private class Recorder : StockLauncher {
        val menus = mutableListOf<StockMenu>()
        override fun changeMenu(menu: StockMenu) {
            menus += menu
        }
        override fun ensureRunning() = Unit
    }

    @Test
    fun theSystemControlsExposeTheRealToggles() {
        val base = FakeServices(app)
        val controls = SystemControlsImpl(base)
        assertTrue(controls.quickToggles is QuickTogglesImpl)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private fun liveGraph(recorder: Recorder): AppServices {
        // The head unit has a SIM slot; Robolectric's default device doesn't declare telephony.
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY, true)
        val base = FakeServices(app)
        val env = AppEnvironment(app, scope, dispatchers = AppDispatchers(main = Dispatchers.Main.immediate))
        return object : AppServices by base {
            override val env = env
            override val stockLauncher: StockLauncher = recorder
        }
    }

    private fun await(toggles: QuickTogglesImpl, what: String, check: (QuickControlsState) -> Boolean): QuickControlsState {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val s = toggles.state.value
            if (check(s)) return s
            Thread.sleep(10)
        }
        throw AssertionError("$what: still ${toggles.state.value}")
    }

    @Test
    fun readsTheRadiosAndSwitchesThemOneTapEach() {
        val wifi = app.getSystemService(WifiManager::class.java)
        val tm = app.getSystemService(TelephonyManager::class.java)
        wifi.isWifiEnabled = false
        shadowOf(tm).setSimState(TelephonyManager.SIM_STATE_READY)
        shadowOf(tm).setDataEnabled(true)
        shadowOf(app).grantPermissions(Manifest.permission.MODIFY_PHONE_STATE)
        val recorder = Recorder()
        val toggles = QuickTogglesImpl(liveGraph(recorder))
        scope.launch { toggles.state.collect {} }

        val first = await(toggles, "first read") { it.wifi.on == false && it.mobileData.on == true }
        assertTrue(first.wifi.enabled)
        assertTrue(first.mobileData.enabled)
        assertEquals("iPhone connected", first.phoneBluetooth.detail)

        toggles.toggle(QuickToggleKind.WIFI)
        await(toggles, "Wi-Fi on") { it.wifi.on == true }
        assertTrue(wifi.isWifiEnabled)

        toggles.toggle(QuickToggleKind.MOBILE_DATA)
        await(toggles, "mobile data off") { it.mobileData.on == false }
        assertFalse(tm.isDataEnabled)

        toggles.toggle(QuickToggleKind.PHONE_BLUETOOTH)
        assertEquals(listOf(StockMenu.PHONE), recorder.menus)
    }

    @Test
    fun withoutModifyPhoneStateMobileDataSaysHowToGetIt() {
        val tm = app.getSystemService(TelephonyManager::class.java)
        shadowOf(tm).setSimState(TelephonyManager.SIM_STATE_READY)
        shadowOf(app).denyPermissions(Manifest.permission.MODIFY_PHONE_STATE)
        val toggles = QuickTogglesImpl(liveGraph(Recorder()))
        scope.launch { toggles.state.collect {} }
        val s = await(toggles, "no permission") { it.mobileData.detail == "Needs deploy/install.sh" }
        assertFalse(s.mobileData.enabled)
        toggles.toggle(QuickToggleKind.MOBILE_DATA) // disabled: nothing happens, nothing throws
    }

    @Test
    fun aDisabledControlDoesNothingAndPhoneBluetoothOpensTheStockPhoneScreenOnlyWhenAllowed() {
        val base = FakeServices(app)
        val recorder = Recorder()
        val graph = object : AppServices by base {
            override val stockLauncher: StockLauncher = recorder
        }
        val toggles = QuickTogglesImpl(graph)
        assertEquals(QuickControlsState.Unavailable, toggles.state.value)
        // Nobody collects: the state is still "Unavailable", so nothing may happen.
        toggles.toggle(QuickToggleKind.PHONE_BLUETOOTH)
        toggles.toggle(QuickToggleKind.WIFI)
        assertTrue(recorder.menus.isEmpty())
    }
}
