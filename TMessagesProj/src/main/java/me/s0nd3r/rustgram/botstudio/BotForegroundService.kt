package me.s0nd3r.rustgram.botstudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import me.s0nd3r.rustgram.botstudio.contract.BotExecutionControl
import me.s0nd3r.rustgram.botstudio.contract.BotExitResult
import me.s0nd3r.rustgram.botstudio.contract.BotLogSink
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground Service hosting isolated worker threads for active RustGram Bot Studio bots.
 * Supports start, pause, resume, restart, pip package installation, real-time log streaming,
 * and automatic missing-package / syntax-fix suggestions.
 */
class BotForegroundService : Service() {

    interface StatusListener {
        fun onBotStateChanged(botId: String, snapshot: BotRuntimeSnapshot)
        fun onBotLogAppended(botId: String, entry: BotLogEntry)
    }

    private class BotWorkerHandle(val botId: String) : BotExecutionControl {
        val stopRequested = AtomicBoolean(false)
        val paused = AtomicBoolean(false)
        val pauseLock = Object()
        @Volatile var thread: Thread? = null
        @Volatile var startedAtMs: Long = System.currentTimeMillis()
        @Volatile var state: BotRunState = BotRunState.STARTING
        @Volatile var errorSummary: String? = null
        @Volatile var missingPackage: String? = null
        @Volatile var autoFix: me.s0nd3r.rustgram.botstudio.contract.BotAutoFix? = null
        @Volatile var lastExitCode: Int = 0

        override fun isStopRequested(): Boolean = stopRequested.get()
        override fun isPaused(): Boolean = paused.get()
        override fun waitIfPaused() {
            synchronized(pauseLock) {
                while (paused.get() && !stopRequested.get()) {
                    try {
                        pauseLock.wait(250L)
                    } catch (_: InterruptedException) {
                        if (stopRequested.get()) throw InterruptedException()
                    }
                }
            }
        }

        fun snapshot(): BotRuntimeSnapshot = BotRuntimeSnapshot(
            botId = botId,
            state = state,
            startedAtMs = startedAtMs,
            lastExitCode = lastExitCode,
            errorSummary = errorSummary,
            missingPackage = missingPackage,
            autoFix = autoFix
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        when (intent?.action) {
            ACTION_START_BOT -> {
                val botId = intent.getStringExtra(EXTRA_BOT_ID)
                if (!botId.isNullOrEmpty()) launchWorker(botId)
            }
            ACTION_STOP_BOT -> {
                val botId = intent.getStringExtra(EXTRA_BOT_ID)
                if (!botId.isNullOrEmpty()) stopWorker(botId)
            }
            ACTION_PAUSE_BOT -> {
                val botId = intent.getStringExtra(EXTRA_BOT_ID)
                if (!botId.isNullOrEmpty()) pauseWorker(botId)
            }
            ACTION_RESUME_BOT -> {
                val botId = intent.getStringExtra(EXTRA_BOT_ID)
                if (!botId.isNullOrEmpty()) resumeWorker(botId)
            }
            ACTION_PAUSE_ALL -> {
                for (h in workers.values) {
                    if (h.state == BotRunState.RUNNING) pauseWorker(h.botId)
                }
            }
            ACTION_STOP_ALL -> {
                stopAllWorkers()
            }
        }
        updateNotificationOrStop()
        return START_NOT_STICKY
    }

    private fun launchWorker(botId: String) {
        val project = BotStorageManager.getBot(botId) ?: return
        val token = BotSecretVault.getBotToken(botId)
        val existing = workers[botId]
        if (existing != null && (existing.state == BotRunState.RUNNING || existing.state == BotRunState.STARTING || existing.state == BotRunState.PAUSED)) {
            return
        }

        val handle = BotWorkerHandle(botId)
        workers[botId] = handle
        emitSnapshot(handle)

        val t = Thread({
            val sink = object : BotLogSink {
                override fun onStdout(line: String) = appendLog(botId, false, line, token)
                override fun onStderr(line: String) = appendLog(botId, true, line, token)
            }
            appendLog(botId, false, "[start] ${project.name} (${project.language.displayName})", token)
            val result: BotExitResult = when (project.language) {
                BotLanguage.PYTHON -> {
                    val provider = BotModuleManager.getOrLoadProvider(applicationContext)
                    if (provider == null) {
                        val msg = pythonRuntimeUnavailableMessage(applicationContext)
                        sink.onStderr(msg)
                        BotModuleManager.getLastError()?.let { sink.onStderr(it) }
                        BotExitResult(1, null, msg, null)
                    } else {
                        handle.state = BotRunState.RUNNING
                        handle.startedAtMs = System.currentTimeMillis()
                        emitSnapshot(handle)
                        updateNotificationOrStop()
                        provider.runScript(
                            project.id,
                            BotStorageManager.getSrcDir(project.id),
                            BotStorageManager.getVenvDir(project.id),
                            BotStorageManager.getDataDir(project.id),
                            project.entryFile,
                            token,
                            emptyMap(),
                            sink,
                            handle
                        )
                    }
                }
                BotLanguage.JAVASCRIPT -> {
                    handle.state = BotRunState.RUNNING
                    handle.startedAtMs = System.currentTimeMillis()
                    emitSnapshot(handle)
                    updateNotificationOrStop()
                    JsBotRuntime.runScript(
                        project.id,
                        BotStorageManager.getSrcDir(project.id),
                        project.entryFile,
                        token,
                        sink,
                        handle
                    )
                }
                else -> {
                    val msg = "Язык ${project.language.displayName} сейчас работает как шаблон проекта. Прямое выполнение поддерживается для Python 3.11 и JavaScript."
                    sink.onStderr(msg)
                    BotExitResult(1, null, msg, null)
                }
            }

            handle.lastExitCode = result.exitCode
            handle.missingPackage = result.missingPackage
            handle.errorSummary = result.errorSummary
            handle.autoFix = result.autoFix
            handle.state = if (result.exitCode != 0 && !handle.stopRequested.get()) BotRunState.ERROR else BotRunState.STOPPED
            appendLog(
                botId,
                result.exitCode != 0 && !handle.stopRequested.get(),
                "[stop] код выхода ${result.exitCode}",
                token
            )
            emitSnapshot(handle)
            updateNotificationOrStop()
        }, "BotWorker-$botId")
        handle.thread = t
        t.start()
    }

    private fun pauseWorker(botId: String) {
        val h = workers[botId] ?: return
        if (h.state == BotRunState.RUNNING) {
            h.paused.set(true)
            h.state = BotRunState.PAUSED
            appendLog(botId, false, "[pause] Бот на паузе", null)
            emitSnapshot(h)
            updateNotificationOrStop()
        }
    }

    private fun resumeWorker(botId: String) {
        val h = workers[botId] ?: return
        if (h.state == BotRunState.PAUSED) {
            h.paused.set(false)
            synchronized(h.pauseLock) { h.pauseLock.notifyAll() }
            h.state = BotRunState.RUNNING
            appendLog(botId, false, "[resume] Бот возобновлён", null)
            emitSnapshot(h)
            updateNotificationOrStop()
        }
    }

    private fun stopWorker(botId: String) {
        val h = workers[botId] ?: return
        h.stopRequested.set(true)
        h.paused.set(false)
        synchronized(h.pauseLock) { h.pauseLock.notifyAll() }
        val proj = BotStorageManager.getBot(botId)
        if (proj?.language == BotLanguage.PYTHON) {
            BotModuleManager.getOrLoadProvider(applicationContext)?.requestStop(botId)
        }
        h.thread?.interrupt()
        h.state = BotRunState.STOPPED
        emitSnapshot(h)
        updateNotificationOrStop()
    }

    private fun stopAllWorkers() {
        for (id in workers.keys.toList()) {
            stopWorker(id)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotificationOrStop() {
        AndroidUtilities.runOnUIThread {
            val activeCount = workers.values.count {
                it.state == BotRunState.RUNNING || it.state == BotRunState.STARTING || it.state == BotRunState.PAUSED || it.state == BotRunState.INSTALLING_DEPS
            }
            if (activeCount == 0) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@runOnUIThread
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Bot Studio",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Фоновая работа Telegram-ботов RustGram Bot Studio"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val active = workers.values.filter {
            it.state == BotRunState.RUNNING || it.state == BotRunState.STARTING || it.state == BotRunState.PAUSED
        }
        val pausedCount = active.count { it.state == BotRunState.PAUSED }
        val runningCount = active.size - pausedCount
        val title = when {
            runningCount > 0 -> "Bot Studio · Активно ботов: $runningCount"
            pausedCount > 0 -> "Bot Studio · На паузе: $pausedCount"
            else -> "Bot Studio"
        }
        val names = active.mapNotNull { BotStorageManager.getBot(it.botId)?.username?.let { u -> "@$u" } }
            .take(3).joinToString(", ")
        val openIntent = Intent(this, LaunchActivity::class.java).apply {
            action = ACTION_OPEN_BOT_STUDIO
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this, 9001, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pausePi = PendingIntent.getService(
            this, 9002,
            Intent(this, BotForegroundService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 9003,
            Intent(this, BotForegroundService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(CGResourcesHelper.getProperNotificationIcon())
            .setContentTitle(title)
            .setContentText(names.ifEmpty { "Запуск и мониторинг ботов на устройстве" })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "Пауза", pausePi)
            .addAction(0, "Стоп все", stopPi)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "rustgram_bot_studio"
        const val NOTIF_ID = 94210
        const val ACTION_OPEN_BOT_STUDIO = "me.s0nd3r.rustgram.OPEN_BOT_STUDIO"

        private const val ACTION_START_BOT = "me.s0nd3r.rustgram.bot.START"
        private const val ACTION_STOP_BOT = "me.s0nd3r.rustgram.bot.STOP"
        private const val ACTION_PAUSE_BOT = "me.s0nd3r.rustgram.bot.PAUSE"
        private const val ACTION_RESUME_BOT = "me.s0nd3r.rustgram.bot.RESUME"
        private const val ACTION_PAUSE_ALL = "me.s0nd3r.rustgram.bot.PAUSE_ALL"
        private const val ACTION_STOP_ALL = "me.s0nd3r.rustgram.bot.STOP_ALL"
        private const val EXTRA_BOT_ID = "bot_id"

        private val workers = ConcurrentHashMap<String, BotWorkerHandle>()
        private val logBuffers = ConcurrentHashMap<String, ArrayDeque<BotLogEntry>>()
        private val listeners = CopyOnWriteArraySet<StatusListener>()
        private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

        private fun pythonRuntimeUnavailableMessage(context: Context): String = getString(
            if (BotModuleManager.isReady(context)) R.string.RG_Bot_RuntimeStartFailed
            else R.string.RG_Bot_RuntimeStartMissing
        )

        @JvmStatic
        fun addListener(l: StatusListener) = listeners.add(l)

        @JvmStatic
        fun removeListener(l: StatusListener) = listeners.remove(l)

        @JvmStatic
        fun getSnapshot(botId: String): BotRuntimeSnapshot {
            return workers[botId]?.snapshot() ?: BotRuntimeSnapshot(botId, BotRunState.STOPPED)
        }

        @JvmStatic
        fun getLogs(botId: String): List<BotLogEntry> {
            val buf = logBuffers[botId] ?: return BotStorageManager.readPersistedLogs(botId).map {
                BotLogEntry(0L, it.contains("[ERR]"), it)
            }
            synchronized(buf) {
                return buf.toList()
            }
        }

        @JvmStatic
        fun clearBotLogs(botId: String) {
            logBuffers.remove(botId)
            BotStorageManager.clearLogs(botId)
        }

        @JvmStatic
        fun startBot(context: Context, botId: String) {
            val i = Intent(context, BotForegroundService::class.java).apply {
                action = ACTION_START_BOT
                putExtra(EXTRA_BOT_ID, botId)
            }
            ContextCompat.startForegroundService(context, i)
        }

        @JvmStatic
        fun stopBot(context: Context, botId: String) {
            val i = Intent(context, BotForegroundService::class.java).apply {
                action = ACTION_STOP_BOT
                putExtra(EXTRA_BOT_ID, botId)
            }
            context.startService(i)
        }

        @JvmStatic
        fun restartBot(context: Context, botId: String) {
            stopBot(context, botId)
            AndroidUtilities.runOnUIThread({ startBot(context, botId) }, 350L)
        }

        @JvmStatic
        fun pauseBot(context: Context, botId: String) {
            val i = Intent(context, BotForegroundService::class.java).apply {
                action = ACTION_PAUSE_BOT
                putExtra(EXTRA_BOT_ID, botId)
            }
            context.startService(i)
        }

        @JvmStatic
        fun resumeBot(context: Context, botId: String) {
            val i = Intent(context, BotForegroundService::class.java).apply {
                action = ACTION_RESUME_BOT
                putExtra(EXTRA_BOT_ID, botId)
            }
            context.startService(i)
        }

        @JvmStatic
        fun installPackagesAndOptionallyRestart(
            context: Context,
            botId: String,
            packages: List<String>,
            restartAfter: Boolean,
            callback: (Boolean, String) -> Unit
        ) {
            val project = BotStorageManager.getBot(botId) ?: run {
                callback(false, "Бот не найден")
                return
            }
            val provider = BotModuleManager.getOrLoadProvider(context)
            if (provider == null) {
                callback(false, pythonRuntimeUnavailableMessage(context))
                return
            }
            val token = BotSecretVault.getBotToken(botId)
            val handle = workers.getOrPut(botId) { BotWorkerHandle(botId) }
            handle.state = BotRunState.INSTALLING_DEPS
            emitSnapshot(handle)

            Utilities.globalQueue.postRunnable {
                val sink = object : BotLogSink {
                    override fun onStdout(line: String) = appendLog(botId, false, line, token)
                    override fun onStderr(line: String) = appendLog(botId, true, line, token)
                }
                val res = provider.installPackages(BotStorageManager.getVenvDir(botId), packages, sink)
                if (res.success) {
                    val merged = (project.pipPackages + res.installedPackages).distinct()
                    BotStorageManager.saveBotMeta(project.copy(pipPackages = merged))
                }
                handle.state = BotRunState.STOPPED
                handle.missingPackage = null
                emitSnapshot(handle)
                AndroidUtilities.runOnUIThread {
                    callback(res.success, res.message)
                    if (res.success && restartAfter) {
                        startBot(context, botId)
                    }
                }
            }
        }

        @JvmStatic
        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
            return pm.isIgnoringBatteryOptimizations(context.packageName)
        }

        private fun appendLog(botId: String, isError: Boolean, rawLine: String, token: String?) {
            val ts = System.currentTimeMillis()
            val clean = BotSecretVault.redactSecrets(rawLine, token)
            val prefix = synchronized(timeFormat) { timeFormat.format(Date(ts)) }
            val line = "[$prefix] ${if (isError) "[ERR] " else ""}$clean"
            val entry = BotLogEntry(ts, isError, line)
            val buf = logBuffers.getOrPut(botId) { ArrayDeque() }
            synchronized(buf) {
                while (buf.size >= 400) buf.removeFirst()
                buf.addLast(entry)
            }
            BotStorageManager.appendLogLine(botId, line)
            AndroidUtilities.runOnUIThread {
                for (l in listeners) {
                    try {
                        l.onBotLogAppended(botId, entry)
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        private fun emitSnapshot(handle: BotWorkerHandle) {
            val snap = handle.snapshot()
            AndroidUtilities.runOnUIThread {
                for (l in listeners) {
                    try {
                        l.onBotStateChanged(handle.botId, snap)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }
}
