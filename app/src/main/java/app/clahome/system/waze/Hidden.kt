package app.clahome.system.waze

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.view.SurfaceView
import android.view.View
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Reflection into Android 9 hidden framework API. These are framework classes, so R8 keep rules are not
 * needed (they are not in our APK). The app is platform-signed and privileged, which exempts it from the
 * hidden-API enforcement introduced in Android 9.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")
internal object Hidden {

    val activityViewClass: Class<*>? by lazy {
        try {
            Class.forName("android.app.ActivityView")
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private val activityViewStart: Method? by lazy {
        activityViewClass?.let { runCatching { it.getMethod("startActivity", Intent::class.java) }.getOrNull() }
    }

    private val activityViewRelease: Method? by lazy {
        activityViewClass?.let { runCatching { it.getMethod("release") }.getOrNull() }
    }

    private val setLaunchWindowingMode: Method? by lazy {
        runCatching { ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType) }.getOrNull()
    }

    fun newActivityView(context: Context): View? = try {
        activityViewClass?.getConstructor(Context::class.java)?.newInstance(context) as? View
    } catch (e: ReflectiveOperationException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    /** Result of ActivityView.startActivity. NOT_READY = the virtual display isn't created yet; retry. */
    enum class StartResult { STARTED, NOT_READY, FAILED }

    fun startInActivityView(view: View, intent: Intent): Pair<StartResult, String?> {
        val m = activityViewStart ?: return StartResult.FAILED to "startActivity(Intent) missing"
        return try {
            m.invoke(view, intent)
            StartResult.STARTED to null
        } catch (e: InvocationTargetException) {
            when (val cause = e.targetException) {
                // "Trying to start activity before ActivityView is ready."
                is IllegalStateException -> StartResult.NOT_READY to cause.message
                else -> StartResult.FAILED to (cause?.javaClass?.simpleName ?: "error")
            }
        } catch (e: ReflectiveOperationException) {
            StartResult.FAILED to e.javaClass.simpleName
        }
    }

    fun releaseActivityView(view: View) {
        runCatching { activityViewRelease?.invoke(view) }
    }

    private fun activityViewField(name: String): Field? =
        activityViewClass?.let { c -> runCatching { c.getDeclaredField(name).apply { isAccessible = true } }.getOrNull() }

    private val activityViewDisplayField: Field? by lazy { activityViewField("mVirtualDisplay") }
    private val activityViewSurfaceField: Field? by lazy { activityViewField("mSurfaceView") }

    /**
     * The ActivityView's own virtual display (AOSP 9 `ActivityView.mVirtualDisplay`), null until its surface first
     * exists, after release, or if the field can't be read on this ROM. [VirtualDisplay] itself is public API: its
     * `resize` is what ActivityView calls when its surface changes size.
     */
    fun virtualDisplay(view: View): VirtualDisplay? = try {
        activityViewDisplayField?.get(view) as? VirtualDisplay
    } catch (e: ReflectiveOperationException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    /** The ActivityView's SurfaceView (`ActivityView.mSurfaceView`), to follow its surface's life. */
    fun surfaceView(view: View): SurfaceView? = try {
        activityViewSurfaceField?.get(view) as? SurfaceView
    } catch (e: ReflectiveOperationException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private val systemPropertiesGet: Method? by lazy {
        runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java) }.getOrNull()
    }

    /** `android.os.SystemProperties.get`: "" if unset, null if it can't be read. `debug.*` ones adb can set. */
    fun systemProperty(name: String): String? = runCatching { systemPropertiesGet?.invoke(null, name) as? String }.getOrNull()

    private val activityManager: Any? by lazy {
        runCatching { android.app.ActivityManager::class.java.getMethod("getService").invoke(null) }.getOrNull()
    }

    private val getAllStackInfos: Method? by lazy {
        runCatching { Class.forName("android.app.IActivityManager").getMethod("getAllStackInfos") }.getOrNull()
    }

    private val getFocusedStackInfo: Method? by lazy {
        runCatching { Class.forName("android.app.IActivityManager").getMethod("getFocusedStackInfo") }.getOrNull()
    }

    private val stackInfoClass: Class<*>? by lazy {
        runCatching { Class.forName("android.app.ActivityManager\$StackInfo") }.getOrNull()
    }

    private fun stackField(name: String) = runCatching { stackInfoClass?.getField(name) }.getOrNull()
    private val stackDisplayId by lazy { stackField("displayId") }
    private val stackTaskNames by lazy { stackField("taskNames") }
    private val stackTopActivity by lazy { stackField("topActivity") }
    private val stackBounds by lazy { stackField("bounds") }
    private val stackVisible by lazy { stackField("visible") }

    /** One activity stack holding a task of the package: its display, bounds (null if unreadable) and visibility. */
    data class StackSnapshot(val displayId: Int, val bounds: Rect?, val visible: Boolean?)

    /**
     * The activity stacks that hold a task of [pkg] (AOSP 9 `IActivityManager.getAllStackInfos`, needs
     * MANAGE_ACTIVITY_STACKS). Empty = no such task (e.g. its process died and the task went with it). null = the
     * stack list can't be read on this ROM; callers then fall back to weaker evidence.
     */
    fun stacksWithPackage(pkg: String): List<StackSnapshot>? {
        val am = activityManager ?: return null
        val m = getAllStackInfos ?: return null
        val displayField = stackDisplayId ?: return null
        val namesField = stackTaskNames ?: return null
        return try {
            val stacks = m.invoke(am) as? List<*> ?: return null
            stacks.filterNotNull().filter { info ->
                val names = namesField.get(info) as? Array<*>
                val top = stackTopActivity?.get(info) as? android.content.ComponentName
                names.orEmpty().any { (it as? String)?.startsWith("$pkg/") == true } || top?.packageName == pkg
            }.mapNotNull { info ->
                val display = displayField.get(info) as? Int ?: return@mapNotNull null
                StackSnapshot(display, (stackBounds?.get(info) as? Rect)?.let(::Rect), stackVisible?.get(info) as? Boolean)
            }
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: RuntimeException) {
            null // SecurityException without the permission, or a ROM change.
        }
    }

    /** Display ids of [stacksWithPackage]; same null/empty meaning. */
    fun displaysWithPackage(pkg: String): Set<Int>? = stacksWithPackage(pkg)?.map { it.displayId }?.toSet()

    /** Package of the top activity of the focused stack (what the driver sees), or null if it can't be read. */
    fun focusedTopPackage(): String? {
        val am = activityManager ?: return null
        val m = getFocusedStackInfo ?: return null
        val topField = stackTopActivity ?: return null
        return try {
            (topField.get(m.invoke(am) ?: return null) as? android.content.ComponentName)?.packageName
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    private const val TASK_STACK_LISTENER = "android.app.ITaskStackListener"

    /**
     * An `android.app.ITaskStackListener` (AOSP 9, a oneway AIDL interface) without the hidden stub class: a Binder that
     * answers to the interface's descriptor and treats every call as "the task stacks changed" ([onChange], on a
     * binder thread). The arguments aren't read: the caller re-reads the stacks, which says more than any one event and
     * survives the ROM reordering the interface's methods.
     */
    class TaskStackEvents(private val onChange: () -> Unit) : Binder() {
        init {
            attachInterface(null, TASK_STACK_LISTENER)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) {
                onChange()
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val taskStackListenerClass: Class<*>? by lazy { runCatching { Class.forName(TASK_STACK_LISTENER) }.getOrNull() }

    /** `ITaskStackListener.Stub.asInterface(binder)`: the proxy the activity manager's register method takes. */
    private fun asTaskStackListener(binder: IBinder): Any? = runCatching {
        Class.forName("$TASK_STACK_LISTENER\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }.getOrNull()

    private fun callWithListener(method: String, listener: Any): Boolean {
        val am = activityManager ?: return false
        val type = taskStackListenerClass ?: return false
        return try {
            Class.forName("android.app.IActivityManager").getMethod(method, type).invoke(am, listener)
            true
        } catch (e: ReflectiveOperationException) {
            false
        } catch (e: RuntimeException) {
            false // SecurityException without MANAGE_ACTIVITY_STACKS, or a ROM change.
        }
    }

    /**
     * Registers [events] with the activity manager (`IActivityManager.registerTaskStackListener`, needs
     * MANAGE_ACTIVITY_STACKS). Returns the handle for [unregisterTaskStackListener], or null if this ROM won't.
     */
    fun registerTaskStackListener(events: TaskStackEvents): Any? {
        val listener = asTaskStackListener(events) ?: return null
        return if (callWithListener("registerTaskStackListener", listener)) listener else null
    }

    fun unregisterTaskStackListener(handle: Any) {
        callWithListener("unregisterTaskStackListener", handle)
    }

    fun setLaunchWindowingMode(options: ActivityOptions, mode: Int): Boolean {
        val m = setLaunchWindowingMode ?: return false
        return try {
            m.invoke(options, mode)
            true
        } catch (e: ReflectiveOperationException) {
            false
        }
    }
}
