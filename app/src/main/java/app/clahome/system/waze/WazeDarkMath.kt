package app.clahome.system.waze

/**
 * The pure half of [WazeDarkFilter]: strength levels, finding the map's background colour, and the per-pixel maths the
 * shader runs (mirrored here so it can be tested on the JVM).
 *
 * Waze's night map is a navy blue-grey, not black, and on the unit's LCD it reads as grey. The filter finds that
 * background (the most common colour of the frame) and pulls it, and other dim fills, towards black. Lines, labels,
 * the route, alerts and icons are a different colour or brighter, so they stay as they are.
 */
internal object WazeDarkMath {

    /**
     * [floor]: what is left of the background's brightness (0 = black). [keyNear]..[keyFar]: colour distance (RGB,
     * 0..1) over which a pixel goes from "background" to "something else". [valueLo]..[valueHi]: band of a pixel's
     * brightest channel below which any dim pixel (cards, parks, water) is darkened too, up to the same [floor]. The
     * brightest channel, not luminance, so saturated colours (traffic red, the route) are never dimmed.
     */
    enum class Level(val floor: Float, val keyNear: Float, val keyFar: Float, val valueLo: Float, val valueHi: Float) {
        OFF(1f, 0f, 1f, 0f, 1f),
        // Car test 2026-11-24: 0.40 still read as grey; the owner asked for a bit darker.
        MEDIUM(0.28f, 0.05f, 0.20f, 0.09f, 0.40f),
        STRONG(0.18f, 0.06f, 0.24f, 0.10f, 0.44f),
        ;

        companion object {
            /** `adb shell setprop debug.clahome.wazedark off|medium|strong`; anything else (or unset) = [DEFAULT]. */
            fun parse(value: String?): Level =
                entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) } ?: DEFAULT

            val DEFAULT = MEDIUM
        }
    }

    /** A background brighter than this is Waze's day map: the filter passes the frame through untouched. */
    const val DAY_LUMINANCE = 0.45f

    /** The background colour, 0..1 per channel, and whether the filter should act on it (false = day map). */
    data class Key(val r: Float, val g: Float, val b: Float, val active: Boolean)

    fun luminance(r: Float, g: Float, b: Float): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

    /**
     * The most common colour of [rgba] (tightly packed RGBA bytes, as glReadPixels gives them): pixels are binned at
     * 16 levels per channel, and the key is the mean of the biggest bin. Null for an empty frame.
     */
    fun findKey(rgba: ByteArray, pixelCount: Int): Key? {
        if (pixelCount <= 0) return null
        val counts = IntArray(BINS)
        for (i in 0 until pixelCount) counts[bin(rgba, i * 4)]++
        var best = 0
        for (b in 1 until BINS) if (counts[b] > counts[best]) best = b
        if (counts[best] == 0) return null
        var r = 0L
        var g = 0L
        var bl = 0L
        for (i in 0 until pixelCount) {
            val o = i * 4
            if (bin(rgba, o) != best) continue
            r += rgba[o].toInt() and 0xFF
            g += rgba[o + 1].toInt() and 0xFF
            bl += rgba[o + 2].toInt() and 0xFF
        }
        val n = counts[best] * 255f
        val kr = r / n
        val kg = g / n
        val kb = bl / n
        return Key(kr, kg, kb, active = luminance(kr, kg, kb) < DAY_LUMINANCE)
    }

    private fun bin(rgba: ByteArray, o: Int): Int =
        ((rgba[o].toInt() and 0xFF) shr 4 shl 8) or ((rgba[o + 1].toInt() and 0xFF) shr 4 shl 4) or ((rgba[o + 2].toInt() and 0xFF) shr 4)

    private const val BINS = 16 * 16 * 16

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** One pixel through the filter, exactly as [WazeDarkFilter]'s fragment shader does it. */
    fun apply(level: Level, key: Key?, r: Float, g: Float, b: Float): FloatArray {
        if (key == null || !key.active || level == Level.OFF) return floatArrayOf(r, g, b)
        val dr = r - key.r
        val dg = g - key.g
        val db = b - key.b
        val k = smoothstep(level.keyNear, level.keyFar, kotlin.math.sqrt(dr * dr + dg * dg + db * db))
        val l = luminance(r, g, b)
        val mKey = level.floor + (1f - level.floor) * k
        val mValue = level.floor + (1f - level.floor) * smoothstep(level.valueLo, level.valueHi, maxOf(r, g, b))
        val m = minOf(mKey, mValue)
        // What gets darkened also loses half its saturation, so the blue cast goes with it.
        val sat = 0.5f + 0.5f * k
        return floatArrayOf((l + (r - l) * sat) * m, (l + (g - l) * sat) * m, (l + (b - l) * sat) * m)
    }

    /** The fragment shader. Kept next to [apply] so the two change together. */
    const val FRAGMENT_SHADER = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uTex;
uniform vec3 uKey;
uniform float uAmount;
uniform float uFloor;
uniform vec2 uKeyBand;
uniform vec2 uValueBand;
varying vec2 vUv;
void main() {
    vec3 c = texture2D(uTex, vUv).rgb;
    float k = smoothstep(uKeyBand.x, uKeyBand.y, distance(c, uKey));
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float v = max(c.r, max(c.g, c.b));
    float m = min(mix(uFloor, 1.0, k), mix(uFloor, 1.0, smoothstep(uValueBand.x, uValueBand.y, v)));
    vec3 dark = mix(vec3(l), c, 0.5 + 0.5 * k) * m;
    gl_FragColor = vec4(mix(c, dark, uAmount), 1.0);
}
"""

    const val VERTEX_SHADER = """attribute vec2 aPos;
uniform mat4 uTexMatrix;
varying vec2 vUv;
void main() {
    vec2 uv = aPos * 0.5 + 0.5;
    vUv = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""
}
