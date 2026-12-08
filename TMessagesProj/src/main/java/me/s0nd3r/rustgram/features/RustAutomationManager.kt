package me.s0nd3r.rustgram.features

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import me.s0nd3r.rustgram.presence.RustPresenceManager
import org.telegram.messenger.UserConfig
import java.util.Calendar

/**
 * Evaluates battery, metered-network, night-schedule, and Focus Timer automation rules
 * without background wakelocks. Triggers presence refresh only on state transitions.
 */
object RustAutomationManager {

    @Volatile
    private var initialized = false

    @Volatile
    var lastBatteryPct: Int = 100
        private set

    @Volatile
    var isCharging: Boolean = false
        private set

    @Volatile
    var isCellularMetered: Boolean = false
        private set

    @JvmStatic
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            try {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                    addAction(ConnectivityManager.CONNECTIVITY_ACTION)
                }
                context.applicationContext.registerReceiver(object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent?) {
                        if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused()) {
                            return
                        }
                        evaluate(ctx)
                    }
                }, filter)
                evaluate(context.applicationContext)
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun evaluate(context: Context) {
        val prevSuppressed = RustControlCenterConfig.isPresenceSuppressedByAutomation()

        // 1. Battery state
        try {
            val batt = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (batt != null) {
                val level = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = batt.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val status = batt.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                if (level >= 0) {
                    lastBatteryPct = (level * 100) / scale
                }
                isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                RustControlCenterConfig.runtimeBatteryEcoActive =
                    RustControlCenterConfig.autoEcoOnLowBattery &&
                    !isCharging &&
                    lastBatteryPct <= RustControlCenterConfig.batteryEcoThreshold
            }
        } catch (_: Throwable) {
        }

        // 2. Network state
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork
            val caps = if (net != null) cm.getNetworkCapabilities(net) else null
            isCellularMetered = caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            RustControlCenterConfig.runtimeCellularSuppressed =
                RustControlCenterConfig.pausePresenceOnCellular && isCellularMetered
        } catch (_: Throwable) {
        }

        // 3. Night quiet schedule + Focus Timer
        try {
            val cal = Calendar.getInstance()
            val h = cal.get(Calendar.HOUR_OF_DAY)
            val start = RustControlCenterConfig.quietStartHour
            val end = RustControlCenterConfig.quietEndHour
            val inQuiet = if (start < end) {
                h in start until end
            } else if (start > end) {
                h >= start || h < end
            } else {
                false
            }
            RustControlCenterConfig.runtimeQuietScheduleActive =
                RustControlCenterConfig.quietScheduleEnabled && inQuiet
            RustControlCenterConfig.isFocusModeActive()
        } catch (_: Throwable) {
        }

        val nowSuppressed = RustControlCenterConfig.isPresenceSuppressedByAutomation()
        if (prevSuppressed != nowSuppressed && UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated) {
            RustPresenceManager.detectAndSyncNow(UserConfig.selectedAccount)
        }
    }

    @JvmStatic
    fun startFocusTimerMinutes(minutes: Int) {
        val until = if (minutes <= 0) 0L else System.currentTimeMillis() + minutes * 60_000L
        RustControlCenterConfig.focusModeUntilMs = until
        RustControlCenterConfig.recordChange("focus", "Focus Timer", "", if (minutes <= 0) "off" else "${minutes}m")
        if (UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated) {
            RustPresenceManager.detectAndSyncNow(UserConfig.selectedAccount)
        }
    }

    @JvmStatic
    fun isNightHoursNow(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return h >= 23 || h < 7
    }
}
