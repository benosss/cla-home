package app.clahome.core

import android.content.Intent
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Package names of apps on the head unit. */
object Packages {
    const val SELF = "app.clahome"
    const val STOCK_LAUNCHER = "com.touchus.benchilauncher"
    const val WAZE = "com.waze"
    const val SPOTIFY = "com.spotify.music"
    const val YT_MUSIC = "com.google.android.apps.youtube.music"
    const val GOOGLE_MAPS = "com.google.android.apps.maps"
    const val PLAY_STORE = "com.android.vending"
    const val ZLINK = "com.zjinnova.zlink"

    /**
     * Pseudo package for Bluetooth audio from the phone, which plays through the stock BT module (not an
     * Android media session). `MediaState.appPackage` carries it while BT audio is the active source;
     * `MediaRepository.openApp(BT_AUDIO)` opens the stock BT music screen.
     */
    const val BT_AUDIO = "app.clahome.source.bluetooth"
}

/**
 * Remote-control commands understood by the stock launcher's exported ChangeMenuReceiver:
 * broadcast [ACTION] with string extra [EXTRA_POS] = [pos].
 */
enum class StockMenu(val pos: String) {
    ORIGINAL("main_original"),
    RADIO("main_radio"),
    PHONE("main_phone"),
    BT_MUSIC("media_bluetoothmusic"),
    INSTRUMENT("main_instrument"),
    SETTINGS("main_setting"),
    OPEN_360("open360"),
    CAMERA_LEFT("360left"),
    CAMERA_RIGHT("360right"),
    CAMERA_REAR("360back"),
    CAMERA_FRONT("360qian"),
    CLOSE_360("close360"),
    CLOSE_SCREEN("main_close_screen"),
    OPEN_SCREEN("main_open_screen"),
    ;

    companion object {
        const val ACTION = "com.unibroad.menu.changeMenu"
        const val EXTRA_POS = "pos"
    }
}

enum class CameraView(val menu: StockMenu) {
    DEFAULT(StockMenu.OPEN_360),
    FRONT(StockMenu.CAMERA_FRONT),
    LEFT(StockMenu.CAMERA_LEFT),
    RIGHT(StockMenu.CAMERA_RIGHT),
    REAR(StockMenu.CAMERA_REAR),
}

/** Commands to the stock launcher, which keeps running the MCU/CAN link, radio and BT. */
interface StockLauncher {
    fun changeMenu(menu: StockMenu)

    /** Make sure the stock process and its MainService are running (called at boot and periodically). */
    fun ensureRunning()

    fun openOriginalScreen() = changeMenu(StockMenu.ORIGINAL)

    fun open360(view: CameraView = CameraView.DEFAULT) = changeMenu(view.menu)

    fun close360() = changeMenu(StockMenu.CLOSE_360)

    fun closeScreen() = changeMenu(StockMenu.CLOSE_SCREEN)

    fun openPhone() = changeMenu(StockMenu.PHONE)

    fun openBtMusic() = changeMenu(StockMenu.BT_MUSIC)

    fun openSettings() = changeMenu(StockMenu.SETTINGS)
}

/** Parsed stock broadcasts. Built only from known actions and string extras (the input is untrusted). */
sealed interface StockEvent {
    /** `com.unibroad.mcu.wakeUp`: ACC on. */
    data object Wake : StockEvent

    /** `com.unibroad.mcu.enterStandbyMode`: ACC off. Pause everything. */
    data object Standby : StockEvent

    /** `com.zjinnova.zlink` status (CONNECTED, DISCONNECT, ENTER, EXIT, MAIN_PAGE_SHOW, MAIN_PAGE_HIDDEN, ...). */
    data class Zlink(val status: String, val phoneMode: String?) : StockEvent

    /**
     * The stock launcher's `recoverMedia` ran (its live `ENTERACC: VariableManage.musicType = N` line), at boot and
     * about 1.5 s after each wake. [musicType] [THIRD_PARTY_APP] means music was playing at the last ACC off and it is
     * now reopening its last media app (`startAppByPkg`) full screen, in front of us (car test 2026-11-23).
     */
    data class MediaRestore(val musicType: Int) : StockEvent {
        companion object {
            const val THIRD_PARTY_APP = 5
        }
    }

    companion object {
        const val ACTION_WAKE = "com.unibroad.mcu.wakeUp"
        const val ACTION_STANDBY = "com.unibroad.mcu.enterStandbyMode"
        const val ACTION_ZLINK = "com.zjinnova.zlink"

        /**
         * Required from senders of the MCU actions (I2): a signature-level platform permission. The stock launcher
         * sends them from the system uid, which holds every permission; another app can't.
         */
        const val MCU_SENDER_PERMISSION = "android.permission.INTERNAL_SYSTEM_WINDOW"
    }
}

data class StockStatus(
    val standby: Boolean = false,
    val zlinkStatus: String? = null,
    val zlinkPhoneMode: String? = null,
    /**
     * [standby] has been rebuilt after a process start (from the stock launcher's log, or the value saved earlier in
     * this boot). Until then [standby] is only a default: automatic actions that must not run in standby (the
     * Spotify handoff) wait for this, briefly. The stock launcher force-stops us at ACC off and Android restarts our
     * HOME at once, so a fresh process is often a process in standby.
     */
    val restored: Boolean = false,
    /**
     * The ACC state saved earlier in this boot, read when this process started, was standby: the stock launcher
     * force-stopped us at an ACC off and no wake has reached a running process of ours since. The standby recovery's
     * process-start check needs this evidence, so a crash or restart while the car is simply awake never counts as a
     * wake.
     */
    val standbyBeforeStart: Boolean = false,
)

/**
 * Stock MCU and ZLink broadcasts. Implementations register a runtime receiver for the
 * [StockEvent] actions (manifest receivers in a targetSdk 28 app don't get implicit broadcasts);
 * the manifest StockEventsReceiver forwards to [onBroadcast] too, for whatever reaches it.
 */
interface StockEventSource {
    val events: SharedFlow<StockEvent>
    val status: StateFlow<StockStatus>

    /** Feed a raw, UNTRUSTED broadcast. Unknown actions and malformed extras are ignored. */
    fun onBroadcast(intent: Intent)
}
