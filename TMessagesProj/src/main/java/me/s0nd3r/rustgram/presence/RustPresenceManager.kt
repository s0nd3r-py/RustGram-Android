package me.s0nd3r.rustgram.presence

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.TextUtils
import android.util.Base64
import java.io.ByteArrayOutputStream
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.ChatObject
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MediaController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.messenger.voip.VoIPService
import me.s0nd3r.rustgram.features.RustControlCenterConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

object RustPresenceManager {

    private const val POLL_INTERVAL_MS = 25_000L
    private const val MUSIC_PAUSE_GRACE_MS = 6_000L
    private const val DEDUP_HEARTBEAT_MS = 45_000L
    private val presenceLock = Any()

    private val knownGamePackages = hashSetOf(
        "com.roblox.client",
        "com.mojang.minecraftpe",
        "com.supercell.brawlstars",
        "com.supercell.clashroyale",
        "com.supercell.clashofclans",
        "com.supercell.hayday",
        "com.supercell.squad",
        "com.miHoYo.GenshinImpact",
        "com.HoYoverse.hkrpgoversea",
        "com.HoYoverse.Nap",
        "com.axlebolt.standoff2",
        "com.tencent.ig",
        "com.pubg.krmobile",
        "com.pubg.newstate",
        "com.activision.callofduty.shooter",
        "com.dts.freefireth",
        "com.dts.freefiremax",
        "com.mobile.legends",
        "com.riotgames.league.wildrift",
        "com.riotgames.league.teamfighttactics",
        "com.innersloth.spacemafia",
        "com.robtopx.geometryjump",
        "com.kiloo.subwaysurf",
        "com.playrix.gardenscapes",
        "com.ea.gp.fifamobile",
        "com.konami.pesam",
        "com.criticalforceentertainment.criticalops",
        "net.wargaming.wot.blitz",
        "com.gamedevltd.modernstrike",
        "com.netease.newspike"
    )

    private val knownMusicPackages = hashSetOf(
        "com.spotify.music",
        "com.spotify.lite",
        "ru.yandex.music",
        "com.yandex.music",
        "com.google.android.apps.youtube.music",
        "app.revanced.android.apps.youtube.music",
        "com.vanced.android.apps.youtube.music",
        "com.apple.android.music",
        "com.soundcloud.android",
        "com.uma.musicvk",
        "com.vkontakte.android",
        "com.maxmpz.audioplayer",
        "com.maxmpz.audioplayer.unlock",
        "com.aimp.player",
        "deezer.android.app",
        "com.aspiro.tidal",
        "com.miui.player",
        "com.sec.android.app.music",
        "com.samsung.android.app.music",
        "org.videolan.vlc",
        "in.krosbits.musicolet",
        "com.hiby.music",
        "com.neutroncode.mp"
    )

    private var started = false
    private var voiceStartedAtSec = 0L
    private var activeVoiceChatId = 0L
    private var lastGamePackage = ""
    private var gameStartedAtSec = 0L
    private var lastMusicKey = ""
    private var musicStartedAtSec = 0L
    private var lastMusicActiveMs = 0L
    private var lastMusicArtKey = ""
    private var lastMusicArtB64 = ""
    private data class PresenceSubmission(val dedup: String, val submittedAtMs: Long)
    private val submittedPresenceByAccount = HashMap<Int, PresenceSubmission>()
    private val submittedPresenceLock = Any()
    private var registeredObserverAccount = -1
    private var detectionOwnerUid = 0L
    private var pendingWorkerDetectRunnable: Runnable? = null

    private val pendingPauseClearRunnable = Runnable {
        detectAndSyncNow()
    }

    private val playbackObserver = NotificationCenter.NotificationCenterDelegate { id, _, _ ->
        when (id) {
            NotificationCenter.messagePlayingDidStart,
            NotificationCenter.messagePlayingPlayStateChanged,
            NotificationCenter.messagePlayingDidReset,
            NotificationCenter.didStartedCall,
            NotificationCenter.groupCallUpdated -> detectAndSyncNow()
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!started || me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused()) {
                started = false
                return
            }
            detectAndSyncNow()
            if (started && me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isActiveForeground()) {
                AndroidUtilities.runOnUIThread(this, POLL_INTERVAL_MS)
            }
        }
    }

    @JvmStatic
    fun startPolling() {
        if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused()) {
            return
        }
        val acc = UserConfig.selectedAccount
        if (Looper.myLooper() == Looper.getMainLooper()) {
            ensureObserversRegisteredOnMain(acc)
        } else {
            AndroidUtilities.runOnUIThread { ensureObserversRegisteredOnMain(acc) }
        }
        if (started) {
            detectAndSyncNow()
            return
        }
        started = true
        AndroidUtilities.cancelRunOnUIThread(pollRunnable)
        AndroidUtilities.runOnUIThread(pollRunnable, 1200L)
    }

    @JvmStatic
    fun stopPolling() {
        started = false
        AndroidUtilities.cancelRunOnUIThread(pollRunnable)
        AndroidUtilities.cancelRunOnUIThread(pendingPauseClearRunnable)
        pendingWorkerDetectRunnable?.let { Utilities.globalQueue.cancelRunnable(it) }
        pendingWorkerDetectRunnable = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            unregisterObservers()
        } else {
            AndroidUtilities.runOnUIThread { unregisterObservers() }
        }
    }

    private fun ensureObserversRegisteredOnMain(acc: Int) {
        if (registeredObserverAccount == acc) return
        unregisterObservers()
        if (acc < 0) return
        registeredObserverAccount = acc
        val nc = NotificationCenter.getInstance(acc)
        nc.addObserver(playbackObserver, NotificationCenter.messagePlayingDidStart)
        nc.addObserver(playbackObserver, NotificationCenter.messagePlayingPlayStateChanged)
        nc.addObserver(playbackObserver, NotificationCenter.messagePlayingDidReset)
        nc.addObserver(playbackObserver, NotificationCenter.didStartedCall)
        nc.addObserver(playbackObserver, NotificationCenter.groupCallUpdated)
    }

    private fun unregisterObservers() {
        val prev = registeredObserverAccount
        if (prev >= 0) {
            try {
                val nc = NotificationCenter.getInstance(prev)
                nc.removeObserver(playbackObserver, NotificationCenter.messagePlayingDidStart)
                nc.removeObserver(playbackObserver, NotificationCenter.messagePlayingPlayStateChanged)
                nc.removeObserver(playbackObserver, NotificationCenter.messagePlayingDidReset)
                nc.removeObserver(playbackObserver, NotificationCenter.didStartedCall)
                nc.removeObserver(playbackObserver, NotificationCenter.groupCallUpdated)
            } catch (_: Throwable) {
            }
            registeredObserverAccount = -1
        }
    }

    @JvmStatic
    fun onForegroundPause() {
        pauseForBackground()
    }

    @JvmStatic
    fun pauseForBackground() {
        val voip = VoIPService.getSharedInstance()
        if (voip != null && voip.groupCall != null) {
            // Sync active public voice chat once before pausing periodic background polling
            detectAndSyncNow()
        }
        stopPolling()
    }

    @JvmStatic
    fun hasUsageStatsPermission(context: Context = ApplicationLoader.applicationContext): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun hasMediaListenerPermission(context: Context = ApplicationLoader.applicationContext): Boolean {
        return try {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
            val comp = ComponentName(context, RustMediaNotificationListenerService::class.java)
            flat.contains(comp.flattenToString()) || flat.contains(comp.flattenToShortString())
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun isCandidateMusicPackage(pkg: String): Boolean {
        if (pkg.isEmpty() || isMessagingOrCallPackage(pkg)) return false
        return knownMusicPackages.contains(pkg) ||
            pkg.contains("music", ignoreCase = true) ||
            pkg.contains("spotify", ignoreCase = true) ||
            pkg.contains("soundcloud", ignoreCase = true) ||
            pkg.contains("deezer", ignoreCase = true) ||
            pkg.contains("player", ignoreCase = true)
    }

    private fun isMessagingOrCallPackage(pkg: String): Boolean {
        val selfPkg = try { ApplicationLoader.applicationContext.packageName } catch (_: Throwable) { "" }
        if (selfPkg.isNotEmpty() && pkg == selfPkg) return true
        return pkg.startsWith("me.s0nd3r.")
            || pkg.startsWith("org.telegram.")
            || pkg.startsWith("uz.unnarsx.")
            || pkg.startsWith("com.whatsapp")
            || pkg.startsWith("com.viber")
            || pkg.startsWith("com.discord")
            || pkg.startsWith("com.skype")
            || pkg.startsWith("com.android.server.telecom")
            || pkg.startsWith("com.google.android.dialer")
    }

    @JvmStatic
    fun isMusicExcluded(pkg: String): Boolean {
        val raw = CherrygramAppearanceConfig.presenceExcludedMusic
        if (raw.isEmpty()) return false
        return raw.split(',').any { it.trim().equals(pkg, ignoreCase = true) }
    }

    @JvmStatic
    fun toggleMusicExcluded(pkg: String) {
        val set = CherrygramAppearanceConfig.presenceExcludedMusic
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        if (!set.add(pkg)) {
            set.remove(pkg)
        }
        CherrygramAppearanceConfig.presenceExcludedMusic = set.joinToString(",")
        detectAndSyncNow()
    }

    @JvmStatic
    fun listInstalledMusicApps(context: Context = ApplicationLoader.applicationContext): List<Pair<String, String>> {
        val pm = context.packageManager
        val list = ArrayList<Pair<String, String>>()
        try {
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (info in apps) {
                val isAudioCat = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && info.category == ApplicationInfo.CATEGORY_AUDIO
                if (knownMusicPackages.contains(info.packageName) || isAudioCat) {
                    val label = pm.getApplicationLabel(info).toString()
                    list.add(info.packageName to label)
                }
            }
            list.sortBy { it.second.lowercase() }
        } catch (_: Throwable) {
        }
        return list
    }

    @JvmStatic
    fun isGameExcluded(pkg: String): Boolean {
        val raw = CherrygramAppearanceConfig.presenceExcludedGames
        if (raw.isEmpty()) return false
        return raw.split(',').any { it.trim().equals(pkg, ignoreCase = true) }
    }

    @JvmStatic
    fun toggleGameExcluded(pkg: String) {
        val set = CherrygramAppearanceConfig.presenceExcludedGames
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableSet()
        if (!set.add(pkg)) {
            set.remove(pkg)
        }
        CherrygramAppearanceConfig.presenceExcludedGames = set.joinToString(",")
        detectAndSyncNow()
    }

    @JvmStatic
    fun listInstalledGames(context: Context = ApplicationLoader.applicationContext): List<Pair<String, String>> {
        val pm = context.packageManager
        val list = ArrayList<Pair<String, String>>()
        try {
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (info in apps) {
                if (isGamePackage(info)) {
                    val label = pm.getApplicationLabel(info).toString()
                    list.add(info.packageName to label)
                }
            }
            list.sortBy { it.second.lowercase() }
        } catch (_: Throwable) {
        }
        return list
    }

    private fun isGamePackage(info: ApplicationInfo): Boolean {
        if (knownGamePackages.contains(info.packageName)
            || info.packageName.startsWith("com.supercell.")
            || info.packageName.startsWith("com.miHoYo.")
            || info.packageName.startsWith("com.HoYoverse.")
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && info.category == ApplicationInfo.CATEGORY_GAME) {
            return true
        }
        @Suppress("DEPRECATION")
        return (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    }

    @JvmStatic
    fun detectAndSyncNow(account: Int = UserConfig.selectedAccount) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            AndroidUtilities.runOnUIThread { detectAndSyncNow(account) }
            return
        }
        // Configuration access below is scoped to selectedAccount. Never detect for
        // an old screen/account after a queued callback or account switch.
        if (account != UserConfig.selectedAccount) return
        val ownerUid = UserConfig.getInstance(account).clientUserId
        if (ownerUid <= 0L) return
        pendingWorkerDetectRunnable?.let { Utilities.globalQueue.cancelRunnable(it) }
        pendingWorkerDetectRunnable = null
        if (detectionOwnerUid != ownerUid) {
            synchronized(presenceLock) {
                detectionOwnerUid = ownerUid
                lastSubmittedDedup = ""
                lastSubmittedAtMs = 0L
                activeVoiceChatId = 0L
                voiceStartedAtSec = 0L
                lastGamePackage = ""
                gameStartedAtSec = 0L
                lastMusicKey = ""
                musicStartedAtSec = 0L
                lastMusicActiveMs = 0L
                lastMusicArtKey = ""
                lastMusicArtB64 = ""
                AndroidUtilities.cancelRunOnUIThread(pendingPauseClearRunnable)
            }
        }

        val voipActive = VoIPService.getSharedInstance()?.groupCall != null
        if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused() && !voipActive) {
            return
        }

        if (!CherrygramAppearanceConfig.sharePresenceEnabled || RustControlCenterConfig.isPresenceSuppressedByAutomation()) {
            if (shouldSubmitPresence(account, "none", System.currentTimeMillis(), heartbeat = false)) {
                RustPresenceSync.syncPresenceAsync(account, kind = "none")
            }
            return
        }

        val nowSec = System.currentTimeMillis() / 1000L

        // Priority 1: Active Voice Chat in a PUBLIC group/channel ONLY
        if (CherrygramAppearanceConfig.presenceShareVoice) {
            val voip = VoIPService.getSharedInstance()
            if (voip != null && voip.groupCall != null) {
                val chat = voip.getChat()
                if (chat != null && !TextUtils.isEmpty(chat.username)) {
                    if (activeVoiceChatId != chat.id) {
                        activeVoiceChatId = chat.id
                        voiceStartedAtSec = nowSec
                    }
                    val speaking = !voip.isMicMute()
                    val statusSub = if (speaking) {
                        LocaleController.getString(R.string.RG_Presence_VoiceSpeaking)
                    } else {
                        LocaleController.getString(R.string.RG_Presence_VoiceListening)
                    }
                    val dedup = "voice|${chat.id}|${chat.title}|$statusSub"
                    val nowMs = System.currentTimeMillis()
                    if (!shouldSubmitPresence(account, dedup, nowMs)) return
                    RustPresenceSync.syncPresenceAsync(
                        account = account,
                        kind = "voice",
                        title = chat.title ?: "@${chat.username}",
                        subtitle = statusSub,
                        extraId = chat.id.toString(),
                        username = chat.username ?: "",
                        iconKey = "chat:${chat.id}",
                        startedAtSec = voiceStartedAtSec
                    )
                    return
                }
            }
        }
        activeVoiceChatId = 0L

        // Priority 2 (heavy SystemService lookup moved to worker queue): Games -> Music
        val worker = Runnable { detectBackgroundPresenceSynchronized(account, ownerUid) }
        pendingWorkerDetectRunnable = worker
        Utilities.globalQueue.postRunnable(worker, 120L)
    }

    private fun detectBackgroundPresenceSynchronized(account: Int, ownerUid: Long) {
        synchronized(presenceLock) {
            if (account != UserConfig.selectedAccount || UserConfig.getInstance(account).clientUserId != ownerUid) return
            // Consent, power state and higher-priority voice activity may have
            // changed during the debounce; do not publish the old game/music job.
            if (!CherrygramAppearanceConfig.sharePresenceEnabled || RustControlCenterConfig.isPresenceSuppressedByAutomation()) return
            if (me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.isBackgroundPaused()) return
            val voip = VoIPService.getSharedInstance()
            if (CherrygramAppearanceConfig.presenceShareVoice && voip?.groupCall != null && !voip.getChat()?.username.isNullOrEmpty()) return
            val ctx = ApplicationLoader.applicationContext
            val nowSec = System.currentTimeMillis() / 1000L

            // Priority 2: Installed Game detection via UsageStatsManager
            if (CherrygramAppearanceConfig.presenceShareGames && hasUsageStatsPermission(ctx)) {
                val detectedGame = detectRecentForegroundGame(ctx, nowSec)
                if (detectedGame != null) {
                    val (pkg, appName, startedSec) = detectedGame
                    val dedup = "game|$pkg|$appName"
                    val nowMs = System.currentTimeMillis()
                    if (!shouldSubmitPresence(account, dedup, nowMs)) return@synchronized
                    RustPresenceSync.syncPresenceAsync(
                        account = account,
                        kind = "game",
                        title = appName,
                        subtitle = LocaleController.getString(R.string.RG_Presence_PlayingGame),
                        extraId = pkg,
                        iconKey = "pkg:$pkg",
                        startedAtSec = startedSec
                    )
                    return@synchronized
                }
            }

            // Priority 3: Active Media (Telegram internal player OR MediaSessionManager external apps)
            if (CherrygramAppearanceConfig.presenceShareMusic) {
                val playingTrack = detectActiveMusic(ctx)
                if (playingTrack != null) {
                    val (trackTitle, artist, pkg, artB64) = playingTrack
                    val sub = if (artist.isNotEmpty()) artist else LocaleController.getString(R.string.RG_Presence_ListeningMusic)
                    val dedup = "music|$trackTitle|$sub|$pkg|${artB64.hashCode()}"
                    if (lastMusicKey != "music|$trackTitle|$sub|$pkg" || musicStartedAtSec <= 0L) {
                        lastMusicKey = "music|$trackTitle|$sub|$pkg"
                        musicStartedAtSec = nowSec
                    }
                    val nowMs = System.currentTimeMillis()
                    lastMusicActiveMs = nowMs
                    AndroidUtilities.cancelRunOnUIThread(pendingPauseClearRunnable)
                    if (!shouldSubmitPresence(account, dedup, nowMs)) return@synchronized
                    RustPresenceSync.syncPresenceAsync(
                        account = account,
                        kind = "music",
                        title = trackTitle,
                        subtitle = sub,
                        extraId = pkg,
                        iconKey = if (pkg.isNotEmpty()) "pkg:$pkg" else "music",
                        startedAtSec = musicStartedAtSec,
                        artB64 = artB64
                    )
                    return@synchronized
                }
            }
            val nowMs = System.currentTimeMillis()
            if (CherrygramAppearanceConfig.presenceShareMusic && lastMusicKey.isNotEmpty() && nowMs - lastMusicActiveMs < MUSIC_PAUSE_GRACE_MS) {
                // Grace window prevents activity flicker while skipping tracks / buffering.
                AndroidUtilities.cancelRunOnUIThread(pendingPauseClearRunnable)
                AndroidUtilities.runOnUIThread(pendingPauseClearRunnable, MUSIC_PAUSE_GRACE_MS + 150L)
                return@synchronized
            }
            lastMusicKey = ""
            musicStartedAtSec = 0L

            if (shouldSubmitPresence(account, "none", nowMs, heartbeat = false)) {
                RustPresenceSync.syncPresenceAsync(account = account, kind = "none")
            }
        }
    }

    private fun detectRecentForegroundGame(ctx: Context, nowSec: Long): Triple<String, String, Long>? {
        return try {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
            val pm = ctx.packageManager
            val end = System.currentTimeMillis()
            val start = end - 120_000L
            val events = usm.queryEvents(start, end)
            val event = UsageEvents.Event()
            var latestForegroundPkg = ""
            var latestTs = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val type = event.eventType
                val isResume = type == UsageEvents.Event.MOVE_TO_FOREGROUND
                        || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && type == UsageEvents.Event.ACTIVITY_RESUMED)
                if (isResume && event.timeStamp >= latestTs) {
                    latestTs = event.timeStamp
                    latestForegroundPkg = event.packageName ?: ""
                }
            }
            if (latestForegroundPkg.isEmpty()) {
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_BEST, end - 45_000L, end)
                if (!stats.isNullOrEmpty()) {
                    val top = stats.maxByOrNull { it.lastTimeUsed }
                    if (top != null && top.lastTimeUsed > end - 45_000L) {
                        latestForegroundPkg = top.packageName ?: ""
                        latestTs = top.lastTimeUsed
                    }
                }
            }
            if (latestForegroundPkg.isEmpty()
                || latestForegroundPkg == ctx.packageName
                || isGameExcluded(latestForegroundPkg)
            ) {
                return null
            }
            val appInfo = pm.getApplicationInfo(latestForegroundPkg, 0)
            if (!isGamePackage(appInfo)) {
                return null
            }
            val label = pm.getApplicationLabel(appInfo).toString()
            if (lastGamePackage != latestForegroundPkg) {
                lastGamePackage = latestForegroundPkg
                gameStartedAtSec = if (latestTs > 0L) latestTs / 1000L else nowSec
            }
            Triple(latestForegroundPkg, label, gameStartedAtSec)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Presence submissions are account scoped: identical activity in two accounts must still
     * be sent to both. Synchronization protects state shared by the UI and worker queues.
     */
    private fun shouldSubmitPresence(
        account: Int,
        dedup: String,
        nowMs: Long,
        heartbeat: Boolean = true
    ): Boolean = synchronized(submittedPresenceLock) {
        val previous = submittedPresenceByAccount[account]
        if (previous?.dedup == dedup &&
            (!heartbeat || nowMs - previous.submittedAtMs < DEDUP_HEARTBEAT_MS)
        ) {
            false
        } else {
            submittedPresenceByAccount[account] = PresenceSubmission(dedup, nowMs)
            true
        }
    }

    private data class DetectedMusic(
        val title: String,
        val artist: String,
        val pkg: String,
        val artB64: String
    )

    private fun isActivePlaybackState(state: Int): Boolean {
        return state == PlaybackState.STATE_PLAYING
                || state == PlaybackState.STATE_BUFFERING
                || state == PlaybackState.STATE_CONNECTING
                || state == PlaybackState.STATE_SKIPPING_TO_NEXT
                || state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
                || state == PlaybackState.STATE_FAST_FORWARDING
                || state == PlaybackState.STATE_REWINDING
    }

    private fun encodeSquareThumbB64(bmp: Bitmap): String {
        val attempts = arrayOf(intArrayOf(76, 66), intArrayOf(64, 52), intArrayOf(52, 42))
        for (cfg in attempts) {
            try {
                val size = cfg[0]
                val quality = cfg[1]
                val scaled = if (bmp.width != size || bmp.height != size) {
                    Bitmap.createScaledBitmap(bmp, size, size, true)
                } else {
                    bmp
                }
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                if (scaled !== bmp) {
                    scaled.recycle()
                }
                val bytes = baos.toByteArray()
                if (bytes.size <= 8800) {
                    return Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE)
                }
            } catch (_: Throwable) {
            }
        }
        return ""
    }

    private fun extractMusicArtworkB64(ctx: Context, meta: MediaMetadata, key: String): String {
        if (lastMusicArtKey == key && lastMusicArtB64.isNotEmpty()) {
            return lastMusicArtB64
        }
        var rawBmp: Bitmap? = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        var ownBmp = false
        if (rawBmp == null) {
            val uriStr = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
            if (!uriStr.isNullOrBlank()) {
                try {
                    val uri = Uri.parse(uriStr)
                    ctx.contentResolver.openInputStream(uri)?.use { isStream ->
                        rawBmp = BitmapFactory.decodeStream(isStream)
                        ownBmp = rawBmp != null
                    }
                } catch (_: Throwable) {
                }
            }
        }
        val b64 = if (rawBmp != null) {
            val encoded = encodeSquareThumbB64(rawBmp!!)
            if (ownBmp) {
                try {
                    rawBmp!!.recycle()
                } catch (_: Throwable) {
                }
            }
            encoded
        } else {
            ""
        }
        if (b64.isNotEmpty()) {
            lastMusicArtKey = key
            lastMusicArtB64 = b64
        }
        return b64
    }

    private fun buildMusicResult(
        ctx: Context,
        meta: MediaMetadata,
        tTrim: String,
        aTrim: String,
        pkg: String
    ): DetectedMusic {
        val trackKey = "$tTrim|$aTrim|$pkg"
        var art = extractMusicArtworkB64(ctx, meta, trackKey)
        if (art.isEmpty() && lastMusicArtKey == trackKey && lastMusicArtB64.isNotEmpty()) {
            art = lastMusicArtB64
        }
        return DetectedMusic(tTrim, aTrim, pkg, art)
    }

    private fun detectActiveMusic(ctx: Context): DetectedMusic? {
        // Privacy guarantee: NEVER expose chat voice messages, round videos, or secret-chat audio.
        try {
            val playingMsg = MediaController.getInstance().playingMessageObject
            if (playingMsg != null && !MediaController.getInstance().isMessagePaused) {
                val isPrivateNonMusic = playingMsg.isVoice()
                    || playingMsg.isRoundVideo()
                    || playingMsg.isVideo()
                    || !playingMsg.isMusic()
                    || org.telegram.messenger.DialogObject.isEncryptedDialog(playingMsg.dialogId)
                if (!isPrivateNonMusic) {
                    val title = playingMsg.musicTitle?.takeIf { it.isNotBlank() }?.trim() ?: ""
                    val author = playingMsg.musicAuthor?.takeIf { it.isNotBlank() }?.trim() ?: ""
                    if (title.isNotEmpty()) {
                        return DetectedMusic(title, author, ctx.packageName, "")
                    }
                }
            }
        } catch (_: Throwable) {
        }

        // Next check active external music sessions (Spotify, SoundCloud, Yandex Music, YouTube Music, etc.)
        if (!hasMediaListenerPermission(ctx)) return null
        return try {
            val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
            val comp = ComponentName(ctx, RustMediaNotificationListenerService::class.java)
            val controllers = msm.getActiveSessions(comp)
            for (ctrl in controllers) {
                val pkg = ctrl.packageName ?: ""
                if (pkg.isEmpty() || isMessagingOrCallPackage(pkg) || isMusicExcluded(pkg)) continue
                val st = ctrl.playbackState
                if (st != null && isActivePlaybackState(st.state)) {
                    val meta = ctrl.metadata ?: continue
                    val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                        ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                        ?: ""
                    if (title.isBlank()) continue
                    val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                        ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                        ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                        ?: ""
                    if (isCandidateMusicPackage(pkg) || artist.isNotEmpty() || meta.getString(MediaMetadata.METADATA_KEY_ALBUM) != null) {
                        val tTrim = title.trim()
                        val aTrim = artist.trim()
                        return buildMusicResult(ctx, meta, tTrim, aTrim, pkg)
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }
}
