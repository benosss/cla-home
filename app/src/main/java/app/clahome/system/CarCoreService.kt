package app.clahome.system

import android.content.Intent
import androidx.lifecycle.LifecycleService
import app.clahome.appGraph

/**
 * Long-lived service that keeps the car pipeline (log reader, overlays, handoff triggers) running while
 * Home isn't visible (owner: system builder). Stub: starts the graph and stays sticky; the real one runs
 * in the foreground.
 */
class CarCoreService : LifecycleService() {
    override fun onCreate() {
        super.onCreate()
        appGraph.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }
}
