package app.clahome.system

import app.clahome.core.Maneuver
import app.clahome.core.NextTurn

/**
 * Best-effort parse of Waze's ongoing navigation notification (title/text, e.g. "Turn right" / "300 m · Main St"
 * or "In 300 m, turn right onto Main St"). The exact format is not verified on the car; anything without a
 * distance is ignored so the chip never shows nonsense.
 */
object NextTurnParser {
    private val distance = Regex("""(\d+(?:[.,]\d+)?)\s?(km|m|mi|ft|yd)\b""", RegexOption.IGNORE_CASE)
    private val street = Regex("""\b(?:onto|on to|towards|toward|into|on)\s+(.+)$""", RegexOption.IGNORE_CASE)

    fun parse(title: CharSequence?, text: CharSequence?, nowMs: Long): NextTurn? {
        val parts = listOfNotNull(title?.toString(), text?.toString()).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val all = parts.joinToString(" · ")
        val d = distance.find(all) ?: return null
        val label = "${d.groupValues[1]} ${d.groupValues[2].lowercase()}"
        val streetName = street.find(all.substring(d.range.last + 1))?.groupValues?.get(1)
            ?: parts.flatMap { it.split('·', '•', '|') }.map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !distance.containsMatchIn(it) && maneuver(it) == Maneuver.UNKNOWN }
        return NextTurn(maneuver(all), label, streetName?.trim()?.trimEnd('.', ',')?.take(60), nowMs)
    }

    /**
     * The manoeuvre named in [s]. A motorway exit takes its side from the text ("Exit left", "Keep left to take the
     * exit": a slight left); [Maneuver.EXIT] is kept for an exit with no side given. In the UK exits are usually on
     * the left, so the chip never draws a bare exit as a right turn.
     */
    fun maneuver(s: String): Maneuver {
        val t = s.lowercase()
        return when {
            "u-turn" in t || "u turn" in t || "make a u" in t -> Maneuver.U_TURN
            "roundabout" in t -> Maneuver.ROUNDABOUT
            "arriv" in t || "destination" in t -> Maneuver.ARRIVE
            "exit" in t && "left" in t -> Maneuver.SLIGHT_LEFT
            "exit" in t && "right" in t -> Maneuver.SLIGHT_RIGHT
            "exit" in t -> Maneuver.EXIT
            "sharp left" in t -> Maneuver.SHARP_LEFT
            "sharp right" in t -> Maneuver.SHARP_RIGHT
            "slight left" in t || "keep left" in t || "bear left" in t -> Maneuver.SLIGHT_LEFT
            "slight right" in t || "keep right" in t || "bear right" in t -> Maneuver.SLIGHT_RIGHT
            "left" in t -> Maneuver.LEFT
            "right" in t -> Maneuver.RIGHT
            "straight" in t || "continue" in t || "head " in t -> Maneuver.STRAIGHT
            else -> Maneuver.UNKNOWN
        }
    }
}
