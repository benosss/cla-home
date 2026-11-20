package app.clahome.system

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.clahome.appServices
import app.clahome.core.AppServices
import app.clahome.core.NextTurn
import app.clahome.core.NextTurnSource
import app.clahome.core.Packages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reads Waze's ongoing navigation notification for the next-turn chip. Needs notification access granted at
 * deploy time (`cmd notification allow_listener app.clahome/app.clahome.system.WazeNotificationListener`).
 * Only Waze's notifications are looked at; nothing is stored or logged.
 */
class WazeNotificationListener : NotificationListenerService() {

    private val source: WazeNextTurnSource? get() = applicationContext.appServices.nextTurn as? WazeNextTurnSource

    override fun onListenerConnected() {
        val waze = runCatching { activeNotifications }.getOrNull().orEmpty().filter { it.packageName == Packages.WAZE }
        source?.update(waze.firstNotNullOfOrNull(::parse))
    }

    override fun onListenerDisconnected() {
        source?.update(null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != Packages.WAZE) return
        parse(sbn)?.let { source?.update(it) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == Packages.WAZE && sbn.isOngoing) source?.update(null)
    }

    private fun parse(sbn: StatusBarNotification): NextTurn? {
        if (!sbn.isOngoing) return null
        val extras = sbn.notification.extras
        return NextTurnParser.parse(
            extras.getCharSequence(Notification.EXTRA_TITLE),
            extras.getCharSequence(Notification.EXTRA_TEXT) ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            applicationContext.appServices.env.clock.nowMs(),
        )
    }
}

/** Fed by [WazeNotificationListener]; null when not navigating or without notification access. */
internal class WazeNextTurnSource(@Suppress("UNUSED_PARAMETER") graph: AppServices) : NextTurnSource {
    private val _nextTurn = MutableStateFlow<NextTurn?>(null)
    override val nextTurn: StateFlow<NextTurn?> = _nextTurn.asStateFlow()

    fun update(turn: NextTurn?) {
        _nextTurn.value = turn
    }
}
