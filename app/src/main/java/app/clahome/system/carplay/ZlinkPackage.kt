package app.clahome.system.carplay

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import android.util.Log
import app.clahome.core.Packages
import java.lang.reflect.InvocationTargetException

/** ZLink's package as CarPlay on demand needs it. Blocking binder calls: call off the main thread. */
internal interface ZlinkPackage {
    /** On the unit, hidden or not. */
    fun isInstalled(): Boolean

    /** The `pm hide` state; null when it can't be read. */
    fun isHidden(): Boolean?

    /** Sets the `pm hide` state. False if the package manager refused (permission) or the call failed. */
    fun setHidden(hidden: Boolean): Boolean

    /** Its launcher activity resolves, so it can be started now. */
    fun isLaunchable(): Boolean
}

/**
 * [ZlinkPackage] through the package manager. Hiding is `PackageManager.setApplicationHiddenSettingAsUser`, a hidden
 * API reached by reflection (allowed: the app is platform-signed). On Android 9 it requires
 * `android.permission.MANAGE_USERS` (signature|privileged, whitelisted in deploy/privapp-permissions-clahome.xml).
 * Hiding doesn't stop ZLink's persistent process (seen on the unit: it survives `pm hide` until the next boot); it
 * makes its activities unresolvable, which is what keeps CarPlay from opening by itself, and a hidden persistent app
 * isn't started at boot.
 */
internal class AndroidZlinkPackage(context: Context, private val pkg: String = Packages.ZLINK) : ZlinkPackage {
    private val pm: PackageManager = context.packageManager

    override fun isInstalled(): Boolean = try {
        // MATCH_UNINSTALLED_PACKAGES also returns hidden packages.
        pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    override fun isHidden(): Boolean? = try {
        val m = pm.javaClass.getMethod("getApplicationHiddenSettingAsUser", String::class.java, UserHandle::class.java)
        m.invoke(pm, pkg, Process.myUserHandle()) as? Boolean
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG, "Can't read ZLink's hidden state: ${failure(e)}")
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "Can't read ZLink's hidden state: ${e.javaClass.simpleName}")
        null
    }

    override fun setHidden(hidden: Boolean): Boolean = try {
        val m = pm.javaClass.getMethod(
            "setApplicationHiddenSettingAsUser",
            String::class.java,
            Boolean::class.javaPrimitiveType,
            UserHandle::class.java,
        )
        // The return value says whether the state changed; asking for the state it already has is a success too.
        m.invoke(pm, pkg, hidden, Process.myUserHandle())
        isHidden()?.let { it == hidden } ?: true
    } catch (e: ReflectiveOperationException) {
        Log.w(TAG, "Couldn't ${if (hidden) "hide" else "unhide"} ZLink: ${failure(e)}")
        false
    } catch (e: RuntimeException) {
        Log.w(TAG, "Couldn't ${if (hidden) "hide" else "unhide"} ZLink: ${e.javaClass.simpleName}")
        false
    }

    override fun isLaunchable(): Boolean = runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)

    private fun failure(e: ReflectiveOperationException): String =
        ((e as? InvocationTargetException)?.targetException ?: e).javaClass.simpleName

    private companion object {
        const val TAG = "CarPlay"
    }
}
