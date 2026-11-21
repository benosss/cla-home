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
 * Reduce motion: a crossfade in place. Tests: the new text at once. The roll is drawn from two text layouts with
 * per-character clips and offsets, so a running roll redraws without recomposing or relaying out.
 * Reads like a text to tests and accessibility. Single line; its width follows the text.
 */
@Composable
fun RollingText(text: String, style: TextStyle, modifier: Modifier = Modifier, direction: Int? = null) {
    val motion = LocalMotion.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val layout = remember(text, style, density) { measurer.measure(AnnotatedString(text), style.tabular(), softWrap = false, maxLines = 1) }
    val shown = remember { arrayOfNulls<RollTarget>(1) }
    val frame = remember(text, layout) {
        val old = shown[0]?.takeIf { motion.mode != MotionMode.NONE && it.text != text }
        RollFrame(old, RollTarget(text, layout), old?.let { RollingDiff.of(it.text, text, direction) })
    }
    SideEffect { shown[0] = frame.new }
    val progress = remember { Animatable(1f, Thresholds.PROGRESS) }
    LaunchedEffect(frame) {
        if (frame.old == null || frame.change?.any != true) {
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        frame.started = true
        progress.animateTo(1f, motion.fade(Springs.Smooth))
    }
    val rollPx = emPx(style, density) * Distances.DIGIT_ROLL_EM
    val travel = if (motion.mode == MotionMode.FULL || motion.mode == MotionMode.MOVING) rollPx else 0f
    Spacer(
        modifier
            .semantics {
                this.text = AnnotatedString(text)
                getTextLayoutResult { it.add(frame.new.layout) }
            }
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = layout.size.width, maxWidth = layout.size.width, minHeight = layout.size.height, maxHeight = layout.size.height))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .drawBehind {
                val p = if (frame.started) progress.value else 0f
                drawRoll(frame, p, travel)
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

private class RollTarget(val text: String, val layout: TextLayoutResult) {
    /** Each character's box, from the layout (letter spacing included). */
    val boxes: List<Rect> by lazy { text.indices.map { layout.getBoundingBox(it) } }
}

@Stable
private class RollFrame(val old: RollTarget?, val new: RollTarget, val change: RollingDiff.Change?) {
    /** Set when the roll's animation has started; until then the old text is what is on screen. */
    var started by mutableStateOf(false)
}

private fun DrawScope.drawRoll(frame: RollFrame, p: Float, travel: Float) {
    val new = frame.new
    val old = frame.old
    val change = frame.change
    if (old == null || change == null || p >= 1f) {
        drawText(new.layout)
        return
    }
    val a = p.coerceIn(0f, 1f)
    val shift = travel * change.direction
    val h = size.height
    new.boxes.forEachIndexed { i, box ->
        clipRect(box.left, -h, box.right, 2 * h) {
            if (!change.newChanged[i]) {
                drawText(new.layout)
            } else {
                translate(top = (1f - p) * shift) { drawText(new.layout, alpha = a) }
            }
        }
    }
    // The old text, right-aligned with the new one; only its changed characters, leaving.
    val dx = new.layout.size.width - old.layout.size.width.toFloat()
    old.boxes.forEachIndexed { j, box ->
        if (!change.oldChanged[j]) return@forEachIndexed
        clipRect(box.left + dx, -h, box.right + dx, 2 * h) {
            translate(left = dx, top = -p * shift) { drawText(old.layout, alpha = 1f - a) }
        }
    }
}
