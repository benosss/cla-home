package app.clahome.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Platform signals shared by the system area: Android screen state and default-network availability.
 * Callback-driven (no polling); each collector registers its own callback and unregisters on cancel.
 */
internal object DeviceSignals {

    /**
     * Android's interactive state (ACTION_SCREEN_ON / ACTION_SCREEN_OFF). The stock `main_close_screen` command
     * only switches the backlight through the MCU, so Android still reports interactive then.
     */
    fun screenOn(context: Context): Flow<Boolean> = callbackFlow {
        val pm = context.getSystemService(PowerManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_ON -> trySend(true)
                    Intent.ACTION_SCREEN_OFF -> trySend(false)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // Protected system broadcasts: only the system can send them.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        trySend(pm?.isInteractive != false)
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }.conflate().distinctUntilChanged()

    /**
     * The default network's handle while it has internet capability, else null. Tracks the network identity, so
     * a SIM -> Wi-Fi switch is seen as a change even when the callbacks for the old and new network interleave.
     */
    fun defaultNetwork(context: Context): Flow<Long?> = callbackFlow {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            trySend(0L) // Unknown: let the connection attempt decide.
            awaitClose { }
            return@callbackFlow
        }
        var current: Network? = null
        var internet = false
        fun emit() {
            trySend(current?.takeIf { internet }?.networkHandle)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                current = network
                internet = true
                emit()
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                current = network
                internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                emit()
            }

            override fun onLost(network: Network) {
                if (network == current) {
                    current = null
                    emit()
                }
            }
        }
        current = cm.activeNetwork
        internet = current != null
        emit()
        cm.registerDefaultNetworkCallback(callback)
        awaitClose { runCatching { cm.unregisterNetworkCallback(callback) } }
    }.conflate().distinctUntilChanged()
}
