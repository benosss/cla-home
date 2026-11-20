package app.clahome.media

import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.VisualizerMode
import app.clahome.core.VisualizerSource
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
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
 * Tempo-less bars for when the Visualizer is unavailable or silent (the unit's audio may bypass Android's
 * mixer through the amp relay). Smooth, band-dependent waves, flat while paused.
 */
object SyntheticBands {
    fun frame(tSec: Double, playing: Boolean, bands: Int): FloatArray = FloatArray(bands) { i ->
        if (!playing) return@FloatArray 0.04f
        val x = i.toDouble() / bands
        val envelope = 0.85 - 0.55 * x // more energy in the bass, like real music
        val wave = 0.5 + 0.22 * sin(tSec * 2.1 + i * 0.55) + 0.16 * sin(tSec * 3.7 + i * 1.3 + 1.0) +
            0.12 * sin(tSec * 5.3 + i * 0.21 + 2.0)
        (envelope * wave).coerceIn(0.04, 1.0).toFloat()
    }
}

/**
 * Audio levels from `android.media.audiofx.Visualizer` on the global mix (session 0). The Visualizer exists
 * only while the UI asked for it AND Home is visible AND the unit isn't in standby; otherwise it is
 * released and nothing runs. Falls back to [SyntheticBands] if creation fails or the mix stays silent
 * while media plays.
 */
internal class VisualizerSourceImpl(private val graph: AppServices) : VisualizerSource {

    private val _levels = MutableStateFlow(FloatArray(VisualizerSource.BANDS))
    override val levels: StateFlow<FloatArray> = _levels.asStateFlow()

    private val _mode = MutableStateFlow(VisualizerMode.OFF)
    override val mode: StateFlow<VisualizerMode> = _mode.asStateFlow()

    private val requested = MutableStateFlow(false)
    private val started = AtomicBoolean(false)

    /** Set after the real Visualizer proved unusable; retried after [REAL_RETRY_MS]. */
    @Volatile
    private var realUnavailableUntilMs = 0L

    private val thread by lazy { HandlerThread("visualizer").also { it.start() } }
    private val handler by lazy { Handler(thread.looper) }

    override fun start() {
        requested.value = true
    }

    override fun stop() {
        requested.value = false
    }

    fun watch() {
        if (!started.compareAndSet(false, true)) return
        graph.env.scope.launch {
            combine(requested, graph.homeVisible, graph.stockEvents.status) { want, visible, stock ->
                want && visible && !stock.standby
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
        while (true) {
            val now = graph.env.clock.nowMs()
            if (now >= realUnavailableUntilMs && runReal()) return
            realUnavailableUntilMs = graph.env.clock.nowMs() + REAL_RETRY_MS
            runSynthetic()
        }
    }

    /** Returns true if it ran until cancelled, false if the real Visualizer is unusable (go synthetic). */
    private suspend fun runReal(): Boolean {
        val dispatcher = handler.asCoroutineDispatcher()
        var visualizer: Visualizer? = null
        val silentSince = longArrayOf(-1)
        val fell = MutableStateFlow(false)
        try {
            visualizer = withContext(dispatcher) { createVisualizer(silentSince, fell) } ?: return false
            _mode.value = VisualizerMode.REAL
            // Suspends until cancelled (inactive) or the capture proved silent.
            fell.first { it }
            return false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Visualizer unavailable (${e.javaClass.simpleName}); using synthetic bars")
            return false
        } finally {
            visualizer?.let { v -> handler.post { runCatching { v.enabled = false; v.release() } } }
        }
    }

    // On the visualizer thread, so capture callbacks arrive there and not on the main thread.
    private fun createVisualizer(silentSince: LongArray, fell: MutableStateFlow<Boolean>): Visualizer? {
        val v = try {
            Visualizer(0)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Visualizer(0) failed: ${e.javaClass.simpleName}")
            return null
        }
        return try {
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(CAPTURE_SIZE)
            val bands = FloatArray(VisualizerSource.BANDS)
            val rate = Visualizer.getMaxCaptureRate().coerceAtMost(CAPTURE_RATE_MILLIHZ)
            v.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) = Unit
                    override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (fft == null) return
                        FftBands.compute(fft, bands)
                        val loud = bands.any { it > SILENCE_LEVEL }
                        val now = graph.env.clock.nowMs()
                        val playing = graph.media.state.value?.isPlaying == true
                        if (loud || !playing) silentSince[0] = -1
                        else if (silentSince[0] < 0) silentSince[0] = now
                        else if (now - silentSince[0] > SILENCE_FALLBACK_MS) fell.value = true
                        _levels.value = FftBands.smooth(_levels.value, bands)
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
            Log.w(TAG, "Visualizer setup failed: ${e.javaClass.simpleName}")
            null
        }
    }

    private suspend fun runSynthetic() {
        _mode.value = VisualizerMode.SYNTHETIC
        val start = graph.env.clock.nowMs()
        while (currentCoroutineContext().isActive) {
            val now = graph.env.clock.nowMs()
            if (now >= realUnavailableUntilMs) return
            val playing = graph.media.state.value?.isPlaying == true
            _levels.value = FftBands.smooth(_levels.value, SyntheticBands.frame((now - start) / 1000.0, playing, VisualizerSource.BANDS))
            delay(SYNTHETIC_FRAME_MS)
        }
    }

    private companion object {
        const val TAG = "Visualizer"
        const val CAPTURE_SIZE = 512
        const val CAPTURE_RATE_MILLIHZ = 25_000 // ~25 Hz (devices cap at getMaxCaptureRate, usually 20 Hz)
        const val SILENCE_LEVEL = 0.02f
        const val SILENCE_FALLBACK_MS = 3_000L
        const val REAL_RETRY_MS = 5 * 60_000L
        const val SYNTHETIC_FRAME_MS = 40L
    }
}
