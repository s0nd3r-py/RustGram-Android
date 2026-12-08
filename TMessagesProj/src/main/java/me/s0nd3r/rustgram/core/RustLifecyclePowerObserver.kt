package me.s0nd3r.rustgram.core

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import me.s0nd3r.rustgram.features.RustAutomationManager
import me.s0nd3r.rustgram.presence.RustMediaNotificationListenerService
import me.s0nd3r.rustgram.presence.RustPresenceManager
import me.s0nd3r.rustgram.presence.RustPresenceSync
import org.telegram.messenger.ApplicationLoader
import uz.unnarsx.cherrygram.core.memory.MemoryMonitor
import java.lang.ref.WeakReference

/**
 * Coordinates foreground/background and screen state power transitions so background Doze
 * keeps zero polling timers, MediaSession/UsageStats queries, or open PetRoom WebSockets,
 * while preserving system FCM push delivery cleanly.
 */
object RustLifecyclePowerObserver : Application.ActivityLifecycleCallbacks {

    @Volatile
    private var installed = false

    @Volatile
    private var startedActivities = 0

    @Volatile
    private var screenOn = true

    @Volatile
    private var lastActiveState = true

    private var appRef: WeakReference<Context>? = null

    @JvmStatic
    fun install(app: Application) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            appRef = WeakReference(app.applicationContext)
            screenOn = ApplicationLoader.isScreenOn
            lastActiveState = false
            app.registerActivityLifecycleCallbacks(this)
        }
    }

    @JvmStatic
    fun isActiveForeground(): Boolean = startedActivities > 0 && screenOn

    @JvmStatic
    fun isBackgroundPaused(): Boolean = !isActiveForeground()

    @JvmStatic
    fun onScreenStateChanged(isOn: Boolean) {
        synchronized(this) {
            screenOn = isOn
        }
        evaluateTransition()
    }

    private fun evaluateTransition() {
        val activeNow = isActiveForeground()
        val shouldApply: Boolean
        synchronized(this) {
            shouldApply = activeNow != lastActiveState
            if (shouldApply) {
                lastActiveState = activeNow
            }
        }
        if (!shouldApply) return

        if (activeNow) {
            appRef?.get()?.let { ctx ->
                RustAutomationManager.evaluate(ctx)
            }
            MemoryMonitor.getInstance()?.setPowerPaused(false)
            RustMediaNotificationListenerService.setPowerPaused(false)
            RustPresenceManager.startPolling()
            RustPresenceSync.reconnectPausedPetRoomIfAny()
        } else {
            RustPresenceManager.pauseForBackground()
            RustPresenceSync.disconnectAllPetRoomsForBackground()
            RustMediaNotificationListenerService.setPowerPaused(true)
            MemoryMonitor.getInstance()?.setPowerPaused(true)
        }
    }

    override fun onActivityStarted(activity: Activity) {
        synchronized(this) {
            startedActivities++
            screenOn = ApplicationLoader.isScreenOn
        }
        evaluateTransition()
    }

    override fun onActivityStopped(activity: Activity) {
        synchronized(this) {
            if (startedActivities > 0) startedActivities--
        }
        evaluateTransition()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
