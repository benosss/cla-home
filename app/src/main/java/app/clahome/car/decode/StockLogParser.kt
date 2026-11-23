package app.clahome.car.decode

import app.clahome.core.ButtonState
import app.clahome.core.Climate
import app.clahome.core.InputKey

/**
 * Parses the stock launcher's decoded callback lines (`<<<onCarBaseInfo ...`, `listenlogread<<<onHandleIdriver ...`).
 * They are logged under the `listenlogread` tag or, for most callbacks, under
 * `com.touchus.benchilauncher.MainService` with a `listenlogread` prefix. Both forms are accepted.
 */
object StockLogParser {

    fun parse(message: String): StockLogEvent? {
        val start = message.indexOf("<<<")
        if (start < 0) return null
        var i = start + 3
        while (i < message.length && (message[i] == '\t' || message[i] == ' ')) i++
        var end = i
        while (end < message.length && message[end].isLetter()) end++
        val name = message.substring(i, end)
        val body = message.substring(end)
        return when (name) {
            "onCarBaseInfo" -> StockLogEvent.BaseInfo(fields(body))
            "onCarRunningInfo" -> StockLogEvent.RunningInfo(fields(body))
            "onAirInfo" -> airInfo(fields(body))
            "onOriginalCarView" -> originalView(body)
            "onShowOrHideCarLayer" -> value(body, "ECarLayer--")?.let { StockLogEvent.Layer(it) }
            "onHandleIdriver" -> key(body)
            "onWakeUp" -> StockLogEvent.Wake
            "onEnterStandbyMode" -> StockLogEvent.Standby
            "onCanboxInfo" -> body.substringAfter("info--", "").filter { it in ' '..'~' }.trim().takeIf { it.isNotEmpty() }
                ?.let { StockLogEvent.CanboxInfo(it.take(64)) }
            else -> null
        }
    }

    /**
     * The stock `recoverMedia` line, logged under the `ENTERACC` tag: `VariableManage.musicType = 5` → 5. Other
     * `ENTERACC` lines (`enterAcc ...`, `wakeUpFromAcc ...`) → null.
     */
    fun musicType(message: String): Int? {
        val text = message.trim()
        if (!text.startsWith(MUSIC_TYPE_PREFIX)) return null
        return text.substring(MUSIC_TYPE_PREFIX.length).trim().toIntOrNull()?.takeIf { it in 0..99 }
    }

    private const val MUSIC_TYPE_PREFIX = "VariableManage.musicType = "

    /** `Name [a=1, b=true, c=2.5]` → map. */
    internal fun fields(body: String): Map<String, String> {
        val open = body.indexOf('[')
        val close = body.lastIndexOf(']')
        if (open < 0 || close <= open) return emptyMap()
        val out = HashMap<String, String>()
        for (part in body.substring(open + 1, close).split(',')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            out[part.substring(0, eq).trim()] = part.substring(eq + 1).trim()
        }
        return out
    }

    private fun value(body: String, prefix: String): String? {
        val at = body.indexOf(prefix)
        if (at < 0) return null
        var end = at + prefix.length
        while (end < body.length && (body[end].isLetterOrDigit() || body[end] == '_')) end++
        return body.substring(at + prefix.length, end).takeIf { it.isNotEmpty() }
    }

    private fun key(body: String): StockLogEvent.Key? {
        val key = value(body, "EIdriverEnum--") ?: return null
        val state = value(body, "EBtnStateEnum--") ?: return null
        return StockLogEvent.Key(InputKey.fromLogName(key), ButtonState.fromLogName(state), key)
    }

    private fun originalView(body: String): StockLogEvent.OriginalView? {
        val original = value(body, "iOriginal--") ?: return null
        return StockLogEvent.OriginalView(source = value(body, "source--"), original = original == "true")
    }

    private fun airInfo(f: Map<String, String>): StockLogEvent.AirInfo? {
        val left = f["leftTemp"]?.toFloatOrNull() ?: return null
        val right = f["rightTemp"]?.toFloatOrNull() ?: return null
        return StockLogEvent.AirInfo(
            Climate(
                leftC = left,
                rightC = right,
                fan = (f["level"]?.toFloatOrNull() ?: 0f).toInt().coerceIn(0, 7),
                auto = f["iAuto1"] == "true" || f["iAuto2"] == "true",
                ac = f["iACOpen"] == "true",
                recirc = f["iInnerLoop"] == "true",
                defrost = f["iMaxFrontWind"] == "true",
                on = f["iAirOpen"] != "false",
            ),
        )
    }
}

sealed interface StockLogEvent {
    data class BaseInfo(val fields: Map<String, String>) : StockLogEvent
    data class RunningInfo(val fields: Map<String, String>) : StockLogEvent
    data class AirInfo(val climate: Climate) : StockLogEvent
    data class OriginalView(val source: String?, val original: Boolean) : StockLogEvent

    /** `ECarLayer` name: ANDROID, ORIGINAL, REVERSE, REVERSE_360, ... */
    data class Layer(val name: String) : StockLogEvent
    data class Key(val key: InputKey, val state: ButtonState, val raw: String) : StockLogEvent
    data object Wake : StockLogEvent
    data object Standby : StockLogEvent
    data class CanboxInfo(val text: String) : StockLogEvent {
        /** The stable first field (`LY-Benz-V242`); see [CanUpdate.Version]. */
        val model: String get() = text.substringBefore(',').trim()
    }
}
