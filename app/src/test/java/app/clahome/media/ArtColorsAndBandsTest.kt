package app.clahome.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtColorsAndBandsTest {

    @Test
    fun brightColoursAreDarkenedUntilTheTintIsSafeForText() {
        for (c in listOf(0xFFFFFFFF.toInt(), 0xFFFFEB3B.toInt(), 0xFF1ED760.toInt(), 0xFF6D28D9.toInt(), 0xFFFF0033.toInt())) {
            val clamped = ArtColors.clampForTint(c)
            val composite = ArtColors.composite(clamped, 0xFF0D0D11.toInt(), ArtColors.TINT_ALPHA)
            assertTrue("%08x".format(c), ArtColors.luminance(composite) <= ArtColors.MAX_TINT_LUMINANCE + 1e-3)
            assertEquals(0xFF, clamped ushr 24)
        }
    }

    @Test
    fun darkColoursAreKept() {
        val navy = 0xFF1D2A4D.toInt()
        assertEquals(navy, ArtColors.clampForTint(navy))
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
    fun syntheticBarsAreFlatWhenPausedAndBoundedWhenPlaying() {
        assertTrue(SyntheticBands.frame(1.0, playing = false, bands = 64).all { it == 0.04f })
        val playing = SyntheticBands.frame(12.3, playing = true, bands = 64)
        assertTrue(playing.all { it in 0.04f..1f })
        assertTrue(playing.toSet().size > 10)
    }
}
