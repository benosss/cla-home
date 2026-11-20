package app.clahome.system.waze

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.view.View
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

    /**
     * Display ids of the activity stacks that hold a task of [pkg] (AOSP 9 `IActivityManager.getAllStackInfos`, needs
     * MANAGE_ACTIVITY_STACKS). Empty = no such task (e.g. its process died and the task went with it). null = the
     * stack list can't be read on this ROM; callers then fall back to weaker evidence.
     */
    fun displaysWithPackage(pkg: String): Set<Int>? {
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
            }.mapNotNull { displayField.get(it) as? Int }.toSet()
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: RuntimeException) {
            null // SecurityException without the permission, or a ROM change.
        }
    }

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
