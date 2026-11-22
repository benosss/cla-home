package app.clahome.ui

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.clahome.car.BootId
import app.clahome.ui.motion.LocalMotion
import app.clahome.ui.motion.MotionMode
import app.clahome.ui.motion.MotionPolicy
import app.clahome.ui.motion.Springs
import app.clahome.ui.motion.Thresholds
import app.clahome.ui.motion.fadeTo
import app.clahome.ui.motion.motionLayer
import app.clahome.ui.motion.rememberMotionAnimatable
import app.clahome.ui.motion.springTo
import app.clahome.ui.theme.Tokens
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Settling in (docs/MOTION.md "Back to Home from an app" and "Boot, first frame"): content arrives a touch large and
 * a touch faded and settles to rest on the smooth token, the way iOS's home screen settles when an app closes.
 * Page content and the rail only: the Waze panel is never inside any of these layers (L6, G3).
 */

/** A settle: scale and alpha that start at [SETTLE_SCALE] / [SETTLE_ALPHA] and settle at 1. */
@Stable
internal class SettleLayer(private val scale: Animatable<Float, AnimationVector1D>, private val alpha: Animatable<Float, AnimationVector1D>) {
    val scaleProvider: () -> Float = { scale.value }
    val alphaProvider: () -> Float = { alpha.value.coerceIn(0f, 1f) }
    val settled: Boolean get() = scale.value == 1f && alpha.value == 1f

    /** Test hook: scale and alpha as drawn now. */
    val probe: () -> FloatArray = { floatArrayOf(scale.value, alpha.value) }

    /** Jumps to the start: scale and alpha ([withScale] false: alpha only). */
    suspend fun start(withScale: Boolean) {
        if (withScale) scale.snapTo(SETTLE_SCALE)
        alpha.snapTo(SETTLE_ALPHA)
    }

    /** Settles to rest on the smooth token (alpha: a short crossfade with reduce motion). */
    suspend fun settle(motion: MotionPolicy) = coroutineScope {
        launch { scale.springTo(1f, Springs.Smooth, motion, Thresholds.SCALE) }
        alpha.fadeTo(1f, Springs.Smooth, motion)
    }
}

@Composable
private fun rememberSettleLayer(startSettling: Boolean): SettleLayer {
    val scale = rememberMotionAnimatable(if (startSettling) SETTLE_SCALE else 1f, Thresholds.SCALE)
    val alpha = rememberMotionAnimatable(if (startSettling) SETTLE_ALPHA else 1f, Thresholds.ALPHA)
    return remember { SettleLayer(scale, alpha) }
}

/** A layer for [settle], scaling about [origin]. Put it right after the element's position. */
internal fun Modifier.settleLayer(settle: SettleLayer, origin: TransformOrigin = TransformOrigin.Center): Modifier =
    semantics { this[SettleProbe] = settle.probe }.motionLayer(alpha = settle.alphaProvider, scale = settle.scaleProvider, origin = origin, modulateAlpha = true)

/**
 * Back to Home from another app: when the activity starts again after a stop, the page content settles in (scale
 * 1.03 to 1, alpha 0.6 to 1), parked; moving, or with reduce motion, alpha only. The start values are set inside
 * the lifecycle callback, before the first frame after the return is drawn, so nothing jumps.
 */
@Composable
internal fun rememberResumeSettle(): SettleLayer {
    val motion = LocalMotion.current
    val policy by rememberUpdatedState(motion)
    val layer = rememberSettleLayer(startSettling = false)
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, layer) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> stopped = true
                Lifecycle.Event.ON_START -> if (stopped) {
                    stopped = false
                    val m = policy
                    if (m.mode != MotionMode.NONE) {
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            layer.start(withScale = m.mode == MotionMode.FULL)
                            layer.settle(m)
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return layer
}

/**
 * The first frame after boot: the rail, the info column and the music card settle in, 30 ms apart, parked only and
 * once per boot ([BootGate]). Moving (or with speed still unknown), with reduce motion and in tests nothing moves.
 */
@Stable
internal class BootSettle(val rail: SettleLayer, val info: SettleLayer, val music: SettleLayer) {
    val settled: Boolean get() = rail.settled && info.settled && music.settled
}

@Composable
internal fun rememberBootSettle(): BootSettle {
    val gate = LocalBootGate.current
    val context = LocalContext.current
    val motion = LocalMotion.current
    // Claimed on the first composition, whatever the mode: the boot's first frame happens once.
    val play = remember { gate.claim(context) && motion.mode == MotionMode.FULL }
    val rail = rememberSettleLayer(play)
    val info = rememberSettleLayer(play)
    val music = rememberSettleLayer(play)
    val boot = remember { BootSettle(rail, info, music) }
    LaunchedEffect(boot) {
        if (!play) return@LaunchedEffect
        listOf(rail, info, music).forEachIndexed { i, layer ->
            launch {
                delay(motion.staggerMs(i))
                layer.settle(motion)
            }
        }
    }
    return boot
}

/**
 * Draws Home's info column and music card each in its own [BootSettle] layer (scaled about its own centre), and
 * the rest of the page (the buttons over the map) as it is. Only while the boot settle runs; otherwise the page
 * draws normally. The regions split the 24 px gaps down the middle, where nothing is drawn, and a 1.03 scale stays
 * inside its region. The Waze panel itself is not part of the page.
 */
internal fun Modifier.bootSettleRegions(boot: BootSettle, onHome: Boolean): Modifier = semantics {
    this[BootRegionsProbe] = { boot.info.probe() + boot.music.probe() }
}.drawWithCache {
    val k = size.width / Tokens.SCREEN_W
    val infoRight = (Tokens.CONTENT_X + Tokens.INFO_W + Tokens.GAP / 2f) * k
    val musicRight = (Tokens.MUSIC_X + Tokens.MUSIC_W + Tokens.GAP / 2f) * k
    val infoRegion = Rect(0f, 0f, infoRight, size.height)
    val musicRegion = Rect(infoRight, 0f, musicRight, size.height)
    val infoPivot = Offset((Tokens.CONTENT_X + Tokens.INFO_W / 2f) * k, size.height / 2f)
    val musicPivot = Offset((Tokens.MUSIC_X + Tokens.MUSIC_W / 2f) * k, size.height / 2f)
    val paint = Paint()
    onDrawWithContent {
        if (!onHome || (boot.info.settled && boot.music.settled)) {
            drawContent()
        } else {
            drawRegion(infoRegion, infoPivot, boot.info, paint)
            drawRegion(musicRegion, musicPivot, boot.music, paint)
            clipRect(left = musicRight) { this@onDrawWithContent.drawContent() }
        }
    }
}

private fun ContentDrawScope.drawRegion(region: Rect, pivot: Offset, layer: SettleLayer, paint: Paint) {
    clipRect(region.left, region.top, region.right, region.bottom) {
        scale(layer.scaleProvider(), pivot) {
            paint.alpha = layer.alphaProvider()
            drawIntoCanvas { it.saveLayer(region, paint) }
            this@drawRegion.drawContent()
            drawIntoCanvas { it.restore() }
        }
    }
}

/** Decides whether this is the boot's first frame. */
internal fun interface BootGate {
    /** True once per boot: the first call after a boot claims it, later calls (and later processes) get false. */
    fun claim(context: Context): Boolean
}

/** The boot gate for this part of the tree (tests provide their own). */
internal val LocalBootGate = staticCompositionLocalOf<BootGate> { PerBootGate }

/** The app's gate: one claim per boot ([BootId]). */
internal val PerBootGate: BootGate = PrefsBootGate { BootId.current }

/**
 * The boot id ([bootId]) last claimed is kept in device-protected storage, so a restart of the app later in the same
 * boot (an update, a crash) doesn't settle again; within the process only the first claim can win. Main thread.
 */
internal class PrefsBootGate(private val bootId: () -> String) : BootGate {
    private var claimedInProcess = false

    override fun claim(context: Context): Boolean {
        if (claimedInProcess) return false
        claimedInProcess = true
        return runCatching {
            val prefs = context.applicationContext.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val boot = bootId()
            if (prefs.getString(KEY, null) == boot) {
                false
            } else {
                prefs.edit().putString(KEY, boot).apply()
                true
            }
        }.getOrDefault(false)
    }

    private companion object {
        const val PREFS = "ui_motion"
        const val KEY = "boot_settle_boot_id"
    }
}

/** Test hook: a settle layer's scale and alpha (the rail's and the page content's resume settle). */
internal val SettleProbe = SemanticsPropertyKey<() -> FloatArray>("SettleProbe")

/** Test hook: the boot settle's info column and music card, scale and alpha each. */
internal val BootRegionsProbe = SemanticsPropertyKey<() -> FloatArray>("BootRegionsProbe")

/** Settles start this much larger... */
internal const val SETTLE_SCALE = 1.03f

/** ...and this faded. */
internal const val SETTLE_ALPHA = 0.6f
