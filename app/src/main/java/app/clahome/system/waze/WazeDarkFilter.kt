package app.clahome.system.waze

import android.graphics.SurfaceTexture
import android.hardware.display.VirtualDisplay
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Makes Waze's night map darker in the panel without touching Waze ([WazeDarkMath] has the maths and the levels).
 *
 * The ActivityView's virtual display normally draws straight into the panel's SurfaceView. With the filter on, the
 * display draws into our SurfaceTexture instead; every frame goes through one shader pass on a GL thread and into
 * the SurfaceView. Waze, its touch input and the panel's geometry are unchanged: only the pixels differ.
 *
 * Its SurfaceHolder callback is added after ActivityView's own (which creates the display, or points it back at the
 * SurfaceView) and after the panel's, so it always takes the display over last. Anything that fails puts the display
 * back on the SurfaceView, so the worst case is the unfiltered map, never a black panel.
 *
 * Full screen moves Waze to the main display, which this doesn't reach; the filter covers the panel only.
 */
internal class WazeDarkFilter(
    private val activityView: View,
    private val surfaceView: SurfaceView,
    private val level: () -> WazeDarkMath.Level,
    private val log: (String) -> Unit,
    private val warn: (String) -> Unit,
) {
    private val thread = HandlerThread("waze-dark").apply { start() }
    private val gl = Handler(thread.looper)

    /** Bumped on every surface loss; a GL task from an older surface does nothing. Main thread writes, GL reads. */
    @Volatile private var generation = 0

    // Everything below belongs to the GL thread.
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture = 0
    private var program = 0
    private var fbo = 0
    private var fboTexture = 0
    private var input: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var display: VirtualDisplay? = null
    private var output: Surface? = null
    private var current = WazeDarkMath.Level.OFF
    private var key: WazeDarkMath.Key? = null
    private var lastKeyAtMs = 0L
    private val texMatrix = FloatArray(16)
    private val readback = ByteBuffer.allocateDirect(SAMPLE_W * SAMPLE_H * 4).order(ByteOrder.nativeOrder())
    private val readbackBytes = ByteArray(SAMPLE_W * SAMPLE_H * 4)
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }

    private val callback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = start(holder)

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        // ActivityView's own callback has just pointed the display at nothing. Our output surface must be let go
        // before this returns (SurfaceView frees it right after), so wait for the GL thread.
        override fun surfaceDestroyed(holder: SurfaceHolder) = stopAndWait(restoreTo = null)
    }

    fun attach() {
        surfaceView.holder.addCallback(callback)
        if (surfaceView.holder.surface?.isValid == true) start(surfaceView.holder)
    }

    /** The ActivityView is being released: hand the display back and stop the thread. */
    fun detach() {
        surfaceView.holder.removeCallback(callback)
        val holder = surfaceView.holder.surface?.takeIf { it.isValid }
        stopAndWait(restoreTo = holder)
        thread.quitSafely()
    }

    private fun start(holder: SurfaceHolder) {
        val lvl = level()
        if (lvl == WazeDarkMath.Level.OFF) return
        val vd = Hidden.virtualDisplay(activityView) ?: return warn("Dark filter: no panel display")
        val out = holder.surface ?: return
        val gen = ++generation
        gl.post { setUp(gen, lvl, vd, out) }
    }

    private fun stopAndWait(restoreTo: Surface?) {
        generation++
        val done = CountDownLatch(1)
        if (!gl.post { tearDown(restoreTo); done.countDown() }) return
        if (!done.await(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) warn("Dark filter: GL thread slow to stop")
    }

    // ---------------------------------------------------------------- GL thread

    private fun setUp(gen: Int, lvl: WazeDarkMath.Level, vd: VirtualDisplay, out: Surface) {
        if (gen != generation) return
        tearDown(restoreTo = null, detachDisplay = false)
        try {
            initEgl()
            texture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            program = buildProgram()
            initFbo()
            val st = SurfaceTexture(texture)
            val size = android.graphics.Point().also { p -> vd.display?.getRealSize(p) }
            if (size.x > 0 && size.y > 0) st.setDefaultBufferSize(size.x, size.y)
            st.setOnFrameAvailableListener({ if (gen == generation) draw() }, gl)
            input = st
            inputSurface = Surface(st)
            display = vd
            output = out
            current = lvl
            key = null
            lastKeyAtMs = 0L
            vd.surface = inputSurface
            connectWindow(gen, attempt = 0)
        } catch (e: RuntimeException) {
            warn("Dark filter off: ${e.javaClass.simpleName} ${e.message}")
            tearDown(restoreTo = out)
        }
    }

    /**
     * The SurfaceView's surface is free once the display has let go of it, which takes a display transaction or
     * two: until then eglCreateWindowSurface fails, so try again shortly.
     */
    private fun connectWindow(gen: Int, attempt: Int) {
        if (gen != generation) return
        val out = output ?: return
        val attribs = intArrayOf(EGL14.EGL_NONE)
        val surface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, out, attribs, 0)
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) {
            if (attempt < CONNECT_ATTEMPTS) {
                gl.postDelayed({ connectWindow(gen, attempt + 1) }, CONNECT_RETRY_MS)
            } else {
                warn("Dark filter off: panel surface busy (egl 0x${Integer.toHexString(EGL14.eglGetError())})")
                tearDown(restoreTo = out)
            }
            return
        }
        window = surface
        log("Dark filter on (${current.name.lowercase()}) after ${attempt + 1} tries")
        draw()
    }

    private fun draw() {
        val st = input ?: return
        if (window == EGL14.EGL_NO_SURFACE) {
            // Not connected yet: still consume the frame so the display isn't held up.
            runCatching { st.updateTexImage() }
            return
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, window, window, eglContext)) return
        try {
            st.updateTexImage()
        } catch (e: RuntimeException) {
            return
        }
        st.getTransformMatrix(texMatrix)
        val now = SystemClock.uptimeMillis()
        if (key == null || now - lastKeyAtMs >= KEY_EVERY_MS) {
            lastKeyAtMs = now
            sampleKey()
        }
        val w = IntArray(1)
        val h = IntArray(1)
        EGL14.eglQuerySurface(eglDisplay, window, EGL14.EGL_WIDTH, w, 0)
        EGL14.eglQuerySurface(eglDisplay, window, EGL14.EGL_HEIGHT, h, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, w[0], h[0])
        drawQuad(filtered = true)
        EGL14.eglSwapBuffers(eglDisplay, window)
    }

    /** The unfiltered frame into a small target, read back, and its most common colour becomes the key. */
    private fun sampleKey() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, SAMPLE_W, SAMPLE_H)
        drawQuad(filtered = false)
        readback.position(0)
        GLES20.glReadPixels(0, 0, SAMPLE_W, SAMPLE_H, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readback)
        readback.position(0)
        readback.get(readbackBytes)
        val found = WazeDarkMath.findKey(readbackBytes, SAMPLE_W * SAMPLE_H) ?: return
        if (found.active != key?.active) log(if (found.active) "Dark filter: night map" else "Dark filter: day map, passing through")
        key = found
    }

    private fun drawQuad(filtered: Boolean) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexMatrix"), 1, false, texMatrix, 0)
        val k = key
        val amount = if (filtered && k != null && k.active) 1f else 0f
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uAmount"), amount)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "uKey"), k?.r ?: 0f, k?.g ?: 0f, k?.b ?: 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uFloor"), current.floor)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uKeyBand"), current.keyNear, current.keyFar)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uValueBand"), current.valueLo, current.valueHi)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        GLES20.glEnableVertexAttribArray(pos)
        quad.position(0)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(pos)
    }

    /**
     * [restoreTo]: where the display draws from now on (the SurfaceView, or null when that surface is gone).
     * [detachDisplay] false only when setting up again, where the display is pointed at the new input anyway.
     */
    private fun tearDown(restoreTo: Surface?, detachDisplay: Boolean = true) {
        input?.setOnFrameAvailableListener(null)
        // Order: our EGL window lets go of the SurfaceView's surface, then the display moves off our input (onto that
        // surface, or nothing), and only then does the input go away.
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, window)
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbuffer)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(eglDisplay)
        }
        if (detachDisplay) display?.let { vd -> runCatching { vd.surface = restoreTo?.takeIf { it.isValid } } }
        display = null
        output = null
        inputSurface?.release()
        input?.release()
        inputSurface = null
        input = null
        window = EGL14.EGL_NO_SURFACE
        pbuffer = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglConfig = null
        texture = 0
        program = 0
        fbo = 0
        fboTexture = 0
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no EGL config" }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        // A 1x1 pbuffer keeps the context current while the window surface isn't connected yet.
        pbuffer = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)) { "eglMakeCurrent" }
    }

    private fun newTexture(target: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(target, ids[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun initFbo() {
        fboTexture = newTexture(GLES20.GL_TEXTURE_2D)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SAMPLE_W, SAMPLE_H, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        val ids = IntArray(1)
        GLES20.glGenFramebuffers(1, ids, 0)
        fbo = ids[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTexture, 0)
        check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { "sample target" }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun buildProgram(): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: ${GLES20.glGetShaderInfoLog(s)}" }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, WazeDarkMath.VERTEX_SHADER))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, WazeDarkMath.FRAGMENT_SHADER))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: ${GLES20.glGetProgramInfoLog(p)}" }
        return p
    }

    private companion object {
        const val SAMPLE_W = 64
        const val SAMPLE_H = 36
        const val KEY_EVERY_MS = 1_500L
        const val CONNECT_RETRY_MS = 20L
        const val CONNECT_ATTEMPTS = 50 // ~1 s
        const val STOP_TIMEOUT_MS = 500L
    }
}
