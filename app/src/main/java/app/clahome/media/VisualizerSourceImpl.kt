package app.clahome.media

import android.Manifest
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.StockHooks
import app.clahome.core.VisualizerMode
import app.clahome.core.VisualizerSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** FFT magnitudes → log-spaced bands in 0..1. Pure; reuses no state between calls except [out]. */
object FftBands {
    private const val FLOOR_DB = 12.0
    private const val RANGE_DB = 36.0

    /**
     * [fft] is Visualizer's format: [Re0, Re(n/2), Re1, Im1, Re2, Im2, ...]. Bands cover bins
     * 1..n/2-1 on a log scale so bass doesn't swallow the left half of the bars.
     */
    fun compute(fft: ByteArray, out: FloatArray) {
        val maxBin = fft.size / 2 - 1
        if (maxBin < 1) {
            out.fill(0f)
            return
        }
        val bands = out.size
        for (b in 0 until bands) {
            val from = maxBin.toDouble().pow(b.toDouble() / bands).toInt().coerceIn(1, maxBin)
            val to = maxBin.toDouble().pow((b + 1).toDouble() / bands).toInt().coerceIn(from, maxBin)
            var peak = 0.0
            for (k in from..to) peak = maxOf(peak, hypot(fft[2 * k].toDouble(), fft[2 * k + 1].toDouble()))
            val db = if (peak > 0) 20 * log10(peak) else 0.0
            out[b] = ((db - FLOOR_DB) / RANGE_DB).coerceIn(0.0, 1.0).toFloat()
        }
    }

    /** Fast attack, slower release: bars rise with the beat and fall smoothly. */
    fun smooth(previous: FloatArray, target: FloatArray, attack: Float = 0.6f, release: Float = 0.18f): FloatArray =
        FloatArray(target.size) { i ->
            val p = previous.getOrElse(i) { 0f }
            val t = target[i]
            p + (t - p) * if (t > p) attack else release
        }
}

/**
 * Tempo-less bars for when the Visualizer is unavailable or silent (the unit's audio may bypass Android's mixer
 * through the amp relay; SPEC section 5, REQUIREMENTS D3). Smooth, band-dependent waves driven by playback
 * state: low and flat while paused, alive while playing. [phase] advances faster with speed (see
 * [phaseRate]) so the pattern gets livelier on the move; the bar amplitude itself is scaled by the UI with
 * [app.clahome.core.MediaMotion.visualizerEnergy], like real levels.
 */
object SyntheticBands {
    const val PAUSED_LEVEL = 0.04f

    fun frame(phase: Double, playing: Boolean, bands: Int): FloatArray = FloatArray(bands) { i ->
        if (!playing) return@FloatArray PAUSED_LEVEL
        val x = i.toDouble() / bands
        val envelope = 0.85 - 0.55 * x // more energy in the bass, like real music
        val wave = 0.5 + 0.22 * sin(phase * 2.1 + i * 0.55) + 0.16 * sin(phase * 3.7 + i * 1.3 + 1.0) +
            0.12 * sin(phase * 5.3 + i * 0.21 + 2.0)
        (envelope * wave).coerceIn(PAUSED_LEVEL.toDouble(), 1.0).toFloat()
    }

    /** Phase units per second: 1 parked, 2 at 120 km/h (never 0, so the pattern never freezes). */
    fun phaseRate(speedKmh: Float): Double = 1.0 + maxOf(0f, speedKmh) / 120.0
}

/**
 * REAL vs SYNTHETIC, with hysteresis (pure, unit-tested):
 * - No usable Visualizer → SYNTHETIC.
 * - REAL → SYNTHETIC after [silenceMs] of silent capture while media plays (audio bypasses Android's mix).
 * - SYNTHETIC → REAL after [loudMs] of non-silent capture, so a probe never flashes empty bars.
 * The decision survives across runs: once the capture proved silent, the next start begins SYNTHETIC.
 */
class VisualizerArbiter(private val silenceMs: Long = 3_000L, private val loudMs: Long = 400L) {
    var mode: VisualizerMode = VisualizerMode.REAL
        private set

    private var silentSinceMs = -1L
    private var loudSinceMs = -1L

    fun update(nowMs: Long, realAvailable: Boolean, loud: Boolean, playing: Boolean): VisualizerMode {
        if (!realAvailable) {
            silentSinceMs = -1
            loudSinceMs = -1
            mode = VisualizerMode.SYNTHETIC
            return mode
        }
        when (mode) {
            VisualizerMode.SYNTHETIC -> {
                if (loud) {
                    if (loudSinceMs < 0) loudSinceMs = nowMs
                    if (nowMs - loudSinceMs >= loudMs) {
                        mode = VisualizerMode.REAL
                        silentSinceMs = -1
                    }
                } else {
                    loudSinceMs = -1
                }
            }
            else -> {
                mode = VisualizerMode.REAL
                if (loud || !playing) {
                    silentSinceMs = -1
                } else {
                    if (silentSinceMs < 0) silentSinceMs = nowMs
                    if (nowMs - silentSinceMs >= silenceMs) {
                        mode = VisualizerMode.SYNTHETIC
                        loudSinceMs = -1
                    }
                }
            }
        }
        return mode
    }
}

/**
 * Audio levels from `android.media.audiofx.Visualizer` on the global mix (session 0). It exists only while the
 * UI asked for it AND Home is visible AND the unit isn't in standby (REQUIREMENTS J2, SPEC section 7); otherwise
 * it is released and nothing runs. Screen off stops HomeActivity, which clears `homeVisible`.
 *
 * One frame loop (25 Hz) owns [levels]: it shows the captured bands while they carry sound and the synthetic
 * pattern while the capture is silent during playback or the Visualizer can't be created (no RECORD_AUDIO,
 * effect engine missing). The switch is seamless both ways ([VisualizerArbiter]); creation is retried every
 * [REAL_RETRY_MS] while active.
 */
internal class VisualizerSourceImpl(private val graph: AppServices) : VisualizerSource {

    private val _levels = MutableStateFlow(FloatArray(VisualizerSource.BANDS))
    override val levels: StateFlow<FloatArray> = _levels.asStateFlow()

    private val _mode = MutableStateFlow(VisualizerMode.OFF)
    override val mode: StateFlow<VisualizerMode> = _mode.asStateFlow()

    private val requested = MutableStateFlow(false)
    private val started = AtomicBoolean(false)
    private val arbiter = VisualizerArbiter()

    /** Latest captured bands (written on the visualizer thread, read by the frame loop). */
    @Volatile
    private var captured: Captured? = null

    private class Captured(val bands: FloatArray, val loud: Boolean, val atMs: Long)

    private val thread by lazy { HandlerThread("visualizer").also { it.start() } }
    private val handler by lazy { Handler(thread.looper) }

    @Volatile
    private var warnedPermission = false

    override fun start() {
        requested.value = true
    }

    override fun stop() {
        requested.value = false
    }

    fun watch() {
        if (!started.compareAndSet(false, true)) return
        // The stock MCU backlight-off (`main_close_screen`, B14) leaves Android interactive: idle with it too (J2).
        val screenOff = (graph.stockLauncher as? StockHooks)?.screenOff ?: flowOf(false)
        graph.env.scope.launch {
            combine(requested, graph.homeVisible, graph.stockEvents.status, screenOff) { want, visible, stock, off ->
                want && visible && !stock.standby && !off
            }.distinctUntilChanged().collectLatest { active ->
                if (active) run() else idle()
            }
        }
    }

    private fun idle() {
        _mode.value = VisualizerMode.OFF
        _levels.value = FloatArray(VisualizerSource.BANDS)
    }

    private suspend fun run() {
        val dispatcher = handler.asCoroutineDispatcher()
        var visualizer: Visualizer? = null
        var nextCreateAtMs = 0L
        var phase = 0.0
        var lastFrameMs = graph.env.clock.nowMs()
        try {
            while (currentCoroutineContext().isActive) {
                val now = graph.env.clock.nowMs()
                if (visualizer == null && now >= nextCreateAtMs) {
                    // NonCancellable: a Visualizer created while we're being stopped must still reach `finally`.
                    visualizer = withContext(dispatcher + NonCancellable) { createVisualizer() }
                    if (visualizer == null) nextCreateAtMs = now + REAL_RETRY_MS
                }
                val media = graph.media.state.value
                val playing = media?.isPlaying == true
                val c = captured?.takeIf { visualizer != null && now - it.atMs < CAPTURE_STALE_MS }
                val mode = arbiter.update(now, realAvailable = visualizer != null && c != null, loud = c?.loud == true, playing = playing)
                _mode.value = mode
                phase += (now - lastFrameMs) / 1000.0 * SyntheticBands.phaseRate(graph.driving.state.value.speedKmh.toFloat())
                lastFrameMs = now
                val target = if (mode == VisualizerMode.REAL && c != null) c.bands else SyntheticBands.frame(phase, playing, VisualizerSource.BANDS)
                _levels.value = FftBands.smooth(_levels.value, target)
                delay(FRAME_MS)
            }
        } finally {
            captured = null
            visualizer?.let { v -> handler.post { runCatching { v.enabled = false; v.release() } } }
        }
    }

    // On the visualizer thread, so capture callbacks arrive there and not on the main thread.
    private fun createVisualizer(): Visualizer? {
        val ctx = graph.env.context
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!warnedPermission) {
                warnedPermission = true
                Log.w(TAG, "RECORD_AUDIO not granted; using synthetic bars")
            }
            return null
        }
        val v = try {
            Visualizer(0)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Visualizer(0) failed: ${e.javaClass.simpleName}; using synthetic bars")
            return null
        }
        return try {
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(CAPTURE_SIZE)
            val rate = Visualizer.getMaxCaptureRate().coerceAtMost(CAPTURE_RATE_MILLIHZ)
            v.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) = Unit
                    override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft == null) return
                        val bands = FloatArray(VisualizerSource.BANDS)
                        FftBands.compute(fft, bands)
                        captured = Captured(bands, loud = bands.any { it > SILENCE_LEVEL }, atMs = graph.env.clock.nowMs())
                    }
                },
                rate,
                false,
                true,
            )
            v.enabled = true
            v
        } catch (e: RuntimeException) {
            runCatching { v.release() }
            Log.w(TAG, "Visualizer setup failed: ${e.javaClass.simpleName}; using synthetic bars")
            null
        }
    }

    private companion object {
        const val TAG = "Visualizer"
        const val CAPTURE_SIZE = 512
        const val CAPTURE_RATE_MILLIHZ = 25_000 // ~25 Hz (devices cap at getMaxCaptureRate, usually 20 Hz)
        const val SILENCE_LEVEL = 0.02f
        const val CAPTURE_STALE_MS = 1_000L
        const val REAL_RETRY_MS = 5 * 60_000L
        const val FRAME_MS = 40L
    }
}
