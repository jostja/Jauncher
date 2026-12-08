package app.olauncher.helper.widgets

import android.service.notification.NotificationListenerService

/**
 * Does nothing by itself. Android only hands out the list of active media sessions
 * (used by the Spotify widget) to apps that have notification access, which needs this service.
 */
class MediaNotificationListener : NotificationListenerService()
