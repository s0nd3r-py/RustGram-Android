package me.s0nd3r.rustgram.presence

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.telegram.messenger.Utilities

/**
 * Lightweight NotificationListenerService required by MediaSessionManager.getActiveSessions
 * and triggers fast throttled media presence updates when external players pause/stop/change track.
 */
class RustMediaNotificationListenerService : NotificationListenerService() {

    private var lastTriggerMs: Long = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        maybeTriggerMediaRefresh(sbn?.packageName)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        maybeTriggerMediaRefresh(sbn?.packageName)
    }

    private fun maybeTriggerMediaRefresh(pkg: String?) {
        if (pkg.isNullOrEmpty() || !RustPresenceManager.isCandidateMusicPackage(pkg)) return
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < 1500L) return
        lastTriggerMs = now
        Utilities.globalQueue.postRunnable({
            RustPresenceManager.detectAndSyncNow()
        }, 350L)
    }
}
