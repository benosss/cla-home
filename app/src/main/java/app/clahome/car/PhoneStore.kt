package app.clahome.car

import android.content.Context

/**
 * The phone the stock BT module last said was connected: its name, the boot it was saved in ([BootId]) and when it
 * was last confirmed by a live BT line (elapsed realtime, ms; the pipeline's clock).
 */
data class SavedPhone(val name: String, val bootId: String, val confirmedAtMs: Long)

/**
 * Keeps [SavedPhone] across our own process restarts. The module logs its connect lines only when the phone connects,
 * and this unit's log ring is wiped every few minutes, so after a deploy, a crash or the stock launcher's force-stop
 * at ACC off the restarted process would otherwise show "No phone connected" until the phone reconnects.
 *
 * **Restore rule** ([isTrusted], applied by [CarLogPipeline] once, before the first line): the saved phone is shown
 * again only if it was saved in **this boot** and last **confirmed live within [MAX_AGE_MS]**. The record is
 * **cleared** on every disconnect line (`IA:`, `MG: ... UNCONNECT/INITIALIZING`, live or replayed) and on every ACC
 * standby (`onEnterStandbyMode`, live or replayed), and it is only written from live lines. Why this can't show
 * "connected" for long after the phone left: the car captures show the module logging `IA:` + `UNCONNECT` within a
 * second of every ACC off, and again (`IS:`, `IA:`) a few seconds after every wake, before any reconnect; a reboot
 * changes the boot id; and a phone that leaves while the car stays on logs `IA:` as soon as the link drops. So a
 * stale restore needs a disconnect that happened while our process was down *and* was wiped from the ring before we
 * restarted, and even then lasts only until the next wake, disconnect line or [MAX_AGE_MS] (whichever comes first).
 *
 * Both calls do disk I/O: never on the main thread.
 */
interface PhoneStore {
    fun load(): SavedPhone?

    fun save(saved: SavedPhone)

    fun clear()

    companion object {
        /** A saved phone not confirmed by a live BT line for this long is not restored (a long silent drive is rare). */
        const val MAX_AGE_MS = 4 * 60 * 60_000L

        /** A live confirmation re-saves the time at most this often (music lines arrive every few seconds). */
        const val REFRESH_MS = 5 * 60_000L

        fun isTrusted(saved: SavedPhone, bootId: String, nowMs: Long): Boolean =
            saved.bootId == bootId && nowMs >= saved.confirmedAtMs && nowMs - saved.confirmedAtMs <= MAX_AGE_MS
    }
}

/** `v1;bootId;confirmedAtMs;name` (the name last: it may contain ';'). */
internal object PhoneCodec {
    private const val VERSION = "v1"

    fun encode(s: SavedPhone): String = listOf(VERSION, s.bootId, s.confirmedAtMs.toString(), s.name).joinToString(";")

    fun decode(text: String?): SavedPhone? {
        val f = text?.takeIf { it.length <= 256 }?.split(';', limit = 4) ?: return null
        if (f.size != 4 || f[0] != VERSION || f[1].isEmpty()) return null
        val at = f[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val name = f[3].trim().takeIf { it.isNotEmpty() } ?: return null
        return SavedPhone(name, f[1], at)
    }
}

/**
 * [PhoneStore] in the app's device-protected storage (readable before unlock, like [DeviceClimateStore]). The name is
 * the phone's own Bluetooth name: private to the app, never logged, removed with the app.
 */
internal class DevicePhoneStore(context: Context) : PhoneStore {
    private val prefs by lazy {
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    override fun load(): SavedPhone? = runCatching { PhoneCodec.decode(prefs.getString(KEY_LAST, null)) }.getOrNull()

    override fun save(saved: SavedPhone) {
        runCatching { prefs.edit().putString(KEY_LAST, PhoneCodec.encode(saved)).apply() }
    }

    // commit(): a disconnect must not be lost to the force-stop that often follows it (ACC off).
    override fun clear() {
        runCatching { prefs.edit().remove(KEY_LAST).commit() }
    }

    private companion object {
        const val PREFS = "car_phone"
        const val KEY_LAST = "last"
    }
}
