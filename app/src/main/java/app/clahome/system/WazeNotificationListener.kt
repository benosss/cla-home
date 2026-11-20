package app.clahome.system

import android.service.notification.NotificationListenerService

/**
 * Reads Waze's ongoing navigation notification for the next-turn chip (owner: system builder).
 * Needs notification access granted at deploy time (`cmd notification allow_listener`). Stub: does nothing.
 */
class WazeNotificationListener : NotificationListenerService()
