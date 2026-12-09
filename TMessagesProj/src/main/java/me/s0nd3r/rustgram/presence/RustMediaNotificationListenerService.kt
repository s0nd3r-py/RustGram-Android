package me.s0nd3r.rustgram.presence

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.telegram.messenger.Utilities

/**
 * NotificationListenerService required by MediaSessionManager.getActiveSessions,
 * subscribing to live MediaSession callbacks for near-instant play/pause/track presence updates.
 */
class RustMediaNotificationListenerService : NotificationListenerService() {

    companion object {
        @Volatile
        private var instance: RustMediaNotificationListenerService? = null

        @JvmStatic
        fun setPowerPaused(paused: Boolean) {
            val svc = instance ?: return
            svc.mainHandler.post {
                if (paused) {
                    svc.mainHandler.removeCallbacks(svc.syncRunnable)
                    svc.unregisterSessionListener()
                } else if (svc.listenerConnected) {
                    svc.registerSessionListener()
                    svc.scheduleDebouncedSync(200L)
                }
            }
        }
    }

    private var lastTriggerMs: Long = 0L
    private var lastSyncedState: Int = -1
    private var lastMetadataKey: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    private var sessionManager: MediaSessionManager? = null
    private val trackedControllers = ArrayList<MediaController>()
    private var listenerConnected = false

    private val syncRunnable = Runnable {
        Utilities.globalQueue.postRunnable {
            RustPresenceManager.detectAndSyncNow()
        }
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val st = state?.state ?: PlaybackState.STATE_NONE
            if (st == lastSyncedState) {
                return
            }
            lastSyncedState = st
            scheduleDebouncedSync(260L)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: ""
            val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: ""
            val metaKey = "$title|$artist"
            if (metaKey == lastMetadataKey) {
                return
            }
            lastMetadataKey = metaKey
            scheduleDebouncedSync(220L)
        }

        override fun onSessionDestroyed() {
            scheduleDebouncedSync(180L)
            refreshRegisteredControllers()
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindControllers(controllers)
        scheduleDebouncedSync(180L)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        listenerConnected = true
        if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isActiveForeground()) {
            registerSessionListener()
            scheduleDebouncedSync(250L)
        }
    }

    override fun onListenerDisconnected() {
        listenerConnected = false
        unregisterSessionListener()
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        listenerConnected = false
        unregisterSessionListener()
        if (instance === this) instance = null
        mainHandler.removeCallbacks(syncRunnable)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        maybeTriggerMediaRefresh(sbn?.packageName)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        maybeTriggerMediaRefresh(sbn?.packageName)
    }

    private fun registerSessionListener() {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            sessionManager = msm
            val comp = ComponentName(this, RustMediaNotificationListenerService::class.java)
            try {
                msm.removeOnActiveSessionsChangedListener(activeSessionsListener)
            } catch (_: Throwable) {
            }
            msm.addOnActiveSessionsChangedListener(activeSessionsListener, comp, mainHandler)
            refreshRegisteredControllers()
        } catch (_: Throwable) {
        }
    }

    private fun refreshRegisteredControllers() {
        if (!listenerConnected) return
        try {
            val msm = sessionManager ?: return
            val comp = ComponentName(this, RustMediaNotificationListenerService::class.java)
            bindControllers(msm.getActiveSessions(comp))
        } catch (_: Throwable) {
        }
    }

    private fun bindControllers(controllers: List<MediaController>?) {
        for (c in trackedControllers) {
            try {
                c.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {
            }
        }
        trackedControllers.clear()
        if (controllers == null) return
        for (c in controllers) {
            val pkg = c.packageName ?: ""
            if (pkg.isEmpty() || !RustPresenceManager.isCandidateMusicPackage(pkg)) continue
            try {
                c.registerCallback(controllerCallback, mainHandler)
                trackedControllers.add(c)
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterSessionListener() {
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
        } catch (_: Throwable) {
        }
        for (c in trackedControllers) {
            try {
                c.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {
            }
        }
        trackedControllers.clear()
    }

    private fun scheduleDebouncedSync(delayMs: Long) {
        if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused()) {
            mainHandler.removeCallbacks(syncRunnable)
            return
        }
        mainHandler.removeCallbacks(syncRunnable)
        mainHandler.postDelayed(syncRunnable, delayMs)
    }

    private fun maybeTriggerMediaRefresh(pkg: String?) {
        if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused()) return
        if (pkg.isNullOrEmpty() || !RustPresenceManager.isCandidateMusicPackage(pkg)) return
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < 800L) return
        lastTriggerMs = now
        scheduleDebouncedSync(220L)
    }
}
