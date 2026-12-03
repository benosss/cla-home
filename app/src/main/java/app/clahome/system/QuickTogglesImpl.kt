package app.clahome.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.clahome.core.AppServices
import app.clahome.core.QuickControlsState
import app.clahome.core.QuickToggleAction
import app.clahome.core.QuickToggleKind
import app.clahome.core.QuickToggleState
import app.clahome.core.QuickToggles
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the system says about the radios, read in one go (see [QuickToggleRules]). */
internal data class RadioSnapshot(
    val wifiPresent: Boolean = true,
    /** WifiManager.WIFI_STATE_*. */
    val wifiState: Int = WifiManager.WIFI_STATE_UNKNOWN,
    /** The unit's own Wi-Fi hotspot (tethering) is on: Android 9 then refuses Wi-Fi switching from apps. */
    val hotspotOn: Boolean = false,
    val airplaneOn: Boolean = false,
    val telephonyPresent: Boolean = true,
    /** TelephonyManager.SIM_STATE_*. */
    val simState: Int = TelephonyManager.SIM_STATE_UNKNOWN,
    /** The user's mobile-data switch; null when it can't be read. */
    val dataEnabled: Boolean? = null,
    /** MODIFY_PHONE_STATE is granted (signature|privileged: whitelisted in the privapp XML). */
    val mayChangeData: Boolean = false,
)

/** What the phone side looks like, from the stock Bluetooth module (via the car area) and the driving state. */
internal data class PhoneSide(
    val phoneName: String? = null,
    val moving: Boolean = false,
    val inCall: Boolean = false,
)

/** Pure state rules for the quick-controls panel, unit-tested. */
internal object QuickToggleRules {
    /** A failed switch says so for this long. */
    const val FAILURE_NOTE_MS = 5_000L

    fun state(radio: RadioSnapshot, phone: PhoneSide, failed: Set<QuickToggleKind> = emptySet()) = QuickControlsState(
        wifi = wifi(radio, QuickToggleKind.WIFI in failed),
        mobileData = mobileData(radio, QuickToggleKind.MOBILE_DATA in failed),
        phoneBluetooth = phoneBluetooth(phone),
    )

    fun wifi(r: RadioSnapshot, failed: Boolean = false): QuickToggleState {
        val kind = QuickToggleKind.WIFI
        val on = when (r.wifiState) {
            WifiManager.WIFI_STATE_ENABLED, WifiManager.WIFI_STATE_ENABLING -> true
            WifiManager.WIFI_STATE_DISABLED, WifiManager.WIFI_STATE_DISABLING -> false
            else -> null
        }
        return when {
            !r.wifiPresent -> QuickToggleState(kind, on = null, enabled = false, detail = "No Wi-Fi on this unit")
            // Android 9 lets only Settings switch Wi-Fi in airplane mode or while the hotspot is on.
            r.airplaneOn -> QuickToggleState(kind, on = on, enabled = false, detail = "Airplane mode is on")
            r.hotspotOn -> QuickToggleState(kind, on = on, enabled = false, detail = "Wi-Fi hotspot is on")
            r.wifiState == WifiManager.WIFI_STATE_ENABLING -> QuickToggleState(kind, on = true, busy = true, detail = "Turning on…")
            r.wifiState == WifiManager.WIFI_STATE_DISABLING -> QuickToggleState(kind, on = false, busy = true, detail = "Turning off…")
            failed -> QuickToggleState(kind, on = on, detail = "Couldn't switch Wi-Fi")
            else -> QuickToggleState(kind, on = on, detail = onOff(on))
        }
    }

    fun mobileData(r: RadioSnapshot, failed: Boolean = false): QuickToggleState {
        val kind = QuickToggleKind.MOBILE_DATA
        val on = r.dataEnabled
        return when {
            !r.telephonyPresent -> QuickToggleState(kind, on = null, enabled = false, detail = "No mobile data on this unit")
            r.simState == TelephonyManager.SIM_STATE_ABSENT -> QuickToggleState(kind, on = null, enabled = false, detail = "No SIM")
            r.simState == TelephonyManager.SIM_STATE_PIN_REQUIRED || r.simState == TelephonyManager.SIM_STATE_PUK_REQUIRED ||
                r.simState == TelephonyManager.SIM_STATE_NETWORK_LOCKED ->
                QuickToggleState(kind, on = null, enabled = false, detail = "SIM is locked")
            r.simState != TelephonyManager.SIM_STATE_READY -> QuickToggleState(kind, on = on, enabled = false, detail = "SIM not ready")
            r.airplaneOn -> QuickToggleState(kind, on = on, enabled = false, detail = "Airplane mode is on")
            // A /data update can't gain a privileged permission its /system copy didn't have: deploy/install.sh can.
            !r.mayChangeData -> QuickToggleState(kind, on = on, enabled = false, detail = "Needs deploy/install.sh")
            failed -> QuickToggleState(kind, on = on, detail = "Couldn't switch mobile data")
            else -> QuickToggleState(kind, on = on, detail = onOff(on))
        }
    }

    /**
     * The phone's Bluetooth is the stock Bluetooth module, not Android's (which the stock launcher keeps off): only
     * the stock phone screen can connect or disconnect it, so the control opens that screen. That screen stays
     * locked while moving, except during a call (A12).
     */
    fun phoneBluetooth(p: PhoneSide): QuickToggleState {
        val kind = QuickToggleKind.PHONE_BLUETOOTH
        val action = QuickToggleAction.OPEN_STOCK_SCREEN
        val connected = p.phoneName != null
        return if (p.moving && !p.inCall) {
            QuickToggleState(kind, on = connected, enabled = false, detail = "When parked", action = action, lockedWhileMoving = true)
        } else {
            QuickToggleState(kind, on = connected, detail = if (connected) "${p.phoneName} connected" else "No phone connected", action = action)
        }
    }

    /** The switch a tap asks for: the opposite of what is shown; unknown counts as off. */
    fun target(state: QuickToggleState): Boolean = state.on != true

    private fun onOff(on: Boolean?) = when (on) {
        true -> "On"
        false -> "Off"
        null -> "Unknown"
    }
}

/**
 * [QuickToggles] on the unit: Wi-Fi through WifiManager.setWifiEnabled (CHANGE_WIFI_STATE, normal), mobile data
 * through TelephonyManager.setDataEnabled (MODIFY_PHONE_STATE, signature|privileged: in the privapp whitelist), and
 * the phone's Bluetooth through the stock phone screen. The state is read only while the panel is open
 * (WhileSubscribed), from system broadcasts and settings observers: no polling.
 */
internal class QuickTogglesImpl(private val graph: AppServices) : QuickToggles {

    private val context: Context = graph.env.context
    private val failed = MutableStateFlow<Set<QuickToggleKind>>(emptySet())
    private val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val failureJobs = HashMap<QuickToggleKind, Job>()

    override val state: StateFlow<QuickControlsState> by lazy {
        val phone = combine(
            graph.calls.connectedPhone,
            graph.driving.state.map { it.moving }.distinctUntilChanged(),
            graph.calls.state.map { it.isActive }.distinctUntilChanged(),
        ) { name, moving, inCall -> PhoneSide(name, moving, inCall) }
        combine(radios(), phone, failed) { r, p, f -> QuickToggleRules.state(r, p, f) }
            .distinctUntilChanged()
            .stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), QuickControlsState.Unavailable)
    }

    override fun toggle(kind: QuickToggleKind) {
        val current = state.value.all.first { it.kind == kind }
        if (!current.enabled || current.busy) return
        when (kind) {
            QuickToggleKind.PHONE_BLUETOOTH -> {
                Log.i(TAG, "Quick controls: opening the stock phone screen (phone Bluetooth)")
                graph.stockLauncher.openPhone()
            }
            QuickToggleKind.WIFI -> switch(kind, QuickToggleRules.target(current)) { on -> setWifi(on) }
            QuickToggleKind.MOBILE_DATA -> switch(kind, QuickToggleRules.target(current)) { on -> setMobileData(on) }
        }
    }

    /** Off the main thread (binder calls); a refusal shows "Couldn't switch" for a few seconds. */
    private fun switch(kind: QuickToggleKind, on: Boolean, action: (Boolean) -> Boolean) {
        graph.env.scope.launch(graph.env.dispatchers.io) {
            Log.i(TAG, "Quick controls: ${kind.name} ${if (on) "on" else "off"}")
            val ok = try {
                action(on)
            } catch (e: SecurityException) {
                Log.w(TAG, "Quick controls: ${kind.name} not allowed (${e.javaClass.simpleName})")
                false
            } catch (e: RuntimeException) {
                Log.w(TAG, "Quick controls: ${kind.name} failed (${e.javaClass.simpleName})")
                false
            }
            if (!ok) {
                Log.w(TAG, "Quick controls: ${kind.name} switch refused")
                noteFailure(kind)
            }
            refresh.tryEmit(Unit)
        }
    }

    private fun noteFailure(kind: QuickToggleKind) {
        failed.update { it + kind }
        synchronized(failureJobs) {
            failureJobs.remove(kind)?.cancel()
            failureJobs[kind] = graph.env.scope.launch {
                delay(QuickToggleRules.FAILURE_NOTE_MS)
                failed.update { it - kind }
            }
        }
    }

    // setWifiEnabled is deprecated from API 29 only; this unit is API 28 and the app is a system app.
    @Suppress("DEPRECATION")
    private fun setWifi(on: Boolean): Boolean = wifiManager()?.setWifiEnabled(on) ?: false

    // MODIFY_PHONE_STATE is declared (signature|privileged, whitelisted); a missing grant throws SecurityException.
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun setMobileData(on: Boolean): Boolean {
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return false
        tm.setDataEnabled(on)
        return true
    }

    /** Every event that can change what the panel shows, then a fresh read off the main thread. */
    private fun radios(): Flow<RadioSnapshot> =
        merge(systemEvents(), refresh)
            .onStart { emit(Unit) }
            .conflate()
            .map { read() }
            .distinctUntilChanged()
            .flowOn(graph.env.dispatchers.io)

    /** Protected system broadcasts and the settings that hold the switches; registered on the main looper. */
    private fun systemEvents(): Flow<Unit> = callbackFlow {
        val main = Handler(Looper.getMainLooper())
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action in ACTIONS) trySend(Unit)
            }
        }
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply { ACTIONS.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val resolver = context.contentResolver
        val subId = SubscriptionManager.getDefaultDataSubscriptionId()
        val keys = listOfNotNull(MOBILE_DATA, if (subId >= 0) "$MOBILE_DATA$subId" else null, Settings.Global.AIRPLANE_MODE_ON)
        keys.forEach { resolver.registerContentObserver(Settings.Global.getUriFor(it), false, observer) }
        awaitClose {
            runCatching { context.unregisterReceiver(receiver) }
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }.flowOn(graph.env.dispatchers.main)

    // isDataEnabled needs ACCESS_NETWORK_STATE (declared) on Android 9.
    @SuppressLint("MissingPermission")
    private fun read(): RadioSnapshot {
        val wifi = wifiManager()
        val tm = context.getSystemService(TelephonyManager::class.java)
        val telephony = tm != null && context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        return RadioSnapshot(
            wifiPresent = wifi != null,
            wifiState = wifi?.let { runCatching { it.wifiState }.getOrNull() } ?: WifiManager.WIFI_STATE_UNKNOWN,
            hotspotOn = wifi?.let(::isHotspotOn) ?: false,
            airplaneOn = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1,
            telephonyPresent = telephony,
            simState = if (telephony) runCatching { tm!!.simState }.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN) else TelephonyManager.SIM_STATE_UNKNOWN,
            dataEnabled = if (telephony) runCatching { tm!!.isDataEnabled }.getOrNull() else null,
            mayChangeData = ContextCompat.checkSelfPermission(context, Manifest.permission.MODIFY_PHONE_STATE) == PackageManager.PERMISSION_GRANTED,
        )
    }

    private fun wifiManager(): WifiManager? = context.applicationContext.getSystemService(WifiManager::class.java)

    /** `WifiManager.isWifiApEnabled()` is hidden (system API) on Android 9; a platform-signed app may call it. */
    private fun isHotspotOn(wifi: WifiManager): Boolean = try {
        WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wifi) as? Boolean ?: false
    } catch (e: ReflectiveOperationException) {
        false
    } catch (e: RuntimeException) {
        false
    }

    private companion object {
        const val TAG = "QuickControls"
        const val MOBILE_DATA = "mobile_data"
        const val ACTION_SIM_STATE_CHANGED = "android.intent.action.SIM_STATE_CHANGED"
        const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        val ACTIONS = setOf(
            WifiManager.WIFI_STATE_CHANGED_ACTION,
            ACTION_WIFI_AP_STATE_CHANGED,
            ACTION_SIM_STATE_CHANGED,
            Intent.ACTION_AIRPLANE_MODE_CHANGED,
        )
    }
}
