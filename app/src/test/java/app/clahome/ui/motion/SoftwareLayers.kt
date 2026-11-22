package app.clahome.ui.motion

/**
 * Test-only switches inside Compose's GraphicsLayer factory, for the recordings (docs/MOTION.md "Verification").
 *
 * The recorders draw each frame in software from the window (captureToImage would wait for a real frame, which never
 * comes on the paused clock). On API 28 an explicit Compose GraphicsLayer (the shared artwork's and shared surface's
 * layers, there whenever Home or Media is parked) is a RenderNode only a hardware canvas can draw: it crashes the
 * capture (Canvas cannot be cast to DisplayListCanvas). While [during] runs, Compose uses the View-based layers it
 * has for devices without RenderNode support, told to keep a Picture of their content as they do where a software
 * canvas may draw them. Same pixels. Both switches are put back afterwards, so no other test sees them.
 */
internal object SoftwareLayers {

    /** Runs [block] (set up, compose and capture a recording) with software-drawable layers. */
    fun <T> during(block: () -> T): T {
        set(true)
        try {
            return block()
        } finally {
            set(false)
        }
    }

    private fun set(software: Boolean) {
        Class.forName("androidx.compose.ui.graphics.AndroidGraphicsContext")
            .getDeclaredMethod("access\$setRenderNodeCompatible\$cp", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(null, !software)
        // A static final decided once from the SDK level, so it is written through Unsafe.
        val field = Class.forName("androidx.compose.ui.graphics.layer.GraphicsViewLayer").getDeclaredField("mayRenderInSoftware")
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val base = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java).invoke(unsafe, field)
        val offset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java).invoke(unsafe, field) as Long
        unsafeClass.getMethod("putBoolean", Any::class.java, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).invoke(unsafe, base, offset, software)
    }
}
