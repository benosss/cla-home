package app.clahome.system

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import app.clahome.CrashGuard
import app.clahome.appGraph
import app.clahome.appServices
import app.clahome.core.AppServices
import app.clahome.core.NextTurn
import app.clahome.core.NextTurnSource
import app.clahome.core.Packages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reads Waze's ongoing navigation notification for the next-turn chip (docs/REQUIREMENTS.md C3). Needs
 * notification access, granted at deploy time
 * (`cmd notification allow_listener app.clahome/app.clahome.system.WazeNotificationListener`).
 *
 * Only Waze's notifications are looked at; nothing is stored or logged (street names are locations).
 * Text comes from the standard extras; if Waze uses a custom layout without them, the RemoteViews are inflated
 * (in our process, never attached to a window) and their TextViews read.
 */
class WazeNotificationListener : NotificationListenerService() {

    private val source: WazeNextTurnSource? get() = applicationContext.appServices.nextTurn as? WazeNextTurnSource

    /**
     * At every ACC off the stock launcher force-stops us. Android restarts our process at once to rebind this
     * listener, but nothing else starts the app graph (CarCoreService, the car log, the wake recovery, the handoff)
     * until HOME is pressed, so the next wake went unseen (car test 2026-11-23: Spotify stayed full screen). Start it
     * here; [AppGraph.start] runs once per process.
     */
    override fun onCreate() {
        super.onCreate()
        if (!CrashGuard.isTripped(this)) appGraph.start()
    }

    override fun onListenerConnected() {
        val src = source ?: return
        src.clear()
        runCatching { activeNotifications }.getOrNull().orEmpty()
            .filter { it.packageName == Packages.WAZE }
            .forEach { src.post(it.key, parse(it)) }
    }

    override fun onListenerDisconnected() {
        source?.clear()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != Packages.WAZE) return
        source?.post(sbn.key, parse(sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == Packages.WAZE) source?.post(sbn.key, null)
    }

    private fun parse(sbn: StatusBarNotification): NextTurn? {
        if (!sbn.isOngoing) return null
        val n = sbn.notification
        val now = applicationContext.appServices.env.clock.nowMs()
        val extras = n.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
        val body = listOfNotNull(
            extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
            extras.getCharSequence(Notification.EXTRA_INFO_TEXT),
            extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT),
        ) + extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().filterNotNull() + listOfNotNull(n.tickerText)
        NextTurnParser.parse(title, body.distinct().joinToString(" · ").ifEmpty { null }, now)?.let { return it }

        @Suppress("DEPRECATION") // contentView/bigContentView are how custom layouts arrive on API 28.
        val views = listOfNotNull(n.bigContentView, n.contentView)
        for (rv in views) {
            val texts = remoteViewTexts(rv)
            if (texts.isEmpty()) continue
            NextTurnParser.parse(texts.first(), texts.drop(1).joinToString(" · ").ifEmpty { null }, now)?.let { return it }
        }
        return null
    }

    /** Visible TextView texts of another app's RemoteViews, in layout order. Empty on any failure. */
    private fun remoteViewTexts(rv: RemoteViews): List<String> = try {
        val root = rv.apply(applicationContext, FrameLayout(applicationContext))
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) v.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        out.take(MAX_TEXTS)
    } catch (_: Exception) {
        emptyList() // RemoteViews.ActionException, missing resources, SecurityException, ...
    }

    private companion object {
        const val MAX_TEXTS = 12
    }
}

/**
 * Fed by [WazeNotificationListener]. Tracks each Waze notification by key, so an update that is no longer a
 * turn instruction (route finished, "Drive safely") or a removal clears the chip. Null when not navigating or
 * without notification access.
 */
internal class WazeNextTurnSource(@Suppress("UNUSED_PARAMETER") graph: AppServices? = null) : NextTurnSource {
    private val byKey = LinkedHashMap<String, NextTurn>()
    private val _nextTurn = MutableStateFlow<NextTurn?>(null)
    override val nextTurn: StateFlow<NextTurn?> = _nextTurn.asStateFlow()

    @Synchronized
    fun post(key: String, turn: NextTurn?) {
        if (turn == null) byKey.remove(key) else byKey[key] = turn
        _nextTurn.value = byKey.values.maxByOrNull { it.updatedAtMs }
    }

    @Synchronized
    fun clear() {
        byKey.clear()
        _nextTurn.value = null
    }
}
