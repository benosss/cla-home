package app.clahome.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * BOOT_COMPLETED / LOCKED_BOOT_COMPLETED (owner: system builder). Direct-boot aware: on
 * LOCKED_BOOT_COMPLETED it must not touch credential-encrypted storage (tokens, prefs).
 * Stub: does nothing. The real one makes sure the stock launcher's MainService runs and starts CarCoreService.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED -> Unit
            else -> return
        }
    }
}
