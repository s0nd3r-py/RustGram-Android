package me.s0nd3r.rustgram.presence

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Lightweight passive NotificationListenerService declaration required by Android
 * MediaSessionManager.getActiveSessions(ComponentName) to read third-party players
 * (Spotify, Yandex Music, YouTube Music, Apple Music, SoundCloud, etc.) cleanly.
 */
class RustMediaNotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Intentionally passive; MediaSessionManager reads active playback directly when needed.
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Intentionally passive.
    }
}
