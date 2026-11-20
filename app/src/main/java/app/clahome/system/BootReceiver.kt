package app.clahome.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import app.clahome.CrashGuard

/**
 * BOOT_COMPLETED / LOCKED_BOOT_COMPLETED. Starts [CarCoreService], which keeps the stock launcher's
 * MainService running and the car pipeline alive. Direct-boot aware: before the user is unlocked it does
 * nothing (the service touches credential-encrypted storage); BOOT_COMPLETED follows right after on this
 * unit, which has no lock screen.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED -> Unit
            else -> return
        }
        // Safe mode (app.clahome.CrashGuard): the stock launcher is HOME, start nothing of ours.
        if (CrashGuard.isTripped(context)) return
        val unlocked = context.getSystemService(UserManager::class.java)?.isUserUnlocked != false
        if (unlocked) CarCoreService.start(context)
    }
}
