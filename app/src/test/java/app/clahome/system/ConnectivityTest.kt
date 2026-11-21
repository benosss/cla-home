package app.clahome.system

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.Looper
import android.telephony.PhoneStateListener
import app.clahome.core.AppDispatchers
import app.clahome.core.AppEnvironment
import app.clahome.core.AppServices
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityState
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
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/** The pure rules behind the status line's connection (REQUIREMENTS H4). */
class NetworkTrackerTest {

    private val wifi = NetCaps(wifi = true, cellular = false, internet = true, validated = true)
    private val cell = NetCaps(wifi = false, cellular = true, internet = true, validated = true)
    private val home = listOf(byteArrayOf(192.toByte(), 168.toByte(), 1, 20))

    @Test
    fun aNetworkThatWasUpBeforeRegistrationIsSeeded() {
        val t = DefaultNetworkTracker<String>()
        assertNull("offline before anything is known", t.activeCaps)
        t.seed("wifi", wifi, home)
        assertEquals(wifi, t.activeCaps)
        assertEquals(1, t.activeIpv4.size)
    }

    @Test
    fun theCallbackOverridesTheSeedAndALateSeedNeverOverridesTheCallback() {
        val t = DefaultNetworkTracker<String>()
        t.seed("wifi", wifi.copy(validated = false), home)
        t.onCapabilities("wifi", wifi)
        assertEquals(wifi, t.activeCaps)
        t.seed("cell", cell, emptyList())
        assertEquals("a seed after a callback report is ignored", wifi, t.activeCaps)
    }

    @Test
    fun aLateOnLostForTheOldNetworkKeepsTheNewDefault() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("cell", cell, emptyList())
        t.onAvailable("wifi", wifi, home) // the default moves to Wi-Fi
        t.onLost("cell")
        assertEquals(wifi, t.activeCaps)
        t.onLost("wifi")
        assertNull(t.activeCaps)
    }

    @Test
    fun aCapabilitiesReportNamesTheDefaultEvenWithoutOnAvailable() {
        val t = DefaultNetworkTracker<String>()
        t.onCapabilities("wifi", wifi)
        t.onLinkProperties("wifi", home)
        assertEquals(wifi, t.activeCaps)
        assertEquals(1, t.activeIpv4.size)
    }

    @Test
    fun onAvailableWithoutCapabilitiesWaitsForThem() {
        val t = DefaultNetworkTracker<String>()
        t.onAvailable("wifi", null, null)
        assertNull(t.activeCaps)
        t.onCapabilities("wifi", wifi)
        assertEquals(wifi, t.activeCaps)
    }

    @Test
    fun validatedWifiReadsAsWifiWithInternet() {
        val s = NetworkRules.classify(wifi, home, "\"HomeWifi\"", wifiBars = 3, cellGeneration = null, cellBars = 0)
        assertEquals(ConnectivityState(kind = ConnectionKind.WIFI, bars = 3, internet = true), s)
    }

    @Test
    fun theIphoneHotspotSimDataAndOfflineAreTellApart() {
        val hotspot = NetworkRules.classify(wifi, listOf(byteArrayOf(172.toByte(), 20, 10, 2)), null, 4, null, 0)
        assertEquals(ConnectionKind.HOTSPOT, hotspot.kind)
        assertTrue(hotspot.internet)
        val sim = NetworkRules.classify(cell, emptyList(), null, 0, "4G", 7)
        assertEquals(ConnectivityState(kind = ConnectionKind.SIM, generation = "4G", bars = 4, internet = true), sim)
        assertEquals(ConnectivityState(kind = ConnectionKind.OFFLINE), NetworkRules.classify(null, emptyList(), null, 0, null, 0))
    }

    @Test
    fun anUnvalidatedNetworkShowsItsKindWithoutInternet() {
        val s = NetworkRules.classify(wifi.copy(validated = false), home, null, 2, null, 0)
        assertEquals(ConnectionKind.WIFI, s.kind)
        assertFalse(s.internet)
    }

    @Test
    fun anotherTransportWithInternetIsNotShownAsOffline() {
        val vpnOnly = NetCaps(wifi = false, cellular = false, internet = true, validated = true)
        assertEquals(ConnectionKind.WIFI, NetworkRules.classify(vpnOnly, emptyList(), null, 0, null, 0).kind)
        val nothing = NetCaps(wifi = false, cellular = false, internet = false, validated = false)
        assertEquals(ConnectionKind.OFFLINE, NetworkRules.classify(nothing, emptyList(), null, 0, null, 0).kind)
    }
}

/**
 * The real provider under Robolectric, collected from Dispatchers.Default like the app scope does on the car. The
 * car showed "Offline" on validated Wi-Fi: the provider's flow died on a background thread before it registered.
 */
@RunWith(RobolectricTestRunner::class)
class ConnectivityProviderAndroidTest {

    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cm = app.getSystemService(ConnectivityManager::class.java)

    @After
    fun tearDown() = scope.cancel()

    /** Like AppGraph: the app scope runs on Dispatchers.Default; main is the real main looper. */
    private fun graph(): AppServices {
        val base = FakeServices(app)
        val env = AppEnvironment(app, scope, dispatchers = AppDispatchers(main = Dispatchers.Main.immediate))
        return object : AppServices by base {
            override val env = env
        }
    }

    private fun caps(vararg transports: Int, validated: Boolean): NetworkCapabilities {
        val nc = ShadowNetworkCapabilities.newInstance()
        val s = shadowOf(nc)
        transports.forEach { s.addTransportType(it) }
        s.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (validated) s.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return nc
    }

    /** Wi-Fi up and validated before the app registers anything (as on the car). */
    private fun wifiAlreadyUp() {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(cm).setActiveNetworkInfo(info)
        shadowOf(cm).setDefaultNetworkActive(true)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps(NetworkCapabilities.TRANSPORT_WIFI, validated = true))
    }

    private fun awaitState(provider: ConnectivityProviderImpl, what: String, check: (ConnectivityState) -> Boolean): ConnectivityState {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val s = provider.state.value
            if (check(s)) return s
            Thread.sleep(10)
        }
        throw AssertionError("$what: still ${provider.state.value}")
    }

    @Test
    fun validatedWifiThatWasUpBeforeRegistrationReadsAsWifiOnline() {
        wifiAlreadyUp()
        val provider = ConnectivityProviderImpl(graph())
        scope.launch { provider.state.collect {} }
        val s = awaitState(provider, "validated Wi-Fi") { it.kind == ConnectionKind.WIFI }
        assertTrue("validated Wi-Fi has internet", s.internet)
        assertEquals("the phone from the stock BT module", "iPhone", s.phoneName)
        // Robolectric never replays the current network to a new callback: only the seed can have produced this.
        assertTrue(shadowOf(cm).networkCallbacks.isNotEmpty())
    }

    @Test
    fun callbackReportsMoveTheStatusAndALateOnLostOfTheOldNetworkIsIgnored() {
        wifiAlreadyUp()
        val provider = ConnectivityProviderImpl(graph())
        scope.launch { provider.state.collect {} }
        awaitState(provider, "seeded Wi-Fi") { it.kind == ConnectionKind.WIFI }
        val wifiNetwork = cm.activeNetwork!!
        val cellNetwork = ShadowNetwork.newInstance(77)
        val callback = shadowOf(cm).networkCallbacks.single()

        // SIM data becomes the default (Wi-Fi out of range), then the old Wi-Fi's onLost arrives late.
        callback.onCapabilitiesChanged(cellNetwork, caps(NetworkCapabilities.TRANSPORT_CELLULAR, validated = true))
        callback.onLost(wifiNetwork)
        val sim = awaitState(provider, "SIM data") { it.kind == ConnectionKind.SIM }
        assertTrue(sim.internet)

        callback.onLost(cellNetwork)
        awaitState(provider, "offline") { it.kind == ConnectionKind.OFFLINE && !it.internet }
    }

    @Test
    fun unregistersWhenNobodyIsLooking() {
        wifiAlreadyUp()
        val provider = ConnectivityProviderImpl(graph())
        val job = scope.launch { provider.state.collect {} }
        awaitState(provider, "seeded Wi-Fi") { it.kind == ConnectionKind.WIFI }
        job.cancel()
        val deadline = System.currentTimeMillis() + 10_000
        while (shadowOf(cm).networkCallbacks.isNotEmpty() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        assertTrue("callback unregistered after the 5 s grace", shadowOf(cm).networkCallbacks.isEmpty())
    }

    /**
     * The root cause, pinned: on Android 9 a PhoneStateListener binds to the creating thread's Looper, and on a
     * thread without one (Dispatchers.Default) the constructor throws. The provider builds it on the main thread.
     */
    @Test
    fun aPhoneStateListenerCantBeBuiltOnAThreadWithoutALooper() {
        var error: Throwable? = null
        val t = Thread {
            try {
                object : PhoneStateListener() {}
            } catch (e: Throwable) {
                error = e
            }
        }
        t.start()
        t.join()
        assertTrue("expected a failure, got $error", error is RuntimeException)
    }
}
