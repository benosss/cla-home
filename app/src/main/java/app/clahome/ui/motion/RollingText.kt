package app.clahome.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density

/*
 * Rolling digits for slow values (docs/MOTION.md "Slow value changes", like iOS's numeric text): only the characters
 * that changed roll, up for an increase and down for a decrease, by 0.4 em, crossfading, on the smooth token.
 * Fixed-width figures ([tabular]: v2's system font with its tabular digits), so nothing beside them shifts.
 *
 * Pages decide what is slow (MOTION rule 9): never use this for a value that changes more than once a second
 * (speed, RPM, call timer seconds, progress). Those stay plain BasicText and snap.
 */

/** OpenType tabular figures: every digit has the same advance. */
private const val TNUM = "tnum"

/**
 * [this] style with fixed-width figures. v2 uses the system font (Roboto), whose digits are already tabular, so on
 * the unit this only makes the rule explicit: a rolling value never changes width as its digits change.
 */
fun TextStyle.tabular(): TextStyle = if (fontFeatureSettings == TNUM) this else copy(fontFeatureSettings = TNUM)

/** [style]'s font size in px (1 em), for motion measured in em (the digit roll, docs/MOTION.md). */
internal fun emPx(style: TextStyle, density: Density): Float = with(density) { style.fontSize.toPx() }

/** Which characters changed between two strings, and which way the value went. Pure and unit-tested. */
object RollingDiff {

    /**
     * The change from [old] to [new], with the two strings aligned at their right ends (so units digits line up
     * when a value gains or loses a digit). [Change.direction] is +1 for an increase, -1 for a decrease.
     */
    fun of(old: String, new: String, direction: Int? = null): Change {
        val shift = new.length - old.length
        val newChanged = BooleanArray(new.length) { i -> (i - shift) !in old.indices || old[i - shift] != new[i] }
        val oldChanged = BooleanArray(old.length) { j -> (j + shift) !in new.indices || new[j + shift] != old[j] }
        return Change(newChanged, oldChanged, direction ?: direction(old, new))
    }

    /**
     * +1 if [new] reads as a larger value than [old], -1 if smaller: the numbers in each are compared left to right
     * (so "12:59" to "13:00" and "21.5°" to "22°" are increases). Grouping commas are ignored. No numbers, or the
     * same ones: +1 (new content arrives from below, like iOS).
     */
    fun direction(old: String, new: String): Int {
        val a = numbers(old)
        val b = numbers(new)
        for (k in 0 until minOf(a.size, b.size)) {
            val c = b[k].compareTo(a[k])
            if (c != 0) return if (c > 0) 1 else -1
        }
        return if (b.size < a.size) -1 else 1
    }

    private val NUMBER = Regex("""(?<![\d.])-?\d+(?:\.\d+)?""")
    private val GROUPING = Regex("""(?<=\d),(?=\d{3}(?!\d))""")

    private fun numbers(s: String): List<Double> =
        NUMBER.findAll(s.replace(GROUPING, "")).mapNotNull { it.value.toDoubleOrNull() }.toList()

    /** Per character of the new text and of the old text: did it change? [direction]: +1 up, -1 down. */
    class Change(val newChanged: BooleanArray, val oldChanged: BooleanArray, val direction: Int) {
        val any: Boolean get() = newChanged.any { it } || oldChanged.any { it }
    }
}

/**
 * [text] in [style] with fixed-width figures; when it changes, only the changed characters roll (up if the value
 * went up, down if it went down, [direction] overrides the guess) by 0.4 em and crossfade, on the smooth token.
 * Interruptible (MOTION principle 2): a value that changes again mid-roll rolls on from what is on screen, so a
 * half-rolled digit never snaps back to rest and rolls again (the climate set point under quick rocker taps). The roll
 * starts one frame ahead. Reduce motion: a crossfade in place. Tests: the new text at once. The roll is drawn from the
 * text layouts with per-character clips and offsets, so a running roll redraws without recomposing or relaying out.
 * Reads like a text to tests and accessibility. Single line; its width follows the text.
 */
@Composable
fun RollingText(text: String, style: TextStyle, modifier: Modifier = Modifier, direction: Int? = null) {
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val layout = remember(text, style, density) { measurer.measure(AnnotatedString(text), style.tabular(), softWrap = false, maxLines = 1) }
    val rollPx = emPx(style, density) * Distances.DIGIT_ROLL_EM
    val travel = if (motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING) rollPx else 0f
    val progress = remember { Animatable(1f, Thresholds.PROGRESS) }
    val shown = remember { arrayOfNulls<RollFrame>(1) }
    val frame = remember(text, layout) {
        val target = RollTarget(text, layout, layout.size.width.toFloat())
        val previous = shown[0]
        if (previous == null || motion.mode == MotionMode.NONE || previous.new.text == text) {
            RollFrame.rest(target)
        } else {
            // Where the running roll is now (not a read that recomposes: only this frame's starting point).
            val q = if (previous.started) Snapshot.withoutReadObservation { progress.value } else 0f
            RollFrame.next(previous, q, target, direction, travel)
        }
    }
    SideEffect { shown[0] = frame }
    LaunchedEffect(frame) {
        if (!frame.rolls) {
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        frame.started = true
        progress.glideTo(1f, motion.fade(Springs.Smooth), 0f, interrupted = false)
    }
    Spacer(
        modifier
            .semantics {
                this.text = AnnotatedString(text)
                getTextLayoutResult { it.add(layout) }
            }
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = layout.size.width, maxWidth = layout.size.width, minHeight = layout.size.height, maxHeight = layout.size.height))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .drawBehind {
                val p = if (frame.started) progress.value else 0f
                drawRoll(frame, p)
            },
    )
}

/**
 * A number shown with [format] that rolls when it changes: up when [value] grows, down when it shrinks. Same rules
 * as [RollingText] (slow values only).
 */
@Composable
fun <T : Comparable<T>> RollingNumber(value: T, style: TextStyle, modifier: Modifier = Modifier, format: (T) -> String = { it.toString() }) {
    val last = remember { mutableListOf(value) }
    val direction = remember(value) { if (value < last[0]) -1 else 1 }
    SideEffect { last[0] = value }
    RollingText(format(value), style, modifier, direction)
}

/** One text as the roll draws it. [layout] is null only in the unit tests of the roll's plan. */
internal class RollTarget(val text: String, val layout: TextLayoutResult?, val width: Float) {
    /** Each character's box, from the layout (letter spacing included). */
    val boxes: List<Rect> by lazy { val l = checkNotNull(layout); text.indices.map { l.getBoundingBox(it) } }
}

/**
 * One rolling character: character [index] of [target], drawn [dx] to the right (texts are right-aligned), going from
 * offset [fromY] and alpha [fromA] to [toY] / [toA] as the roll's progress goes from 0 to 1.
 */
internal class RollGlyph(val target: RollTarget, val index: Int, val dx: Float, val fromY: Float, val fromA: Float, val toY: Float, val toA: Float) {
    fun y(p: Float): Float = fromY + (toY - fromY) * p
    fun alpha(p: Float): Float = (fromA + (toA - fromA) * p).coerceIn(0f, 1f)
}

/**
 * What a roll draws: the new text's characters that stand still ([still]) and the [glyphs] that move: the new text's
 * changed characters arriving, and the leaving ones (from the previous text, and from older ones still fading out when
 * the value changed mid-roll). Every glyph starts where it is on screen, so a change mid-roll never jumps.
 */
@Stable
internal class RollFrame(val new: RollTarget, val still: BooleanArray, val glyphs: List<RollGlyph>) {
    /** Set when the roll's animation has started; until then its progress is 0 (what is on screen). */
    var started by mutableStateOf(false)

    val rolls: Boolean get() = glyphs.isNotEmpty()

    companion object {
        /** Below this alpha a leaving glyph is dropped when the value changes again. */
        private const val GONE = 0.01f

        /** [target] at rest: nothing moves. */
        fun rest(target: RollTarget) = RollFrame(target, BooleanArray(target.text.length) { true }, emptyList())

        /**
         * The roll from [previous], seen at its progress [q], to [target]. [direction] overrides the guess (+1 up,
         * -1 down); [shiftPx] is the roll's travel (0: a crossfade). Pure.
         */
        fun next(previous: RollFrame, q: Float, target: RollTarget, direction: Int?, shiftPx: Float): RollFrame {
            val old = previous.new
            val change = RollingDiff.of(old.text, target.text, direction)
            if (!change.any) return rest(target)
            val shift = shiftPx * change.direction
            val live = q < 1f
            // The previous roll's arriving characters, as they are now (null: at rest).
            val arriving = arrayOfNulls<RollGlyph>(old.text.length)
            if (live) previous.glyphs.forEach { if (it.target === old) arriving[it.index] = it }
            val lengthShift = target.text.length - old.text.length
            val dx = target.width - old.width
            val still = BooleanArray(target.text.length)
            val glyphs = ArrayList<RollGlyph>()
            for (i in target.text.indices) {
                val g = arriving.getOrNull(i - lengthShift)
                when {
                    change.newChanged[i] -> glyphs += RollGlyph(target, i, 0f, shift, 0f, 0f, 1f)
                    // The same character, still arriving: it carries on from where it is.
                    g != null -> glyphs += RollGlyph(target, i, 0f, g.y(q), g.alpha(q), 0f, 1f)
                    else -> still[i] = true
                }
            }
            for (j in old.text.indices) {
                if (!change.oldChanged[j]) continue
                val g = arriving[j]
                val fromY = g?.y(q) ?: 0f
                val fromA = g?.alpha(q) ?: 1f
                if (fromA > GONE) glyphs += RollGlyph(old, j, dx, fromY, fromA, -shift, 0f)
            }
            // Older characters still on their way out keep going.
            if (live) {
                previous.glyphs.forEach { g ->
                    if (g.target === old) return@forEach
                    val a = g.alpha(q)
                    if (a > GONE) glyphs += RollGlyph(g.target, g.index, g.dx + dx, g.y(q), a, g.toY, 0f)
                }
            }
            return RollFrame(target, still, glyphs)
        }
    }
}

private fun DrawScope.drawRoll(frame: RollFrame, p: Float) {
    val new = frame.new
    val layout = new.layout ?: return
    if (!frame.rolls || p >= 1f) {
        drawText(layout)
        return
    }
    val h = size.height
    new.boxes.forEachIndexed { i, box ->
        if (frame.still[i]) clipRect(box.left, -h, box.right, 2 * h) { drawText(layout) }
    }
    for (g in frame.glyphs) {
        val a = g.alpha(p)
        if (a <= 0f) continue
        val glyphLayout = g.target.layout ?: continue
        val box = g.target.boxes[g.index]
        clipRect(box.left + g.dx, -h, box.right + g.dx, 2 * h) {
            translate(left = g.dx, top = g.y(p)) { drawText(glyphLayout, alpha = a) }
        }
    }
}
