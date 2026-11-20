package app.clahome.system

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.clahome.R
import app.clahome.appGraph
import app.clahome.core.AppServices
import app.clahome.core.HandoffReason
import app.clahome.core.StockEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the car pipeline (log reader, overlays, the Send-to-CLA relay) alive while Home
 * isn't visible, keeps the stock launcher's MainService running, and fires the Spotify handoff triggers:
 * network up (BOOT once, then NETWORK_UP), car start (MCU wakeUp), screen on, an Apple device on USB
 * (vendor 0x05AC), an iPhone over Android Bluetooth (ACL connected) and a phone connecting to the stock BT module.
 *
 * Power (docs/REQUIREMENTS.md H2): it follows Android's screen on/off and the MCU `wakeUp` /
 * `enterStandbyMode` broadcasts. While the screen is off or the unit is in standby the stock-launcher watchdog
 * sleeps; on every wake it re-checks that MainService runs. Work runs on Dispatchers.Default / IO, never on the
 * main thread. (On ACC off the stock MainService force-stops the recent tasks' packages, ours included; the
 * system restarts our HOME and this service with it.)
 */
class CarCoreService : LifecycleService() {

    private val graph: AppServices get() = appGraph
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var receiver: BroadcastReceiver? = null

    /** Android interactive state; the stock MCU backlight-off (`main_close_screen`) doesn't change it. */
    private val screenOn = MutableStateFlow(true)

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFICATION_ID, notification())
        appGraph.start()
        followScreen()
        watchStockLauncher()
        registerHandoffTriggers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        networkCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        receiver?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }

    private fun followScreen() {
        lifecycleScope.launch(Dispatchers.Default) {
            DeviceSignals.screenOn(this@CarCoreService).collect { screenOn.value = it }
        }
    }

    /**
     * MainService (CAN/MCU link, BT, radio) only starts from the stock `Launcher` activity, and nothing starts it
     * at boot now that we are HOME. While the unit is awake (screen on, no MCU standby): after a short grace (the
     * log reader needs a moment to see frames if MainService already runs), make sure it runs, then re-check once
     * a minute. [ensureRunning] does nothing while CAN frames flow and rate-limits the relaunch itself. Every
     * wake (screen on, or MCU wakeUp after standby) restarts the cycle, so the check runs again right after it.
     */
    private fun watchStockLauncher() {
        lifecycleScope.launch(Dispatchers.Default) {
            combine(screenOn, graph.stockEvents.status.map { it.standby }) { on, standby -> on && !standby }
                .distinctUntilChanged()
                .collectLatest { awake ->
                    if (!awake) return@collectLatest
                    delay(BOOT_GRACE_MS)
                    while (true) {
                        graph.stockLauncher.ensureRunning()
                        delay(WATCHDOG_MS)
                    }
                }
        }
    }

    private fun registerHandoffTriggers() {
        val spotify = graph.spotify
        if (!spotify.isConfigured) return

        val cm = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var validated = false
            private var first = true

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val now = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (now && !validated) {
                    spotify.trigger(if (first) HandoffReason.BOOT else HandoffReason.NETWORK_UP)
                    first = false
                }
                validated = now
            }

            override fun onLost(network: Network) {
                validated = false
            }
        }
        cm?.registerDefaultNetworkCallback(callback)
        networkCallback = callback

        // Protected system broadcasts: only the system can send them, so exporting the receiver is safe.
        val r = object : BroadcastReceiver() {
            // Android 9: BLUETOOTH (declared) covers getBluetoothClass; BLUETOOTH_CONNECT only exists from API 31.
            @SuppressLint("MissingPermission")
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        @Suppress("DEPRECATION")
                        val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                        if (device?.vendorId == APPLE_USB_VENDOR) spotify.trigger(HandoffReason.IPHONE_USB)
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        @Suppress("DEPRECATION")
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        val isPhone = runCatching { device?.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PHONE }
                            .getOrDefault(false)
                        if (isPhone) spotify.trigger(HandoffReason.IPHONE_BLUETOOTH)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        }
        ContextCompat.registerReceiver(this, r, filter, ContextCompat.RECEIVER_EXPORTED)
        receiver = r

        // The iPhone usually pairs with the stock BT module (not Android Bluetooth): its connect counts too.
        lifecycleScope.launch(Dispatchers.Default) {
            graph.calls.connectedPhone.map { it != null }.distinctUntilChanged().drop(1).collect { connected ->
                if (connected) spotify.trigger(HandoffReason.IPHONE_BLUETOOTH)
            }
        }

        // Car start without a cold boot (MCU wakeUp after standby) and screen wake: check the account again.
        // NETWORK_UP is the engine's rate-limited automatic reason (BOOT runs only once per process).
        lifecycleScope.launch(Dispatchers.Default) {
            graph.stockEvents.events.filter { it == StockEvent.Wake }.collect { spotify.trigger(HandoffReason.NETWORK_UP) }
        }
        lifecycleScope.launch(Dispatchers.Default) {
            screenOn.drop(1).filter { it }.collect { spotify.trigger(HandoffReason.NETWORK_UP) }
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL) == null) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.system_channel_name), NotificationManager.IMPORTANCE_MIN).apply {
                    setShowBadge(false)
                },
            )
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.system_ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.system_service_text))
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "CarCoreService"
        private const val CHANNEL = "car_core"
        private const val NOTIFICATION_ID = 1
        private const val APPLE_USB_VENDOR = 0x05AC
        private const val BOOT_GRACE_MS = 6_000L
        private const val WATCHDOG_MS = 60_000L

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, CarCoreService::class.java))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Could not start the service: ${e.javaClass.simpleName}")
            }
        }
    }
}
