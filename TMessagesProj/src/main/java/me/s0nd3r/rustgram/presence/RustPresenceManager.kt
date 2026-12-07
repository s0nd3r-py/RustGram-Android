package me.s0nd3r.rustgram.presence

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.TextUtils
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
        "ru.yandex.music",
        "com.google.android.apps.youtube.music",
        "com.apple.android.music",
        "com.soundcloud.android",
        "com.uma.musicvk",
        "com.vkontakte.android",
        "com.maxmpz.audioplayer",
        "com.aimp.player",
        "deezer.android.app",
        "com.aspiro.tidal"
    )

    private var started = false
    private var voiceStartedAtSec = 0L
    private var activeVoiceChatId = 0L
    private var lastGamePackage = ""
    private var gameStartedAtSec = 0L
    private var lastSubmittedDedup = ""

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            detectAndSyncNow()
            AndroidUtilities.runOnUIThread(this, POLL_INTERVAL_MS)
        }
    }

    @JvmStatic
    fun startPolling() {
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
    }

    @JvmStatic
    fun onForegroundPause() {
        val voip = VoIPService.getSharedInstance()
        if (voip != null && voip.groupCall != null) {
            // Keep reporting active public voice chat in background
            detectAndSyncNow()
        }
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
        return knownMusicPackages.contains(pkg) ||
            pkg.contains("music", ignoreCase = true) ||
            pkg.contains("spotify", ignoreCase = true) ||
            pkg.contains("soundcloud", ignoreCase = true) ||
            pkg.contains("deezer", ignoreCase = true) ||
            pkg.contains("player", ignoreCase = true)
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
        if (UserConfig.getInstance(account).clientUserId <= 0L) return

        if (!CherrygramAppearanceConfig.sharePresenceEnabled || RustControlCenterConfig.isPresenceSuppressedByAutomation()) {
            if (lastSubmittedDedup != "none") {
                lastSubmittedDedup = "none"
                RustPresenceSync.syncPresenceAsync(account, kind = "none")
            }
            return
        }

        val ctx = ApplicationLoader.applicationContext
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
                    lastSubmittedDedup = dedup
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

        // Priority 2 (heavy SystemService lookup moved to worker queue): Games -> Music -> Manual
        Utilities.globalQueue.postRunnable {
            // Priority 2: Installed Game detection via UsageStatsManager
            if (CherrygramAppearanceConfig.presenceShareGames && hasUsageStatsPermission(ctx)) {
                val detectedGame = detectRecentForegroundGame(ctx, nowSec)
                if (detectedGame != null) {
                    val (pkg, appName, startedSec) = detectedGame
                    val dedup = "game|$pkg|$appName"
                    lastSubmittedDedup = dedup
                    RustPresenceSync.syncPresenceAsync(
                        account = account,
                        kind = "game",
                        title = appName,
                        subtitle = LocaleController.getString(R.string.RG_Presence_PlayingGame),
                        extraId = pkg,
                        iconKey = "pkg:$pkg",
                        startedAtSec = startedSec
                    )
                    return@postRunnable
                }
            }

            // Priority 3: Active Media (Telegram internal player OR MediaSessionManager external apps)
            if (CherrygramAppearanceConfig.presenceShareMusic) {
                val playingTrack = detectActiveMusic(ctx)
                if (playingTrack != null) {
                    val (trackTitle, artist, pkg) = playingTrack
                    val sub = if (artist.isNotEmpty()) artist else LocaleController.getString(R.string.RG_Presence_ListeningMusic)
                    val dedup = "music|$trackTitle|$sub|$pkg"
                    lastSubmittedDedup = dedup
                    RustPresenceSync.syncPresenceAsync(
                        account = account,
                        kind = "music",
                        title = trackTitle,
                        subtitle = sub,
                        extraId = pkg,
                        iconKey = if (pkg.isNotEmpty()) "pkg:$pkg" else "music",
                        startedAtSec = nowSec
                    )
                    return@postRunnable
                }
            }

            // Priority 4: Quick Manual Status (with auto-clear expiration timer)
            val expSec = CherrygramAppearanceConfig.presenceManualExpireAtSec
            if (expSec > 0L && nowSec >= expSec) {
                CherrygramAppearanceConfig.presenceManualStatus = ""
                CherrygramAppearanceConfig.presenceManualExpireAtSec = 0L
            }
            val manual = CherrygramAppearanceConfig.presenceManualStatus.trim()
            if (manual.isNotEmpty()) {
                val dedup = "manual|$manual"
                lastSubmittedDedup = dedup
                RustPresenceSync.syncPresenceAsync(
                    account = account,
                    kind = "manual",
                    title = manual,
                    subtitle = LocaleController.getString(R.string.RG_Presence_ManualSubtitle),
                    iconKey = "manual",
                    startedAtSec = nowSec
                )
                return@postRunnable
            }

            if (lastSubmittedDedup != "none") {
                lastSubmittedDedup = "none"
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

    private fun detectActiveMusic(ctx: Context): Triple<String, String, String>? {
        // First check Telegram's own MediaController (works without notification listener permission!)
        try {
            val playingMsg = MediaController.getInstance().playingMessageObject
            if (playingMsg != null && !MediaController.getInstance().isMessagePaused) {
                val title = playingMsg.musicTitle?.takeIf { it.isNotBlank() } ?: ""
                val author = playingMsg.musicAuthor?.takeIf { it.isNotBlank() } ?: ""
                if (title.isNotEmpty()) {
                    return Triple(title, author, ctx.packageName)
                }
            }
        } catch (_: Throwable) {
        }

        // Next check active external media sessions (Spotify, Yandex Music, YouTube Music, Apple Music, etc.)
        if (!hasMediaListenerPermission(ctx)) return null
        return try {
            val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
            val comp = ComponentName(ctx, RustMediaNotificationListenerService::class.java)
            val controllers = msm.getActiveSessions(comp)
            for (ctrl in controllers) {
                val st = ctrl.playbackState
                if (st != null && st.state == PlaybackState.STATE_PLAYING) {
                    val meta = ctrl.metadata ?: continue
                    val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                        ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                        ?: ""
                    if (title.isBlank()) continue
                    val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                        ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                        ?: ""
                    val pkg = ctrl.packageName ?: ""
                    if (isMusicExcluded(pkg)) continue
                    if (knownMusicPackages.contains(pkg) || meta.getString(MediaMetadata.METADATA_KEY_ARTIST) != null) {
                        return Triple(title.trim(), artist.trim(), pkg)
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }
}
