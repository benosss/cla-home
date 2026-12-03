package app.clahome.ui.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import app.clahome.core.StartupCoverState
import app.clahome.ui.Format
import app.clahome.ui.motion.rememberFrameTime
import app.clahome.ui.theme.LocalInk
import app.clahome.ui.theme.Tokens
import app.clahome.ui.theme.text
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * The cover's motion, a pure function of the time since it went up and the steps' times (design 4a "Clean", the
 * switch-on doc). The gauge reads 0..120: 100..120 is the red zone, reached only by the ignition sweep, the rev blips
 * and the slam at ready. Progress follows the real steps (music 35 %, navigation 55 %, Home 10 %); a step that isn't
 * done creeps towards 85 % of its share, and a finished one fills in over 0.25 s. Times in seconds.
 */
internal object CoverMotion {
    const val VMAX = 1.2f
    private const val SWEEP_TOP_S = 0.5f
    private const val SWEEP_END_S = 1.15f
    private const val TRAIL_STEP_S = 0.035f
    const val TRAIL = 4

    fun clamp01(x: Float) = x.coerceIn(0f, 1f)

    fun ramp(t: Float, a: Float, b: Float) = clamp01((t - a) / (b - a))

    fun ease(x: Float): Float = clamp01(x).let { 1f - (1f - it) * (1f - it) * (1f - it) }

    private fun easeInOut(x: Float): Float = clamp01(x).let { if (it < 0.5f) 4f * it * it * it else 1f - (-2f * it + 2f).let { y -> y * y * y } / 2f }

    /** Seconds from the cover's start to [ms], null when [ms] is. */
    fun sec(s: StartupCoverState, ms: Long?): Float? = ms?.let { (it - s.startedAtMs) / 1000f }

    fun progress(t: Float, s: StartupCoverState): Float {
        fun part(doneAt: Float?, tau: Float, creep: Float): Float {
            val partial = creep * (1f - exp(-t / tau))
            return if (doneAt == null || t < doneAt) partial else partial + (1f - partial) * ease((t - doneAt) / 0.25f)
        }
        return 0.35f * part(sec(s, s.musicDoneAtMs), 1.6f, 0.85f) +
            0.55f * part(sec(s, s.navDoneAtMs), 5f, 0.85f) +
            0.10f * part(sec(s, s.homeDoneAtMs), 1f, 0.6f)
    }

    /** An idling engine: a small tremble once the sweep is over. */
    private fun idle(t: Float) = if (t < SWEEP_END_S) 0f else 0.006f * sin(t * 23f) + 0.004f * sin(t * 37f + 1.3f)

    /** A throttle blip when a step finishes: a kick into the red that settles. */
    private fun blip(t: Float, at: Float?): Float {
        val d = t - (at ?: return 0f)
        return if (d > 0f && d < 0.9f) 0.17f * 1.25f * exp(-6f * d) * sin(d * 14f) else 0f
    }

    /** The needle: the ignition sweep (full and back), progress with blips and tremble, then the slam at ready. */
    fun value(t: Float, s: StartupCoverState): Float {
        val tt = t.coerceAtLeast(0f)
        val base = progress(tt, s) + idle(tt) + blip(tt, sec(s, s.musicDoneAtMs)) + blip(tt, sec(s, s.navDoneAtMs))
        var v = when {
            tt < SWEEP_TOP_S -> VMAX * ease(tt / SWEEP_TOP_S)
            tt < SWEEP_END_S -> VMAX - (VMAX - base) * easeInOut((tt - SWEEP_TOP_S) / (SWEEP_END_S - SWEEP_TOP_S))
            else -> base
        }
        val ready = sec(s, s.readyAtMs)
        if (ready != null && tt >= ready) {
            val d = tt - ready - 0.2f
            v += (VMAX - v) * ease((tt - ready) / 0.2f)
            if (d > 0f) v -= 0.025f * abs(sin(d * 26f)) * exp(-d * 5f)
        }
        return v.coerceIn(0f, VMAX)
    }

    /** The value now and [TRAIL] steps back, for the trail behind the needle. */
    fun trail(t: Float, s: StartupCoverState): FloatArray = FloatArray(TRAIL + 1) { value(t - it * TRAIL_STEP_S, s) }

    /** From ready the red zone and the number flash: full (1) and dim (0.35), switching every 1/12 s. */
    fun flash(t: Float, s: StartupCoverState): Float {
        val ready = sec(s, s.readyAtMs) ?: return 0f
        if (t < ready) return 0f
        return if (floor((t - ready) * 12f).toInt() % 2 == 1) 0.35f else 1f
    }

    /** The needle glows hardest during the sweep and the slam. */
    fun glow(t: Float, s: StartupCoverState): Float {
        val ready = sec(s, s.readyAtMs)
        return if (t < SWEEP_END_S || (ready != null && t >= ready)) 1f else 0.55f
    }

    /** The cut to Home: the last 120 ms before the cover goes. */
    fun alpha(t: Float, s: StartupCoverState): Float {
        val ready = sec(s, s.readyAtMs) ?: return 1f
        val gone = ready + StartupCoverState.CUT_MS / 1000f
        return 1f - ramp(t, gone - 0.12f, gone)
    }

    /** 0 music, 1 navigation, 2 Home: the first step not done; 3 when ready. */
    fun activeStep(s: StartupCoverState): Int = when {
        s.readyAtMs != null -> 3
        s.musicDoneAtMs == null -> 0
        s.navDoneAtMs == null -> 1
        s.homeDoneAtMs == null -> 2
        else -> 3
    }

    fun status(s: StartupCoverState): String = when (activeStep(s)) {
        0 -> "Restoring music"
        1 -> "Starting Waze"
        2 -> "Almost there"
        else -> "Ready"
    }
}

private val Red = Color(0xFFFF3B30)
private val Hot = Color(0xFFFFE4E1)

// Geometry in the screen's physical px (the window is the whole 1920x720 screen).
private const val CX = 960f
private const val CY = 338f
private const val R = 248f
private const val A0 = 135f
private const val SPAN = 270f
private val SKEW = tan(-8.0 * PI / 180.0).toFloat()

private class CoverStyles(
    val numeral: TextStyle,
    val number: TextStyle,
    val numberRed: TextStyle,
    val percent: TextStyle,
    val status: TextStyle,
    val statusReady: TextStyle,
    val statusReadyRed: TextStyle,
    val step: TextStyle,
    val clock: TextStyle,
    val date: TextStyle,
    val temp: TextStyle,
    val small: TextStyle,
    val hint: TextStyle,
)

/**
 * The cover itself, drawn in one Canvas (glows are a few see-through strokes, no blur, so it stays cheap on the
 * unit). [nowMs] is on the same clock as [state]; it is read every frame ([rememberFrameTime]), once in the
 * screenshot tests. [wallMs], [is24h] and [outsideTempC] fill the clock and the temperature in the corners.
 */
@Composable
internal fun StartupCover(
    state: StartupCoverState,
    nowMs: () -> Long,
    wallMs: Long,
    is24h: Boolean,
    outsideTempC: Float?,
    modifier: Modifier = Modifier,
) {
    val now by rememberFrameTime(state.startedAtMs, nowMs)
    val ink = LocalInk.current
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val styles = CoverStyles(
        numeral = text(22, FontWeight.Medium),
        number = text(139, FontWeight.Bold, ink.primary, letterSpacing = -2f),
        numberRed = text(139, FontWeight.Bold, Red, letterSpacing = -2f),
        percent = text(39, FontWeight.SemiBold, Tokens.Sub),
        status = text(30, FontWeight.Normal, Tokens.Sub),
        statusReady = text(30, FontWeight.SemiBold, ink.primary),
        statusReadyRed = text(30, FontWeight.SemiBold, Red),
        step = text(24),
        clock = text(96, FontWeight.SemiBold, ink.primary, letterSpacing = -3f),
        date = text(26, FontWeight.Normal, Tokens.Sub),
        temp = text(56, FontWeight.SemiBold, ink.primary),
        small = text(22, FontWeight.Normal, Tokens.Sub),
        hint = text(20, FontWeight.Normal, Tokens.Sub),
    )
    val clockText = Format.time(wallMs, is24h)
    val dateText = Format.date(wallMs)
    val tempText = Format.temp(outsideTempC)
    Canvas(modifier.fillMaxSize()) {
        val t = (now - state.startedAtMs) / 1000f
        val k = size.width / 1920f
        scale(k, pivot = Offset.Zero) {
            val a = CoverMotion.alpha(t, state)
            drawRect(Tokens.Background, size = Size(1920f, 720f), alpha = a)
            if (a <= 0f) return@scale
            drawGauge(t, state, measurer, styles, ink.primary, ink.silver, a)
            drawChrome(state, measurer, styles, ink.primary, ink.silver, clockText, dateText, tempText, CoverMotion.flash(t, state), a)
        }
    }
}

private fun pt(deg: Float, rad: Float) = (deg * PI / 180.0).let { Offset(CX + rad * cos(it).toFloat(), CY + rad * sin(it).toFloat()) }

private fun ang(v: Float) = A0 + SPAN * CoverMotion.clamp01(v / CoverMotion.VMAX)

private fun DrawScope.ring(color: Color, r: Float, from: Float, to: Float, width: Float, alpha: Float, effect: PathEffect? = null) {
    if (to - from <= 0f) return
    drawArc(color, from, to - from, false, Offset(CX - r, CY - r), Size(2 * r, 2 * r), alpha.coerceIn(0f, 1f), Stroke(width, cap = StrokeCap.Butt, pathEffect = effect))
}

private fun DrawScope.textAt(measurer: TextMeasurer, s: String, style: TextStyle, x: Float, baseline: Float, anchor: Float = 0f, alpha: Float = 1f) {
    val layout = measurer.measure(s, style)
    drawText(layout, topLeft = Offset(x - layout.size.width * anchor, baseline - layout.firstBaseline), alpha = alpha.coerceIn(0f, 1f))
}

private fun DrawScope.drawGauge(t: Float, s: StartupCoverState, measurer: TextMeasurer, st: CoverStyles, white: Color, silver: Color, a: Float) {
    val vs = CoverMotion.trail(t, s)
    val v = vs[0]
    val fl = CoverMotion.flash(t, s)
    val gl = CoverMotion.glow(t, s)
    val aR = ang(1f)
    val aE = A0 + SPAN
    val va = ang(v)
    for (f in floatArrayOf(1.32f, 1.18f, 1.04f, 0.9f)) drawCircle(Tokens.MetalBottom, R * f, Offset(CX, CY), alpha = 0.01f * a)
    if (fl > 0f) for (f in floatArrayOf(1.34f, 1.2f, 1.06f, 0.92f)) drawCircle(Red, R * f, Offset(CX, CY), alpha = 0.03f * fl * a)
    // Outer track, the red zone band (its flash halo at ready) and the lit track.
    ring(Color.White, R + 11, A0, aE, 3f, 0.08f * a)
    ring(Red, R + 11, aR, aE, 12f, (if (fl > 0f) fl else if (v > 1f) 0.6f else 0.28f) * a)
    if (fl > 0f) ring(Red, R + 16.5f, aR, aE, 31f, 0.16f * fl * a)
    ring(silver, R + 11, A0, minOf(va, aR), 3f, a)
    // Minor ticks every 5 (a dashed arc, the first dash centred on 0), lit up to the needle.
    val rr = R - 9
    val per = rr * (SPAN / 24f) * (PI / 180.0).toFloat()
    val phase = ((1.5f - rr * (PI / 180.0).toFloat()) % per + per) % per
    val dash = PathEffect.dashPathEffect(floatArrayOf(3f, per - 3f), phase)
    ring(Color.White, rr, A0 - 1, aR + 1, 16f, 0.16f * a, dash)
    ring(Red, rr, aR - 1, aE + 1, 16f, 0.45f * a, dash)
    if (va > A0 + 1) ring(silver, rr, A0 - 1, minOf(va, aR) + 1, 16f, a, dash)
    if (va > aR + 1) ring(Red, rr, aR - 1, va + 1, 16f, a, dash)
    // Major ticks and numerals every 20; 100 and the end of the scale in red.
    for (i in 0..6) {
        val value = i * 0.2f
        val deg = ang(value)
        val lit = v >= value - 1e-4f
        val red = i >= 5
        val color = if (red) Red else if (lit) silver else Color.White
        drawLine(color, pt(deg, R - 34), pt(deg, R), 5f, StrokeCap.Butt, alpha = (if (lit || red) 1f else 0.18f) * a)
        if (i <= 5) {
            val p = pt(deg, R - 60)
            val style = st.numeral.copy(color = if (red) Red else if (lit) silver else Tokens.Sub)
            textAt(measurer, (i * 20).toString(), style, p.x, p.y + 8, 0.5f, (if (lit || red) 1f else 0.55f) * a)
        }
    }
    // The trail: red wedges between the needle and where it was, fading with age.
    val trail = floatArrayOf(0.26f, 0.15f, 0.08f, 0.04f)
    val inner = R * 0.56f
    val outer = R - 2
    for (i in 0 until CoverMotion.TRAIL) {
        var a1 = ang(vs[i + 1])
        var a2 = ang(vs[i])
        if (a1 > a2) a1 = a2.also { a2 = a1 }
        if (a2 - a1 > 0.6f) ring(Red, (inner + outer) / 2, a1, a2, outer - inner, trail[i] * (0.5f + 0.5f * gl) * a)
    }
    // The floating needle: three glow strokes, the red blade and its hot core.
    val n1 = pt(va, R * 0.56f)
    val n2 = pt(va, R + 12)
    for ((w, op) in listOf(30f to 0.05f, 18f to 0.1f, 10f to 0.2f)) drawLine(Red, n1, n2, w, StrokeCap.Round, alpha = (op * (0.5f + gl)).coerceAtMost(1f) * a)
    drawLine(Red, n1, n2, 6f, StrokeCap.Round, alpha = a)
    drawLine(Hot, n1, n2, 2f, StrokeCap.Round, alpha = a)
    // The counting number, slanted like a sports cluster's digits.
    val num = measurer.measure((CoverMotion.clamp01(v) * 100).roundToInt().toString(), if (fl > 0.5f) st.numberRed else st.number)
    val pct = measurer.measure("%", st.percent)
    drawIntoCanvas { c ->
        c.save()
        c.translate(CX, CY + 139f * 0.34f)
        c.skew(SKEW, 0f)
        drawText(num, topLeft = Offset(-num.size.width / 2f, -num.firstBaseline), alpha = a)
        drawText(pct, topLeft = Offset(num.size.width / 2f + 4f, -pct.firstBaseline), alpha = a)
        c.restore()
    }
}

private fun DrawScope.drawChrome(
    s: StartupCoverState,
    measurer: TextMeasurer,
    st: CoverStyles,
    white: Color,
    silver: Color,
    clock: String,
    date: String,
    temp: String?,
    fl: Float,
    a: Float,
) {
    val step = CoverMotion.activeStep(s)
    val status = CoverMotion.status(s)
    val statusStyle = if (step < 3) st.status else if (fl > 0.5f) st.statusReadyRed else st.statusReady
    textAt(measurer, status + if (step < 3) "…" else "", statusStyle, 960f, 604f, 0.5f, a)
    val done = listOf(s.musicDoneAtMs, s.navDoneAtMs, s.homeDoneAtMs)
    listOf("Music" to 760f, "Navigation" to 960f, "Home" to 1160f).forEachIndexed { i, (label, x) ->
        val isDone = done[i] != null || step == 3
        val active = !isDone && i == step
        val dot = Offset(x - 62, 657f)
        when {
            isDone -> drawCircle(Tokens.Ok, 9f, dot, alpha = a)
            active -> drawCircle(Red, 8f, dot, alpha = a, style = Stroke(2.5f))
            else -> drawCircle(Color.White, 8f, dot, alpha = 0.25f * a, style = Stroke(2.5f))
        }
        val color = if (isDone) white else if (active) silver else Tokens.Sub
        textAt(measurer, label, st.step.copy(color = color), x - 44, 665f, 0f, (if (isDone || active) 1f else 0.6f) * a)
    }
    textAt(measurer, clock, st.clock, 72f, 120f, 0f, a)
    textAt(measurer, date, st.date, 74f, 160f, 0f, a)
    if (temp != null) {
        textAt(measurer, temp, st.temp, 1848f, 112f, 1f, a)
        textAt(measurer, "Outside", st.small, 1848f, 148f, 1f, a)
    }
    textAt(measurer, "Tap to skip", st.hint, 1848f, 690f, 1f, 0.5f * a)
}
