package app.clahome.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.clahome.CrashGuard
import app.clahome.appServices
import app.clahome.core.StockEvent

/**
 * Manifest receiver for the stock MCU ACC on/off broadcasts. Exported because the stock launcher broadcasts
 * implicitly, but protected: the manifest requires [StockEvent.MCU_SENDER_PERMISSION] from the sender, a platform
 * signature permission that only the stock launcher (system uid) holds (REQUIREMENTS I2). Only the MCU actions are
 * passed on; [app.clahome.core.StockEventSource.onBroadcast] parses them.
 */
class StockEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != StockEvent.ACTION_WAKE && intent.action != StockEvent.ACTION_STANDBY) return
        if (CrashGuard.isTripped(context)) return
        context.appServices.stockEvents.onBroadcast(intent)
    }
}

/**
 * Manifest receiver for ZLink's (CarPlay) status broadcasts. ZLink is a normal app, so the sender can't be checked
 * and ANY app can send this: the intent is untrusted. Only known string extras are read, and its one effect (sending
 * an unrequested CarPlay back behind Home) is rate limited by SystemControlsImpl.
 */
class ZlinkEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != StockEvent.ACTION_ZLINK) return
        if (CrashGuard.isTripped(context)) return
        context.appServices.stockEvents.onBroadcast(intent)
    }
}
