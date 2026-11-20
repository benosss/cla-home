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
}

/**
 * The time card's status row. Listens only while someone collects (WhileSubscribed): default network
 * callback, Wi-Fi RSSI broadcasts and the cellular signal listener, all callback-driven, no polling.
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
        var caps: NetworkCapabilities? = null
        var link: LinkProperties? = null
        var cellBars = 0

        fun emit() {
            val c = caps
            val s = when {
                c == null -> ConnectivityState()
                c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                    @Suppress("DEPRECATION")
                    val info = wifi?.connectionInfo
                    val ipv4 = link?.linkAddresses.orEmpty().map { it.address }.filterIsInstance<Inet4Address>().map { it.address }
                    @Suppress("DEPRECATION")
                    val bars = info?.rssi?.let { WifiManager.calculateSignalLevel(it, 5) } ?: 0
                    ConnectivityState(
                        kind = if (NetworkRules.isIphoneHotspot(ipv4, info?.ssid)) ConnectionKind.HOTSPOT else ConnectionKind.WIFI,
                        bars = bars.coerceIn(0, 4),
                        internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    )
                }
                c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> ConnectivityState(
                    kind = ConnectionKind.SIM,
                    generation = if (canReadPhoneState()) NetworkRules.generation(tm?.dataNetworkType ?: 0) else null,
                    bars = cellBars.coerceIn(0, 4),
                    internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                )
                else -> ConnectivityState(kind = ConnectionKind.OFFLINE)
            }
            trySend(s)
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) {
                caps = nc
                emit()
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                link = lp
                emit()
            }

            override fun onLost(network: Network) {
                caps = null
                link = null
                emit()
            }
        }
        // Protected system broadcast; the action is still checked, and the intent's extras are never read.
        val rssi = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == WifiManager.RSSI_CHANGED_ACTION) emit()
            }
        }
        val signal = object : PhoneStateListener() {
            override fun onSignalStrengthsChanged(ss: SignalStrength) {
                cellBars = ss.level
                emit()
            }
        }

        emit()
        // Callbacks on the main looper; each one is a tiny state update.
        cm?.registerDefaultNetworkCallback(callback, main)
        ContextCompat.registerReceiver(context, rssi, IntentFilter(WifiManager.RSSI_CHANGED_ACTION), ContextCompat.RECEIVER_EXPORTED)
        main.post { tm?.listen(signal, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS) }
        awaitClose {
            runCatching { cm?.unregisterNetworkCallback(callback) }
            runCatching { context.unregisterReceiver(rssi) }
            main.post { tm?.listen(signal, PhoneStateListener.LISTEN_NONE) }
        }
    }

    private fun canReadPhoneState() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
}
