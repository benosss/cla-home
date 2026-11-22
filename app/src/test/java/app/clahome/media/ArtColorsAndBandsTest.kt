package app.clahome.media

import app.clahome.core.MediaColors
import app.clahome.core.MediaMotion
import app.clahome.core.VisualizerMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Song colours (A3/D2), the motion formulas (A3/A4/D3) and the visualiser inputs (D3). */
class ArtColorsAndBandsTest {

    private fun argb(c: androidx.compose.ui.graphics.Color): Int {
        fun ch(v: Float) = (v * 255f + 0.5f).toInt()
        return (0xFF shl 24) or (ch(c.red) shl 16) or (ch(c.green) shl 8) or ch(c.blue)
    }

    /** What sits behind the music card's top text: its c1 layer at 33 % over the card's opaque base (no glow). */
    private fun worstCaseBehindText(c: Int): Double =
        ArtColors.luminance(ArtColors.composite(c, ArtColors.CARD_BASE, MediaMotion.CARD_TINT_ALPHA))

    @Test
    fun brightColoursAreDarkenedUntilTheTintBehindTextIsDark() {
        for (c in listOf(0xFFFFFFFF.toInt(), 0xFFFFEB3B.toInt(), 0xFF1ED760.toInt(), 0xFF6D28D9.toInt(), 0xFFFF0033.toInt(), 0xFF00E5FF.toInt())) {
            val clamped = ArtColors.clampForTint(c)
            assertTrue("%08x".format(c), worstCaseBehindText(clamped) <= ArtColors.MAX_TINT_LUMINANCE + 2e-3)
            assertEquals(0xFF, clamped ushr 24)
        }
    }

    @Test
    fun theGlowIsVisibleInTheSongsColourButNeverAWhiteHaze() {
        // A mid-saturation song colour: at the parked glow, the blob peak over #060608 rises at least ~12 % (A3).
        for (c in listOf(0xFF3A6FA0.toInt(), 0xFF1E3A5A.toInt(), 0xFF6D28D9.toInt(), 0xFFFFEB3B.toInt(), 0xFF8A5A44.toInt())) {
            val glow = ArtColors.clampForGlow(c)
            val peak = ArtColors.composite(glow, ArtColors.BACKGROUND, MediaMotion.glowAlpha(0f, night = false))
            val rise = maxOf((peak shr 16) and 0xFF, (peak shr 8) and 0xFF, peak and 0xFF) - 8
            assertTrue("%08x rises only %d".format(c, rise), rise >= 0.12 * 255)
            val v = maxOf((glow shr 16) and 0xFF, (glow shr 8) and 0xFF, glow and 0xFF) / 255.0
            assertTrue("%08x value %.2f".format(c, v), v <= ArtColors.GLOW_MAX_VALUE + 0.01)
        }
        // Same hue: blue stays blue.
        val blue = ArtColors.clampForGlow(0xFF1E3A5A.toInt())
        assertTrue((blue and 0xFF) > ((blue shr 16) and 0xFF))
        // A grey stays grey (no invented colour).
        val grey = ArtColors.clampForGlow(0xFF505050.toInt())
        assertEquals((grey shr 16) and 0xFF, grey and 0xFF)
        // The song's glow and its card tint are separate: the tint is dark, the glow bright.
        val colors = ArtColors.fromSwatches(0xFFFFEB3B.toInt(), 0xFF1D4ED8.toInt())
        assertTrue(ArtColors.luminance(argb(colors.glow1)) > ArtColors.luminance(argb(colors.c1)))
    }

    @Test
    fun theClampKeepsTheHue() {
        val yellow = ArtColors.clampForTint(0xFFFFEB3B.toInt())
        val r = (yellow shr 16) and 0xFF
        val g = (yellow shr 8) and 0xFF
        val b = yellow and 0xFF
        assertTrue("still yellow: r≈g≫b ($r,$g,$b)", r > b * 2 && g > b * 2 && kotlin.math.abs(r - g) < 20)
    }

    @Test
    fun darkAndVividColoursAreKept() {
        val navy = 0xFF1D2A4D.toInt()
        assertEquals(navy, ArtColors.clampForTint(navy))
        val violet = 0xFF6D28D9.toInt()
        assertEquals(violet, ArtColors.clampForTint(violet))
    }

    @Test
    fun nearBlackArtFallsBackToNeutralSoTheGlowStaysVisible() {
        val colors = ArtColors.fromSwatches(0xFF050505.toInt(), 0xFF101010.toInt())
        assertEquals(argb(MediaColors.Neutral.c1), argb(colors.c1))
        assertEquals(argb(MediaColors.Neutral.c2), argb(colors.c2))
        val vivid = ArtColors.fromSwatches(0xFF6D28D9.toInt(), 0xFF1D4ED8.toInt())
        assertEquals(0xFF6D28D9.toInt(), argb(vivid.c1))
    }

    @Test
    fun luminanceMatchesWcag() {
        assertEquals(1.0, ArtColors.luminance(0xFFFFFFFF.toInt()), 1e-6)
        assertEquals(0.0, ArtColors.luminance(0xFF000000.toInt()), 1e-6)
        // Sub text #A1A1A6 on the plain card #111115 must be >= 6.5:1 (docs/DESIGN.md).
        val ratio = (ArtColors.luminance(0xFFA1A1A6.toInt()) + 0.05) / (ArtColors.luminance(0xFF111115.toInt()) + 0.05)
        assertTrue("ratio $ratio", ratio >= 6.5)
    }

    @Test
    fun glowIs42PercentParkedRisingTo55AndNightIsThreeQuarters() {
        // Owner pick 2026-11-22 (A3/A11): 0.42 parked, linear to 0.55 at 126 km/h and above.
        assertEquals(0.42f, MediaMotion.glowAlpha(0f, night = false), 1e-6f)
        assertEquals(0.485f, MediaMotion.glowAlpha(63f, night = false), 1e-5f)
        assertEquals(0.55f, MediaMotion.glowAlpha(126f, night = false), 1e-6f)
        assertEquals(0.55f, MediaMotion.glowAlpha(200f, night = false), 1e-6f)
        assertEquals(0.42f, MediaMotion.glowAlpha(-5f, night = false), 1e-6f)
        // Night = 0.75 x day: 0.315 parked, about 0.41 at most.
        assertEquals(0.315f, MediaMotion.glowAlpha(0f, night = true), 1e-5f)
        assertEquals(0.36375f, MediaMotion.glowAlpha(63f, night = true), 1e-5f)
        assertEquals(0.4125f, MediaMotion.glowAlpha(126f, night = true), 1e-5f)
        assertEquals(0.4125f, MediaMotion.glowAlpha(180f, night = true), 1e-5f)
        assertEquals(0.4125f, MediaMotion.NIGHT_GLOW, 1e-5f)
        var lastDay = 0f
        var lastNight = 0f
        for (v in 0..300 step 6) {
            val day = MediaMotion.glowAlpha(v.toFloat(), false)
            val night = MediaMotion.glowAlpha(v.toFloat(), true)
            assertTrue("$v km/h rises", day >= lastDay && night >= lastNight)
            assertTrue("$v km/h", day <= MediaMotion.MAX_GLOW + 1e-6f)
            assertTrue("$v km/h at night", night <= MediaMotion.NIGHT_GLOW + 1e-6f)
            assertEquals("$v km/h night ratio", day * 0.75f, night, 1e-6f)
            lastDay = day
            lastNight = night
        }
        assertTrue(MediaMotion.glowAlpha(60f, false) > MediaMotion.glowAlpha(0f, false))
    }

    @Test
    fun visualiserEnergyFollowsTheDesignFormula() {
        assertEquals(0.45f, MediaMotion.visualizerEnergy(0f), 1e-6f)
        assertEquals(0.725f, MediaMotion.visualizerEnergy(50f), 1e-6f)
        assertEquals(1f, MediaMotion.visualizerEnergy(100f), 1e-6f)
        assertEquals(1f, MediaMotion.visualizerEnergy(180f), 1e-6f)
    }

    @Test
    fun motionNeverStopsAndGetsLivelierWithSpeed() {
        assertEquals(0.375f, MediaMotion.phaseRatePerSec(0f), 1e-6f)
        assertEquals(1.625f, MediaMotion.phaseRatePerSec(100f), 1e-5f)
        assertEquals(1f, MediaMotion.amplitude(0f), 1e-6f)
        assertEquals(1.5f, MediaMotion.amplitude(80f), 1e-6f)
        assertTrue(SyntheticBands.phaseRate(0f) > 0.0)
        assertTrue(SyntheticBands.phaseRate(100f) > SyntheticBands.phaseRate(0f))
    }

    @Test
    fun silenceGivesFlatBands() {
        val out = FloatArray(64) { 1f }
        FftBands.compute(ByteArray(512), out)
        assertArrayEquals(FloatArray(64), out, 0f)
    }

    @Test
    fun aLoudBassBinLightsTheLowBandsOnly() {
        val fft = ByteArray(512)
        fft[2 * 2] = 120 // bin 2, real part
        val out = FloatArray(64)
        FftBands.compute(fft, out)
        assertTrue(out.take(16).maxOrNull()!! > 0.5f)
        assertEquals(0f, out.drop(32).maxOrNull()!!, 0f)
        assertTrue(out.all { it in 0f..1f })
    }

    @Test
    fun smoothingRisesFastAndFallsSlowly() {
        val up = FftBands.smooth(floatArrayOf(0f), floatArrayOf(1f))[0]
        val down = FftBands.smooth(floatArrayOf(1f), floatArrayOf(0f))[0]
        assertTrue(up > 0.5f)
        assertTrue(down > 0.7f)
    }

    @Test
    fun syntheticBarsAreFlatWhenPausedAndAliveWhenPlaying() {
        assertTrue(SyntheticBands.frame(1.0, playing = false, bands = 64).all { it == SyntheticBands.PAUSED_LEVEL })
        val a = SyntheticBands.frame(12.3, playing = true, bands = 64)
        val b = SyntheticBands.frame(12.8, playing = true, bands = 64)
        assertTrue(a.all { it in SyntheticBands.PAUSED_LEVEL..1f })
        assertTrue(a.toSet().size > 10)
        assertTrue("it moves", !a.contentEquals(b))
    }

    @Test
    fun silentCaptureWhilePlayingFallsBackAfterThreeSeconds() {
        val arb = VisualizerArbiter(silenceMs = 3_000, loudMs = 400)
        // Start: the capture is loud for a moment, so it's REAL.
        arb.update(0, realAvailable = true, loud = true, playing = true)
        assertEquals(VisualizerMode.REAL, arb.update(400, true, loud = true, playing = true))
        assertEquals(VisualizerMode.REAL, arb.update(1_000, true, loud = false, playing = true))
        assertEquals(VisualizerMode.REAL, arb.update(3_900, true, loud = false, playing = true))
        assertEquals(VisualizerMode.SYNTHETIC, arb.update(4_000, true, loud = false, playing = true))
    }

    @Test
    fun pausedSilenceIsNotAFailureAndSoundBringsRealBack() {
        val arb = VisualizerArbiter(silenceMs = 3_000, loudMs = 400)
        arb.update(0, true, loud = true, playing = true)
        arb.update(500, true, loud = true, playing = true)
        assertEquals(VisualizerMode.REAL, arb.update(60_000, true, loud = false, playing = false))
        // Fallen back (audio through the amp relay) ...
        arb.update(61_000, true, loud = false, playing = true)
        assertEquals(VisualizerMode.SYNTHETIC, arb.update(64_000, true, loud = false, playing = true))
        // ... a short blip doesn't flip it, sustained sound does.
        assertEquals(VisualizerMode.SYNTHETIC, arb.update(65_000, true, loud = true, playing = true))
        assertEquals(VisualizerMode.SYNTHETIC, arb.update(65_100, true, loud = false, playing = true))
        arb.update(66_000, true, loud = true, playing = true)
        assertEquals(VisualizerMode.REAL, arb.update(66_400, true, loud = true, playing = true))
    }

    @Test
    fun noVisualizerMeansSynthetic() {
        val arb = VisualizerArbiter()
        assertEquals(VisualizerMode.SYNTHETIC, arb.update(0, realAvailable = false, loud = false, playing = true))
        assertEquals(VisualizerMode.SYNTHETIC, arb.update(10_000, realAvailable = false, loud = false, playing = false))
    }
}
