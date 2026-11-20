package app.clahome.core

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver

/**
 * Everything HomeActivity does besides showing the UI, so the system builder never edits the activity:
 * window flags, keep-screen-on, immersive mode, swallowing the stock launcher's duplicated DPAD/BACK
 * KeyEvents, HOME re-press handling. It is registered as a lifecycle observer of the activity.
 * One instance per activity; don't keep the activity beyond onDestroy.
 */
interface HomeActivityDelegate : DefaultLifecycleObserver {
    /** In onCreate, before setContent. */
    fun onActivityCreated(activity: ComponentActivity, savedInstanceState: Bundle?) {}

    /** HOME pressed while Home is already the top activity arrives here. */
    fun onNewIntent(activity: ComponentActivity, intent: Intent) {}

    fun onWindowFocusChanged(activity: ComponentActivity, hasFocus: Boolean) {}

    /** Return true to consume the event before Compose sees it. */
    fun dispatchKeyEvent(activity: ComponentActivity, event: KeyEvent): Boolean = false
}
