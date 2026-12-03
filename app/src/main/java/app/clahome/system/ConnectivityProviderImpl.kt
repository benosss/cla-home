package app.clahome.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.clahome.core.AppServices
import app.clahome.core.ConnectionKind
import app.clahome.core.ConnectivityProvider
import app.clahome.core.ConnectivityState
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.net.Inet4Address

/** Pure classification, unit-tested. */
object NetworkRules {
    /** iPhone Personal Hotspot always hands out 172.20.10.0/28. */
    fun isIphoneHotspot(ipv4: List<ByteArray>, ssid: String?): Boolean =
        ipv4.any { it.size == 4 && it[0] == 172.toByte() && it[1] == 20.toByte() && it[2] == 10.toByte() && (it[3].toInt() and 0xF0) == 0 } ||
            ssid?.contains("iPhone", ignoreCase = true) == true

    fun generation(networkType: Int): String? = when (networkType) {
        TelephonyManager.NETWORK_TYPE_LTE, 19 /* LTE_CA, hidden */ -> "4G"
        20 /* NETWORK_TYPE_NR, API 29 */ -> "5G"
        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSDPA,
        TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_TD_SCDMA,
        -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_GSM,
        -> "2G"
        else -> null
    }

    /**
     * The status line for the default network. [caps] null = no default network (offline).
     * Wi-Fi wins over cellular when a network carries both (it never does on this unit, but a VPN reports the
     * transports of the network under it). Any other transport with internet (Ethernet over USB, a VPN alone) shows as
     * Wi-Fi: the status line has no other label, and "Offline" would be wrong.
     */
    fun classify(
        caps: NetCaps?,
        ipv4: List<ByteArray>,
        ssid: String?,
        wifiBars: Int,
        cellGeneration: String?,
        cellBars: Int,
    ): ConnectivityState = when {
        caps == null -> ConnectivityState(kind = ConnectionKind.OFFLINE)
        caps.wifi -> ConnectivityState(
            kind = if (isIphoneHotspot(ipv4, ssid)) ConnectionKind.HOTSPOT else ConnectionKind.WIFI,
            bars = wifiBars.coerceIn(0, 4),
            internet = caps.validated,
        )
        caps.cellular -> ConnectivityState(
            kind = ConnectionKind.SIM,
            generation = cellGeneration,
            bars = cellBars.coerceIn(0, 4),
            internet = caps.validated,
        )
        caps.internet -> ConnectivityState(kind = ConnectionKind.WIFI, bars = if (caps.validated) 4 else 0, internet = caps.validated)
        else -> ConnectivityState(kind = ConnectionKind.OFFLINE)
    }
}

/** The parts of a network's NetworkCapabilities the status line uses. */
data class NetCaps(
    val wifi: Boolean,
    val cellular: Boolean,
    val internet: Boolean,
    /** The system checked that the network really reaches the internet (NET_CAPABILITY_VALIDATED). */
    val validated: Boolean,
) {
    companion object {
        fun of(nc: NetworkCapabilities) = NetCaps(
            wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            cellular = nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            internet = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            validated = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
    }
}

/**
 * Which network is the default one and what it can do, from the default-network callback plus a seed read when the
 * callback is registered. Pure (generic over the network handle), so the ordering rules are unit-tested:
 * - **Seed**: a network that was already up before we registered is read directly ([seed]); the callback's own
 *   first report, when it comes, simply overwrites it. Without the seed, a ROM that never replays the current
 *   network to a new callback would show "Offline" until the network changes.
 * - **Any report names the default**: the default-network callback only ever reports the current default network,
 *   so a capabilities or link report for a network makes it the default (even if its onAvailable was missed).
 * - **onLost only for the default**: a late onLost for the network we just switched away from must not wipe the
 *   new default (cellular to Wi-Fi hand-over).
 */
internal class DefaultNetworkTracker<K : Any> {
    private var current: K? = null
    private val caps = HashMap<K, NetCaps>()
    private val links = HashMap<K, List<ByteArray>>()

    /** The current default network's capabilities; null = offline (or not known yet). */
    val activeCaps: NetCaps? get() = current?.let { caps[it] }

    /** The current default network's IPv4 addresses. */
    val activeIpv4: List<ByteArray> get() = current?.let { links[it] }.orEmpty()

    /** Only before any callback report: the default network as read directly at registration. */
    fun seed(network: K?, netCaps: NetCaps?, ipv4: List<ByteArray>?) {
        if (current != null || network == null || netCaps == null) return
        current = network
        caps[network] = netCaps
        if (ipv4 != null) links[network] = ipv4
    }

    /** [netCaps]/[ipv4] are read directly when the platform reports onAvailable without them (before Android 9). */
    fun onAvailable(network: K, netCaps: NetCaps?, ipv4: List<ByteArray>?) {
        current = network
        if (netCaps != null) caps[network] = netCaps
        if (ipv4 != null) links[network] = ipv4
    }

    fun onCapabilities(network: K, netCaps: NetCaps) {
        current = network
        caps[network] = netCaps
    }

    fun onLinkProperties(network: K, ipv4: List<ByteArray>) {
        current = network
        links[network] = ipv4
    }

    fun onLost(network: K) {
        caps.remove(network)
        links.remove(network)
        if (current == network) current = null
    }
}

/**
 * The time card's status row. Listens only while someone collects (WhileSubscribed): default network
 * callback, Wi-Fi RSSI broadcasts and the cellular signal listener, all callback-driven, no polling.
 *
 * Runs on the main thread on purpose (flowOn): on Android 9, `PhoneStateListener()` takes the CURRENT thread's
 * Looper, and on a thread without one (the app scope's Dispatchers.Default) the constructor throws a
 * NullPointerException. That exception used to end this flow before the network callback was even registered,
 * and the app scope's handler only logged it, so the status line stayed "Offline" (internet=false) forever on
 * the car while the unit was on validated Wi-Fi. All callbacks also land on the main looper, so the state below
 * is confined to one thread.
 */
internal class ConnectivityProviderImpl(private val graph: AppServices) : ConnectivityProvider {

    private val context = graph.env.context

    override val state: StateFlow<ConnectivityState> by lazy {
        combine(network(), graph.calls.connectedPhone) { net, phone -> net.copy(phoneName = phone) }
            .distinctUntilChanged()
            .stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), ConnectivityState())
    }

    // PhoneStateListener/listen are deprecated only from API 31; this unit is API 28.
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission") // READ_PHONE_STATE is checked before use.
    private fun network(): Flow<ConnectivityState> = callbackFlow {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val tm = context.getSystemService(TelephonyManager::class.java)
        val main = Handler(Looper.getMainLooper())
        val tracker = DefaultNetworkTracker<Network>()
        var cellBars = 0
        var logged: Pair<ConnectionKind, Boolean>? = null

        fun emit() {
            val c = tracker.activeCaps
            val wifiBars = if (c?.wifi == true) {
                @Suppress("DEPRECATION")
                wifi?.connectionInfo?.rssi?.let { WifiManager.calculateSignalLevel(it, 5) } ?: 0
            } else {
                0
            }
            val ssid = if (c?.wifi == true) wifi?.connectionInfo?.ssid else null
            val generation = if (c?.cellular == true && canReadPhoneState()) NetworkRules.generation(tm?.dataNetworkType ?: 0) else null
            val s = NetworkRules.classify(c, tracker.activeIpv4, ssid, wifiBars, generation, cellBars)
            // Fixed words only (no SSID, no addresses): what the car tests need to see in logcat.
            if (logged != s.kind to s.internet) {
                logged = s.kind to s.internet
                Log.i(TAG, "Default network: ${s.kind} internet=${s.internet}")
            }
            trySend(s)
        }

        fun capsOf(network: Network): NetCaps? = runCatching { cm?.getNetworkCapabilities(network)?.let(NetCaps::of) }.getOrNull()
        fun ipv4Of(network: Network): List<ByteArray>? = runCatching { cm?.getLinkProperties(network)?.let(::ipv4) }.getOrNull()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                tracker.onAvailable(network, capsOf(network), ipv4Of(network))
                emit()
            }

            override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) {
                tracker.onCapabilities(network, NetCaps.of(nc))
                emit()
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                tracker.onLinkProperties(network, ipv4(lp))
                emit()
            }

            override fun onLost(network: Network) {
                tracker.onLost(network)
                emit()
            }
        }
        // Protected system broadcast; the action is still checked, and the intent's extras are never read.
        val rssi = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == WifiManager.RSSI_CHANGED_ACTION) emit()
            }
        }
        // Constructed here, on the main thread: it binds to this thread's Looper (see the class comment).
        val signal = object : PhoneStateListener() {
            override fun onSignalStrengthsChanged(ss: SignalStrength) {
                cellBars = ss.level
                emit()
            }
        }

        // The network that is already up: read it before registering, so a callback that never replays it can't
        // leave us "Offline". The callback (same main looper) then overrides it with fresher reports.
        val active = runCatching { cm?.activeNetwork }.getOrNull()
        if (active != null) tracker.seed(active, capsOf(active), ipv4Of(active))
        emit()
        try {
            cm?.registerDefaultNetworkCallback(callback, main)
        } catch (e: RuntimeException) {
            // SecurityException without ACCESS_NETWORK_STATE, or the per-app request limit: the seed stays shown.
            Log.w(TAG, "Default network callback unavailable: ${e.javaClass.simpleName}")
        }
        ContextCompat.registerReceiver(context, rssi, IntentFilter(WifiManager.RSSI_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED)
        tm?.listen(signal, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
        awaitClose {
            runCatching { cm?.unregisterNetworkCallback(callback) }
            runCatching { context.unregisterReceiver(rssi) }
            main.post { tm?.listen(signal, PhoneStateListener.LISTEN_NONE) }
        }
    }.flowOn(graph.env.dispatchers.main)

    private fun ipv4(lp: LinkProperties): List<ByteArray> =
        lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().map { it.address }

    private fun canReadPhoneState() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "Connectivity"
    }
}
