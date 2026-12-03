package app.clahome.system.carplay

import android.content.Context

/**
 * ZLink's last session status, kept for the rest of this boot. The stock launcher force-stops CLA Home right after ACC
 * off and Android restarts it at once, so a fresh process must still know whether an iPhone session was connected
 * before it re-hides ZLink. A different boot id means a new boot: nothing saved counts.
 */
internal interface CarPlayStore {
    /** The session status saved earlier in boot [bootId]; null if nothing was saved in this boot (a new boot). */
    fun load(bootId: String): Boolean?

    fun save(bootId: String, connected: Boolean)
}

/** [CarPlayStore] in device-protected storage (works before unlock). Two small values, never anything personal. */
internal class DeviceCarPlayStore(context: Context) : CarPlayStore {
    private val prefs by lazy {
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    override fun load(bootId: String): Boolean? = runCatching {
        if (prefs.getString(KEY_BOOT_ID, null) == bootId && prefs.contains(KEY_CONNECTED)) prefs.getBoolean(KEY_CONNECTED, false) else null
    }.getOrNull()

    // commit(): the stock launcher force-stops us right after ACC off, an async write could be lost.
    override fun save(bootId: String, connected: Boolean) {
        runCatching { prefs.edit().putString(KEY_BOOT_ID, bootId).putBoolean(KEY_CONNECTED, connected).commit() }
    }

    private companion object {
        const val PREFS = "carplay"
        const val KEY_BOOT_ID = "boot_id"
        const val KEY_CONNECTED = "connected"
    }
}
