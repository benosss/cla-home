package app.clahome.system.waze

import app.clahome.system.waze.WazeDarkMath.Level
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Waze dark-map filter's maths (owner request 2026-11-23: Waze's night map isn't dark enough on the unit). */
class WazeDarkMathTest {

    private fun frame(vararg pixels: Pair<Int, Int>): ByteArray {
        // pairs of (0xRRGGBB, count)
        val out = ArrayList<Byte>()
        for ((rgb, n) in pixels) repeat(n) {
            out += (rgb shr 16 and 0xFF).toByte()
            out += (rgb shr 8 and 0xFF).toByte()
            out += (rgb and 0xFF).toByte()
            out += 0xFF.toByte()
        }
        return out.toByteArray()
    }

    private val navy = 0x2B3648 // a Waze-like night background
    private val nightKey = WazeDarkMath.findKey(frame(navy to 70, 0x3DA5F5 to 20, 0xFFFFFF to 10), 100)!!

    @Test
    fun theMostCommonColourIsTheKeyAndANavyMapIsNight() {
        assertEquals(0x2B / 255f, nightKey.r, 0.001f)
        assertEquals(0x36 / 255f, nightKey.g, 0.001f)
        assertEquals(0x48 / 255f, nightKey.b, 0.001f)
        assertTrue(nightKey.active)
    }

    @Test
    fun aLightDayMapPassesThroughUntouched() {
        val day = WazeDarkMath.findKey(frame(0xF2EFE9 to 80, 0x3DA5F5 to 20), 100)!!
        assertFalse(day.active)
        assertArrayEquals(floatArrayOf(0.2f, 0.3f, 0.4f), WazeDarkMath.apply(Level.STRONG, day, 0.2f, 0.3f, 0.4f), 0f)
    }

    @Test
    fun anEmptyFrameHasNoKey() {
        assertNull(WazeDarkMath.findKey(ByteArray(0), 0))
    }

    private fun lum(c: FloatArray) = WazeDarkMath.luminance(c[0], c[1], c[2])

    @Test
    fun theBackgroundDropsToTheFloorAndStrongIsDarkerThanMedium() {
        val bg = floatArrayOf(nightKey.r, nightKey.g, nightKey.b)
        val before = lum(bg)
        val medium = lum(WazeDarkMath.apply(Level.MEDIUM, nightKey, bg[0], bg[1], bg[2]))
        val strong = lum(WazeDarkMath.apply(Level.STRONG, nightKey, bg[0], bg[1], bg[2]))
        assertEquals(before * Level.MEDIUM.floor, medium, 0.01f)
        assertEquals(before * Level.STRONG.floor, strong, 0.01f)
        assertTrue(strong < medium)
    }

    @Test
    fun brightRoadsLabelsAndTheRouteStayAsTheyAre() {
        for (rgb in listOf(0xFFFFFF, 0x3DA5F5, 0xF5C542, 0xE53935, 0xC62828)) {
            val c = floatArrayOf((rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f)
            assertArrayEquals(c, WazeDarkMath.apply(Level.STRONG, nightKey, c[0], c[1], c[2]), 0.001f)
        }
    }

    @Test
    fun offChangesNothing() {
        assertArrayEquals(
            floatArrayOf(nightKey.r, nightKey.g, nightKey.b),
            WazeDarkMath.apply(Level.OFF, nightKey, nightKey.r, nightKey.g, nightKey.b),
            0f,
        )
    }

    @Test
    fun theStrengthPropertyParsesWithMediumAsTheDefault() {
        assertEquals(Level.STRONG, Level.parse(" Strong "))
        assertEquals(Level.OFF, Level.parse("off"))
        assertEquals(Level.MEDIUM, Level.parse(""))
        assertEquals(Level.MEDIUM, Level.parse(null))
        assertEquals(Level.MEDIUM, Level.parse("max"))
    }

    @Test
    fun theShaderUsesEveryUniformTheRendererSets() {
        for (u in listOf("uTex", "uKey", "uAmount", "uFloor", "uKeyBand", "uValueBand")) {
            assertNotNull(u, Regex("uniform \\w+ $u;").find(WazeDarkMath.FRAGMENT_SHADER))
        }
        assertTrue(WazeDarkMath.VERTEX_SHADER.contains("uniform mat4 uTexMatrix;"))
    }
}
