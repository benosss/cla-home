package app.clahome.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.clahome.appServices

/**
 * Manifest receiver for the stock MCU (ACC on/off) and ZLink broadcasts. Exported because the senders
 * broadcast implicitly, so ANY app can send these: the intent is untrusted. It is only handed to
 * [app.clahome.core.StockEventSource.onBroadcast], which parses known actions and string extras.
 */
class StockEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.appServices.stockEvents.onBroadcast(intent)
    }
}
