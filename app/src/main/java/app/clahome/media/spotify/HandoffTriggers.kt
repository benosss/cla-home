package app.clahome.media.spotify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import app.clahome.core.AppServices
import app.clahome.core.HandoffReason
import app.clahome.core.StockEvent
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The handoff triggers owned by the media area (REQUIREMENTS D4 "on car start, screen wake or plug-in"), on top
 * of the network/USB/Bluetooth ones CarCoreService fires:
 * - CAR_WAKE: the MCU's ACC-on broadcast or log line (`StockEvent.Wake`), or the standby state ending. Each
 *   ignition-on is usually a cold boot (BOOT), but the stock firmware also has an ACC wake path.
 * - SCREEN_ON: the screen turning on (`Intent.ACTION_SCREEN_ON`, a protected broadcast only the system sends;
 *   it can only be received by a runtime receiver).
 *
 * Duplicates are harmless: [HandoffScheduler] collapses a burst of triggers into one run.
 */
internal class HandoffTriggers(private val graph: AppServices, private val fire: (HandoffReason) -> Unit) {

    fun start() {
        val scope = graph.env.scope
        scope.launch {
            graph.stockEvents.events.collect { if (it is StockEvent.Wake) fire(HandoffReason.CAR_WAKE) }
        }
        scope.launch {
            graph.stockEvents.status.map { it.standby }.distinctUntilChanged().drop(1).filter { !it }.collect {
                fire(HandoffReason.CAR_WAKE)
            }
        }
        scope.launch(graph.env.dispatchers.main) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_ON) fire(HandoffReason.SCREEN_ON)
                }
            }
            // Protected system broadcast: only the system can send it, so the export flag grants nothing.
            ContextCompat.registerReceiver(
                graph.env.context,
                receiver,
                IntentFilter(Intent.ACTION_SCREEN_ON),
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
    }
}
