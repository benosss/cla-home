package app.clahome.car

import android.content.Context
import app.clahome.core.Climate

/**
 * The last climate state the car reported, and when it was saved (wall clock, ms). The CAN box sends the climate
 * frame (0x03) only when something on the panel changes, so after an app restart nothing may arrive for as long as
 * the car is parked; the saved state shows meanwhile (B7). It is the car's last report, not a guess.
 */
data class SavedClimate(val climate: Climate, val savedAtMs: Long)

/** Keeps [SavedClimate] across process restarts and reboots. Both calls do disk I/O: never on the main thread. */
interface ClimateStore {
    /** The saved state, or null if the car never reported one (or the saved data is unreadable). */
    fun load(): SavedClimate?

    fun save(saved: SavedClimate)
}

/**
 * One line of text per saved state, versioned so a future format can't be misread:
 * `v1;left;right;fan;auto;ac;recirc;defrost;on;savedAtMs` (temperatures as Kotlin floats, flags 0/1).
 */
internal object ClimateCodec {
    private const val VERSION = "v1"
    private const val FIELDS = 10

    fun encode(s: SavedClimate): String = with(s.climate) {
        listOf(
            VERSION,
            leftC.toString(),
            rightC.toString(),
            fan.toString(),
            auto.bit(),
            ac.bit(),
            recirc.bit(),
            defrost.bit(),
            on.bit(),
            s.savedAtMs.toString(),
        ).joinToString(";")
    }

    /** Null for anything that isn't exactly a v1 record with plausible values. */
    fun decode(text: String?): SavedClimate? {
        val f = text?.takeIf { it.length <= 128 }?.split(';') ?: return null
        if (f.size != FIELDS || f[0] != VERSION) return null
        val left = f[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val right = f[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val fan = f[3].toIntOrNull()?.takeIf { it in 0..7 } ?: return null
        val flags = (4..8).map { f[it].flag() ?: return null }
        val savedAt = f[9].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        return SavedClimate(
            Climate(left, right, fan, auto = flags[0], ac = flags[1], recirc = flags[2], defrost = flags[3], on = flags[4]),
            savedAt,
        )
    }

    private fun Boolean.bit() = if (this) "1" else "0"

    private fun String.flag(): Boolean? = when (this) {
        "1" -> true
        "0" -> false
        else -> null
    }
}

/**
 * [ClimateStore] in the app's device-protected storage, so it is readable before the user unlocks (the head unit
 * boots straight into us). Private to the app; holds no personal data. Removed with the app (rollback).
 */
internal class DeviceClimateStore(context: Context) : ClimateStore {
    private val prefs by lazy {
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    override fun load(): SavedClimate? = runCatching { ClimateCodec.decode(prefs.getString(KEY_LAST, null)) }.getOrNull()

    // apply(): climate changes are rare (the driver uses the panel), and losing the very last one at a force-stop only
    // means showing the one before it.
    override fun save(saved: SavedClimate) {
        runCatching { prefs.edit().putString(KEY_LAST, ClimateCodec.encode(saved)).apply() }
    }

    private companion object {
        const val PREFS = "car_climate"
        const val KEY_LAST = "last"
    }
}
