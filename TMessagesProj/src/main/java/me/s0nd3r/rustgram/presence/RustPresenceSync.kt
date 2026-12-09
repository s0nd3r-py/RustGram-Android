package me.s0nd3r.rustgram.presence

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import android.util.LruCache
import com.neovisionaries.ws.client.WebSocket
import com.neovisionaries.ws.client.WebSocketAdapter
import com.neovisionaries.ws.client.WebSocketException
import com.neovisionaries.ws.client.WebSocketFactory
import com.neovisionaries.ws.client.WebSocketFrame
import me.s0nd3r.rustgram.core.RustNativeBridge
import me.s0nd3r.rustgram.pet.ChatPetOverlayView
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLoader
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class RemoteBannerInfo(
    val userId: Long = 0L,
    val bannerType: String,
    val imageVersion: String = "",
    val tgDocId: Long = 0L,
    val accessHash: Long = 0L,
    val fileRef: ByteArray? = null,
    val dcId: Int = 0,
    val docSize: Long = 0L,
    val previewB64: String = "",
    val gradientHex1: String = "#2C6FB8",
    val gradientHex2: String = "#163B66"
)

data class RemotePresenceInfo(
    val kind: String,
    val title: String,
    val subtitle: String,
    val extraId: String,
    val username: String,
    val iconKey: String,
    val startedAtSec: Long,
    val artB64: String = ""
)

data class RemoteBadgeInfo(
    val tier: String,
    val method: String,
    val note: String = "",
    val ref: String = "",
    val grantedAtSec: Long = 0L
)

data class RemoteProfileData(
    val userId: Long,
    val banner: RemoteBannerInfo?,
    val presence: RemotePresenceInfo?,
    val badge: RemoteBadgeInfo? = null
)

object RustPresenceSync {

    private const val TAG = "RustBanner"
    private const val ROOM_RECONNECT_COOLDOWN_MS = 2500L

    private fun httpFallback(method: String, path: String, bodyJson: String? = null, bearer: String? = null): String? {
        val bytes = httpFallbackBytes(
            method = method,
            path = path,
            bodyBytes = bodyJson?.toByteArray(Charsets.UTF_8),
            bearer = bearer,
            extraHeaders = if (bodyJson != null) mapOf("Content-Type" to "application/json") else emptyMap()
        ) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun httpFallbackBytes(
        method: String,
        path: String,
        bodyBytes: ByteArray? = null,
        bearer: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): ByteArray? {
        return try {
            val base = getWorkerUrl().trim().trimEnd('/')
            val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 5000
                readTimeout = 9000
                setRequestProperty("User-Agent", "RustGram-Android/13.2.2")
                if (!bearer.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
                for ((k, v) in extraHeaders) {
                    setRequestProperty(k, v)
                }
                if (bodyBytes != null) {
                    doOutput = true
                    outputStream.use { it.write(bodyBytes) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val out = stream?.use { it.readBytes() }
            if (code in 200..299) {
                out
            } else {
                Log.w(TAG, "httpFallback $method $path -> HTTP $code: ${out?.let { String(it, Charsets.UTF_8) }}")
                null
            }
        } catch (t: Throwable) {
            Log.e(TAG, "httpFallback $method $path failed", t)
            null
        }
    }

    private val lock = Any()
    private var activeRoomKey: String = ""
    private var activeWs: WebSocket? = null
    private var activeOverlay: ChatPetOverlayView? = null
    private var lastConnectAttemptMs: Long = 0L
    private var pausedRoomAccount: Int = 0
    private var pausedRoomMyUid: Long = 0L
    private var pausedRoomPeerUid: Long = 0L
    private var pausedRoomOverlay: ChatPetOverlayView? = null

    private val bannerBitmapCache = LruCache<String, Bitmap>(24)

    @JvmStatic
    fun getWorkerUrl(): String {
        val raw = CherrygramAppearanceConfig.rustgramWorkerUrl.trim()
        return raw.ifEmpty { org.telegram.messenger.BuildVars.RUSTGRAM_WORKER_URL }
    }

    @JvmStatic
    fun ensureSessionTokenBlocking(account: Int): String? {
        val myUid = UserConfig.getInstance(account).clientUserId
        if (myUid <= 0L) return null
        val uidStr = myUid.toString()
        val cached = if (CherrygramAppearanceConfig.cachedWorkerTokenUid == uidStr) {
            CherrygramAppearanceConfig.cachedWorkerSessionToken
        } else {
            ""
        }
        var token = try {
            RustNativeBridge.nativePresenceRegisterSession(getWorkerUrl(), myUid, cached)
        } catch (t: Throwable) {
            Log.e(TAG, "nativePresenceRegisterSession failed", t)
            null
        }
        if (token.isNullOrEmpty()) {
            val raw = httpFallback("POST", "/v1/auth/register", """{"user_id":$myUid}""")
            if (!raw.isNullOrEmpty()) {
                token = try {
                    JSONObject(raw).optString("session_token", "")
                } catch (_: Throwable) {
                    null
                }
            }
        }
        if (!token.isNullOrEmpty() && token != cached) {
            CherrygramAppearanceConfig.cachedWorkerTokenUid = uidStr
            CherrygramAppearanceConfig.cachedWorkerSessionToken = token
        }
        Log.i(TAG, "ensureSessionToken uid=$myUid ok=${!token.isNullOrEmpty()}")
        return token?.takeIf { it.isNotEmpty() }
    }

    @JvmStatic
    fun checkWorkerHealthAsync(callback: (Long) -> Unit) {
        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            val rtt = try {
                RustNativeBridge.nativePresenceHealthCheck(url)
            } catch (_: Throwable) {
                -1L
            }
            AndroidUtilities.runOnUIThread { callback(rtt) }
        }
    }

    @Volatile
    var lastRoomRttMs: Long = -1L
        private set

    @Volatile
    var peerPresentInActiveRoom: Boolean = false
        private set

    @JvmStatic
    fun isPeerPresentInRoom(myUid: Long, peerUid: Long): Boolean {
        val lo = minOf(myUid, peerUid)
        val hi = maxOf(myUid, peerUid)
        val key = "${lo}_${hi}"
        return synchronized(lock) {
            activeRoomKey == key && activeWs?.isOpen == true && peerPresentInActiveRoom
        }
    }

    @JvmStatic
    fun isRoomConnected(): Boolean = synchronized(lock) { activeWs?.isOpen == true }

    @JvmStatic
    fun connectPetRoom(account: Int, myUid: Long, peerUid: Long, overlay: ChatPetOverlayView) {
        if (!CherrygramAppearanceConfig.petRealtimeSync
            || CherrygramAppearanceConfig.clawdPetMode == CherrygramAppearanceConfig.CLAWD_MODE_OFF
            || myUid <= 0L || peerUid <= 0L || myUid == peerUid
        ) {
            disconnectPetRoom(overlay)
            return
        }
        val lo = minOf(myUid, peerUid)
        val hi = maxOf(myUid, peerUid)
        val key = "${lo}_${hi}"
        synchronized(lock) {
            activeOverlay = overlay
            pausedRoomAccount = account
            pausedRoomMyUid = myUid
            pausedRoomPeerUid = peerUid
            pausedRoomOverlay = overlay
            if (activeRoomKey == key && activeWs != null && activeWs?.isOpen == true) {
                overlay.setRealtimeTransport(true, { pkt -> sendRoomPacket(key, pkt) }, { bin -> sendRoomBinary(key, bin) })
                overlay.setRemotePeerPresence(peerPresentInActiveRoom)
                return
            }
            val now = System.currentTimeMillis()
            if (activeRoomKey == key && now - lastConnectAttemptMs < ROOM_RECONNECT_COOLDOWN_MS) {
                return
            }
            closeActiveSocketLocked()
            activeRoomKey = key
            peerPresentInActiveRoom = false
            lastConnectAttemptMs = now
        }

        overlay.setRemotePeerPresence(false)
        overlay.setRealtimeTransport(true, { pkt -> sendRoomPacket(key, pkt) }, { bin -> sendRoomBinary(key, bin) })

        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account) ?: return@postRunnable
            val wsUrl = RustNativeBridge.nativePresenceBuildWsUrl(getWorkerUrl(), myUid, peerUid, token)
            synchronized(lock) {
                if (activeRoomKey != key) return@postRunnable
            }
            try {
                val ws = WebSocketFactory().setConnectionTimeout(6000).createSocket(wsUrl)
                ws.pingInterval = 15_000L
                ws.addListener(object : WebSocketAdapter() {
                    private var lastPingSentMs = 0L

                    override fun onConnected(websocket: WebSocket?, headers: MutableMap<String, MutableList<String>>?) {
                        lastPingSentMs = System.currentTimeMillis()
                        try {
                            websocket?.sendText("""{"type":"ping","ts":$lastPingSentMs}""")
                        } catch (_: Throwable) {
                        }
                    }

                    override fun onBinaryMessage(websocket: WebSocket?, binary: ByteArray?) {
                        if (binary == null || binary.size != 16) return
                        val target = synchronized(lock) {
                            if (activeRoomKey == key) activeOverlay else null
                        } ?: return
                        if (!peerPresentInActiveRoom) {
                            peerPresentInActiveRoom = true
                            target.post { target.setRemotePeerPresence(true) }
                        }
                        target.post {
                            target.applyRemoteBinary(binary)
                        }
                    }

                    override fun onTextMessage(websocket: WebSocket?, text: String?) {
                        if (text.isNullOrEmpty()) return
                        if (text == "pong") {
                            if (lastPingSentMs > 0L) {
                                lastRoomRttMs = (System.currentTimeMillis() - lastPingSentMs).coerceAtLeast(1L)
                            }
                            return
                        }
                        try {
                            val obj = JSONObject(text)
                            when (obj.optString("type")) {
                                "pong" -> {
                                    val cts = obj.optLong("client_ts", 0L)
                                    if (cts > 0L) {
                                        lastRoomRttMs = (System.currentTimeMillis() - cts).coerceAtLeast(1L)
                                    }
                                    return
                                }
                                "peer_joined" -> {
                                    val uid = obj.optString("user_id")
                                    if (uid != myUid.toString()) {
                                        peerPresentInActiveRoom = true
                                        val target = synchronized(lock) {
                                            if (activeRoomKey == key) activeOverlay else null
                                        }
                                        target?.post { target.setRemotePeerPresence(true) }
                                    }
                                    return
                                }
                                "peer_left" -> {
                                    val uid = obj.optString("user_id")
                                    if (uid != myUid.toString()) {
                                        peerPresentInActiveRoom = false
                                        val target = synchronized(lock) {
                                            if (activeRoomKey == key) activeOverlay else null
                                        }
                                        target?.post { target.setRemotePeerPresence(false) }
                                    }
                                    return
                                }
                            }
                        } catch (_: Throwable) {
                        }
                        val target = synchronized(lock) {
                            if (activeRoomKey == key) activeOverlay else null
                        } ?: return
                        target.post {
                            target.applyRemotePacket(text)
                        }
                    }

                    override fun onDisconnected(
                        websocket: WebSocket?,
                        serverCloseFrame: WebSocketFrame?,
                        clientCloseFrame: WebSocketFrame?,
                        closedByServer: Boolean
                    ) {
                        val lostOverlay = synchronized(lock) {
                            if (activeWs === websocket) {
                                activeWs = null
                                peerPresentInActiveRoom = false
                                activeOverlay
                            } else null
                        }
                        lostOverlay?.post { lostOverlay.setRemotePeerPresence(false) }
                    }

                    override fun onError(websocket: WebSocket?, cause: WebSocketException?) {
                        val lostOverlay = synchronized(lock) {
                            if (activeWs === websocket) {
                                activeWs = null
                                peerPresentInActiveRoom = false
                                activeOverlay
                            } else null
                        }
                        lostOverlay?.post { lostOverlay.setRemotePeerPresence(false) }
                    }
                })
                ws.connect()
                synchronized(lock) {
                    if (activeRoomKey == key) {
                        activeWs = ws
                    } else {
                        try {
                            ws.disconnect()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Throwable) {
                synchronized(lock) {
                    if (activeRoomKey == key) {
                        activeWs = null
                        peerPresentInActiveRoom = false
                    }
                }
            }
        }
    }

    @JvmStatic
    fun disconnectPetRoom(overlay: ChatPetOverlayView? = null) {
        synchronized(lock) {
            if (overlay != null && activeOverlay != null && activeOverlay !== overlay) {
                return
            }
            peerPresentInActiveRoom = false
            overlay?.setRemotePeerPresence(false)
            overlay?.setRealtimeTransport(false, null, null)
            activeOverlay = null
            pausedRoomOverlay = null
            pausedRoomMyUid = 0L
            pausedRoomPeerUid = 0L
            activeRoomKey = ""
            closeActiveSocketLocked()
        }
    }

    @JvmStatic
    fun disconnectAllPetRoomsForBackground() {
        val overlayToReset: ChatPetOverlayView?
        synchronized(lock) {
            overlayToReset = activeOverlay
            peerPresentInActiveRoom = false
            activeRoomKey = ""
            closeActiveSocketLocked()
        }
        overlayToReset?.post {
            overlayToReset.setRemotePeerPresence(false)
            overlayToReset.setRealtimeTransport(false, null, null)
        }
    }

    @JvmStatic
    fun reconnectPausedPetRoomIfAny() {
        val acc: Int
        val myUid: Long
        val peerUid: Long
        val overlay: ChatPetOverlayView?
        synchronized(lock) {
            acc = pausedRoomAccount
            myUid = pausedRoomMyUid
            peerUid = pausedRoomPeerUid
            overlay = pausedRoomOverlay
        }
        if (overlay != null && myUid > 0L && peerUid > 0L && overlay.isAttachedToWindow) {
            connectPetRoom(acc, myUid, peerUid, overlay)
        }
    }

    private fun closeActiveSocketLocked() {
        val old = activeWs
        activeWs = null
        if (old != null) {
            Utilities.globalQueue.postRunnable {
                try {
                    old.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun sendRoomPacket(roomKey: String, json: String) {
        val ws = synchronized(lock) {
            if (activeRoomKey == roomKey) activeWs else null
        } ?: return
        if (!ws.isOpen) return
        Utilities.globalQueue.postRunnable {
            try {
                if (ws.isOpen) {
                    ws.sendText(json)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun sendRoomBinary(roomKey: String, bytes: ByteArray) {
        if (bytes.size != 16) return
        val ws = synchronized(lock) {
            if (activeRoomKey == roomKey) activeWs else null
        } ?: return
        if (!ws.isOpen) return
        Utilities.globalQueue.postRunnable {
            try {
                if (ws.isOpen) {
                    ws.sendBinary(bytes)
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun parseProfileJson(userId: Long, rawJson: String?): RemoteProfileData? {
        if (rawJson.isNullOrEmpty()) return null
        return try {
            val root = JSONObject(rawJson)
            if (!root.optBoolean("ok", true)) return null
            val bObj = root.optJSONObject("banner")
            val banner = if (bObj != null) {
                val docIdStr = bObj.optString("tg_doc_id", "")
                val hashStr = bObj.optString("access_hash", "")
                val refB64 = bObj.optString("file_ref_b64", "")
                val refBytes = if (refB64.isNotEmpty()) {
                    try {
                        Base64.decode(refB64, Base64.NO_WRAP or Base64.URL_SAFE)
                    } catch (_: Throwable) {
                        null
                    }
                } else null
                RemoteBannerInfo(
                    userId = userId,
                    bannerType = bObj.optString("banner_type", "auto"),
                    imageVersion = bObj.optString("image_version", ""),
                    tgDocId = docIdStr.toLongOrNull() ?: 0L,
                    accessHash = hashStr.toLongOrNull() ?: 0L,
                    fileRef = refBytes,
                    dcId = bObj.optInt("dc_id", 0),
                    docSize = bObj.optLong("doc_size", 0L),
                    previewB64 = bObj.optString("preview_b64", ""),
                    gradientHex1 = bObj.optString("gradient_hex_1", "#2C6FB8"),
                    gradientHex2 = bObj.optString("gradient_hex_2", "#163B66")
                )
            } else null

            val pObj = root.optJSONObject("presence")
            val presence = if (pObj != null) {
                val kind = pObj.optString("kind", "none")
                if (kind == "voice" || kind == "game" || kind == "music") {
                    RemotePresenceInfo(
                        kind = kind,
                        title = pObj.optString("title", ""),
                        subtitle = pObj.optString("subtitle", ""),
                        extraId = pObj.optString("extra_id", ""),
                        username = pObj.optString("username", ""),
                        iconKey = pObj.optString("icon_key", ""),
                        startedAtSec = pObj.optLong("started_at", 0L),
                        artB64 = pObj.optString("art_b64", "")
                    )
                } else null
            } else null

            val badgeObj = root.optJSONObject("badge")
            val badge = parseBadgeJson(badgeObj)
            updateBadgeCacheEntry(userId, badge, hasBadgeField = root.has("badge"))

            RemoteProfileData(userId, banner, presence, badge)
        } catch (_: Throwable) {
            null
        }
    }

    private const val BADGES_PREFS = "rustgram_badges_cache"
    private const val BADGE_TTL_MS = 180_000L
    private val badgeCache = ConcurrentHashMap<Long, RemoteBadgeInfo>()
    private val badgeFetchAtMs = ConcurrentHashMap<Long, Long>()
    @Volatile
    private var badgePrefsLoaded = false

    private fun ensureBadgePrefsLoaded() {
        if (badgePrefsLoaded) return
        synchronized(badgeCache) {
            if (badgePrefsLoaded) return
            badgePrefsLoaded = true
            try {
                val prefs = ApplicationLoader.applicationContext.getSharedPreferences(BADGES_PREFS, android.content.Context.MODE_PRIVATE)
                val all = prefs.all
                for ((k, v) in all) {
                    val uid = k.removePrefix("b_").toLongOrNull() ?: continue
                    val jsonStr = v as? String ?: continue
                    val obj = try { JSONObject(jsonStr) } catch (_: Throwable) { null } ?: continue
                    val parsed = parseBadgeJson(obj) ?: continue
                    badgeCache[uid] = parsed
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun parseBadgeJson(obj: JSONObject?): RemoteBadgeInfo? {
        if (obj == null) return null
        val tier = obj.optString("tier", "").trim()
        val method = obj.optString("method", "").trim()
        if (tier.isEmpty()) return null
        return RemoteBadgeInfo(
            tier = tier,
            method = method.ifEmpty { "manual" },
            note = obj.optString("note", ""),
            ref = obj.optString("ref", ""),
            grantedAtSec = obj.optLong("granted_at", 0L)
        )
    }

    private fun persistBadge(userId: Long, badge: RemoteBadgeInfo?) {
        try {
            val prefs = ApplicationLoader.applicationContext.getSharedPreferences(BADGES_PREFS, android.content.Context.MODE_PRIVATE)
            val editor = prefs.edit()
            if (badge == null) {
                editor.remove("b_$userId")
            } else {
                val obj = JSONObject()
                    .put("tier", badge.tier)
                    .put("method", badge.method)
                    .put("note", badge.note)
                    .put("ref", badge.ref)
                    .put("granted_at", badge.grantedAtSec)
                editor.putString("b_$userId", obj.toString())
            }
            editor.apply()
        } catch (_: Throwable) {
        }
    }

    private fun updateBadgeCacheEntry(userId: Long, badge: RemoteBadgeInfo?, hasBadgeField: Boolean = true): Boolean {
        if (userId <= 0L || !hasBadgeField) return false
        ensureBadgePrefsLoaded()
        badgeFetchAtMs[userId] = System.currentTimeMillis()
        val prev = badgeCache[userId]
        val changed = prev != badge
        if (badge == null) {
            badgeCache.remove(userId)
        } else {
            badgeCache[userId] = badge
        }
        if (changed) {
            persistBadge(userId, badge)
        }
        return changed
    }

    private fun notifyBadgeInterfacesChanged() {
        AndroidUtilities.runOnUIThread {
            try {
                for (acc in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
                    if (UserConfig.getInstance(acc).isClientActivated) {
                        org.telegram.messenger.NotificationCenter.getInstance(acc).postNotificationName(
                            org.telegram.messenger.NotificationCenter.updateInterfaces,
                            org.telegram.messenger.MessagesController.UPDATE_MASK_STATUS
                        )
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun getCachedBadge(userId: Long): RemoteBadgeInfo? {
        if (userId <= 0L) return null
        ensureBadgePrefsLoaded()
        return badgeCache[userId]
    }

    @JvmStatic
    fun hasSupporterBadge(userId: Long): Boolean = getCachedBadge(userId) != null

    @JvmStatic
    fun isPremiumTierBadge(userId: Long): Boolean {
        val tier = getCachedBadge(userId)?.tier ?: return false
        return tier == "nft" || tier == "stars" || tier == "gift"
    }

    @JvmStatic
    fun hasAnyAccountSupporterBadge(): Boolean {
        ensureBadgePrefsLoaded()
        for (i in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
            val uc = UserConfig.getInstance(i)
            val uid = uc.clientUserId
            if (uc.isClientActivated && uid > 0L && hasSupporterBadge(uid)) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun refreshSelfBadgeAsync(account: Int) {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) return
        fetchProfileAsync(uid, forceRefresh = true) { data ->
            if (data != null) {
                notifyBadgeInterfacesChanged()
            }
        }
    }

    @JvmStatic
    fun fetchBadgesBatchIfStaleAsync(userIds: Collection<Long>) {
        if (userIds.isEmpty()) return
        ensureBadgePrefsLoaded()
        val now = System.currentTimeMillis()
        val stale = userIds.filter { uid ->
            uid > 0L && (now - (badgeFetchAtMs[uid] ?: 0L) > BADGE_TTL_MS)
        }.distinct().take(50)
        if (stale.isEmpty()) return
        for (uid in stale) {
            badgeFetchAtMs[uid] = now
        }
        fetchPresenceBatchAsync(stale) {}
    }

    @JvmStatic
    fun claimSupporterBadgeAsync(
        account: Int,
        tier: String,
        method: String,
        ref: String = "",
        note: String = "",
        callback: (Boolean, RemoteBadgeInfo?) -> Unit
    ) {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) {
            AndroidUtilities.runOnUIThread { callback(false, null) }
            return
        }
        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account)
            if (token.isNullOrEmpty()) {
                AndroidUtilities.runOnUIThread { callback(false, null) }
                return@postRunnable
            }
            val body = JSONObject()
                .put("tier", tier)
                .put("method", method)
                .put("ref", ref)
                .put("note", note)
                .toString()
            val raw = httpFallback("POST", "/v1/badge/claim", body, token)
            var parsed: RemoteBadgeInfo? = null
            var ok = false
            if (!raw.isNullOrEmpty()) {
                try {
                    val obj = JSONObject(raw)
                    ok = obj.optBoolean("ok", false)
                    parsed = parseBadgeJson(obj.optJSONObject("badge"))
                } catch (_: Throwable) {
                }
            }
            if (ok && parsed != null) {
                updateBadgeCacheEntry(uid, parsed, hasBadgeField = true)
                notifyBadgeInterfacesChanged()
            }
            AndroidUtilities.runOnUIThread { callback(ok && parsed != null, parsed) }
        }
    }

    @JvmStatic
    fun revokeSupporterBadgeAsync(account: Int, callback: (Boolean) -> Unit) {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) {
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account)
            if (token.isNullOrEmpty()) {
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            val raw = httpFallback("DELETE", "/v1/badge/claim", null, token)
            val ok = try {
                !raw.isNullOrEmpty() && JSONObject(raw).optBoolean("ok", false)
            } catch (_: Throwable) {
                false
            }
            if (ok) {
                updateBadgeCacheEntry(uid, null, hasBadgeField = true)
                notifyBadgeInterfacesChanged()
            }
            AndroidUtilities.runOnUIThread { callback(ok) }
        }
    }

    @JvmStatic
    fun getCachedProfileFast(userId: Long): RemoteProfileData? {
        val raw = RustNativeBridge.nativeProfileGetCachedOnly(userId) ?: return null
        return parseProfileJson(userId, raw)
    }

    private val inFlightProfileCallbacks = HashMap<Long, MutableList<(RemoteProfileData?) -> Unit>>()
    private val lastProfileForceFetchMs = HashMap<Long, Long>()

    @JvmStatic
    fun fetchProfileAsync(userId: Long, forceRefresh: Boolean = false, callback: (RemoteProfileData?) -> Unit) {
        if (userId <= 0L) {
            callback(null)
            return
        }
        val nowMs = System.currentTimeMillis()
        val effectiveForce = synchronized(lock) {
            if (!forceRefresh) {
                false
            } else {
                val lastMs = lastProfileForceFetchMs[userId] ?: 0L
                nowMs - lastMs >= 12_000L
            }
        }
        if (!effectiveForce) {
            getCachedProfileFast(userId)?.let {
                callback(it)
                return
            }
        }
        val shouldStartNetwork = synchronized(lock) {
            val list = inFlightProfileCallbacks[userId]
            if (list != null) {
                list.add(callback)
                false
            } else {
                inFlightProfileCallbacks[userId] = mutableListOf(callback)
                if (effectiveForce) {
                    lastProfileForceFetchMs[userId] = nowMs
                }
                true
            }
        }
        if (!shouldStartNetwork) return

        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            var raw = try {
                RustNativeBridge.nativeProfileFetchCached(url, userId, effectiveForce)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeProfileFetchCached failed uid=$userId", t)
                null
            }
            if (raw.isNullOrEmpty()) {
                raw = httpFallback("GET", "/v1/profile/$userId")
            }
            Log.i(TAG, "fetchProfileAsync uid=$userId rawLen=${raw?.length ?: -1}")
            val parsed = parseProfileJson(userId, raw)
            val callbacks = synchronized(lock) {
                inFlightProfileCallbacks.remove(userId) ?: emptyList()
            }
            AndroidUtilities.runOnUIThread {
                for (cb in callbacks) {
                    cb(parsed)
                }
            }
        }
    }

    @JvmStatic
    fun fetchPresenceBatchAsync(userIds: List<Long>, callback: (Map<Long, RemotePresenceInfo?>) -> Unit) {
        if (userIds.isEmpty()) {
            callback(emptyMap())
            return
        }
        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            val outMap = HashMap<Long, RemotePresenceInfo?>()
            try {
                val arr = JSONArray()
                userIds.take(50).forEach { arr.put(it.toString()) }
                val body = JSONObject().put("user_ids", arr).toString()
                var raw = RustNativeBridge.nativePresenceFetchBatch(url, body)
                if (raw.isNullOrEmpty()) {
                    raw = httpFallback("POST", "/v1/presence/batch", body)
                }
                if (!raw.isNullOrEmpty()) {
                    val rootObj = JSONObject(raw)
                    val items = rootObj.optJSONObject("items")
                    if (items != null) {
                        val keys = items.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val uid = k.toLongOrNull() ?: continue
                            val pObj = items.optJSONObject(k)
                            if (pObj == null) {
                                outMap[uid] = null
                            } else {
                                val kind = pObj.optString("kind", "none")
                                if (kind == "voice" || kind == "game" || kind == "music") {
                                    outMap[uid] = RemotePresenceInfo(
                                        kind = kind,
                                        title = pObj.optString("title", ""),
                                        subtitle = pObj.optString("subtitle", ""),
                                        extraId = pObj.optString("extra_id", ""),
                                        username = pObj.optString("username", ""),
                                        iconKey = pObj.optString("icon_key", ""),
                                        startedAtSec = pObj.optLong("started_at", 0L),
                                        artB64 = pObj.optString("art_b64", "")
                                    )
                                } else {
                                    outMap[uid] = null
                                }
                            }
                        }
                    }
                    val badgesObj = rootObj.optJSONObject("badges")
                    if (badgesObj != null) {
                        var anyBadgeChanged = false
                        val bKeys = badgesObj.keys()
                        while (bKeys.hasNext()) {
                            val k = bKeys.next()
                            val uid = k.toLongOrNull() ?: continue
                            val parsedBadge = parseBadgeJson(badgesObj.optJSONObject(k))
                            if (updateBadgeCacheEntry(uid, parsedBadge, hasBadgeField = true)) {
                                anyBadgeChanged = true
                            }
                        }
                        if (anyBadgeChanged) {
                            notifyBadgeInterfacesChanged()
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            AndroidUtilities.runOnUIThread { callback(outMap) }
        }
    }

    @JvmStatic
    fun syncPresenceAsync(
        account: Int,
        kind: String,
        title: String = "",
        subtitle: String = "",
        extraId: String = "",
        username: String = "",
        iconKey: String = "",
        startedAtSec: Long = 0L,
        artB64: String = ""
    ) {
        val url = getWorkerUrl()
        val myUid = UserConfig.getInstance(account).clientUserId
        if (myUid <= 0L) return
        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account) ?: return@postRunnable
            val json = JSONObject().apply {
                put("kind", kind)
                if (kind != "none") {
                    put("title", title)
                    put("subtitle", subtitle)
                    if (extraId.isNotEmpty()) put("extra_id", extraId)
                    if (username.isNotEmpty()) put("username", username)
                    if (iconKey.isNotEmpty()) put("icon_key", iconKey)
                    if (artB64.isNotEmpty()) put("art_b64", artB64)
                    if (startedAtSec > 0L) put("started_at", startedAtSec)
                }
            }.toString()
            val artSig = if (artB64.isEmpty()) "" else "|${artB64.length}_${artB64.hashCode()}"
            val dedupKey = "$kind|$title|$subtitle|$extraId|$username$artSig"
            var synced = try {
                RustNativeBridge.nativePresenceSyncDedup(url, myUid, token, dedupKey, json)
            } catch (_: Throwable) {
                false
            }
            if (!synced) {
                synced = httpFallback("POST", "/v1/presence/update", json, token) != null
            }
            Log.i(TAG, "syncPresenceAsync kind=$kind hasArt=${artB64.isNotEmpty()} ok=$synced")
        }
    }

    @JvmStatic
    fun syncAutoBannerFromAvatar(account: Int, avatarBitmap: Bitmap?) {
        if (avatarBitmap == null || CherrygramAppearanceConfig.profileBannerMode != CherrygramAppearanceConfig.BANNER_MODE_AUTO) {
            return
        }
        val gradRaw = try {
            RustNativeBridge.nativeExtractBannerGradient(avatarBitmap)
        } catch (_: Throwable) {
            null
        } ?: return
        val parts = gradRaw.split('|')
        if (parts.size != 2) return
        val hex1 = parts[0]
        val hex2 = parts[1]
        CherrygramAppearanceConfig.bannerGradientHex1 = hex1
        CherrygramAppearanceConfig.bannerGradientHex2 = hex2
        pushCurrentBannerConfigAsync(account)
    }

    @JvmStatic
    fun pushCurrentBannerConfigAsync(account: Int) {
        val myUid = UserConfig.getInstance(account).clientUserId
        if (myUid <= 0L) return
        val mode = CherrygramAppearanceConfig.profileBannerMode
        val typeStr = when (mode) {
            CherrygramAppearanceConfig.BANNER_MODE_CUSTOM -> "custom"
            CherrygramAppearanceConfig.BANNER_MODE_OFF -> "off"
            else -> "auto"
        }
        val obj = JSONObject().apply {
            put("banner_type", typeStr)
            put("gradient_hex_1", CherrygramAppearanceConfig.bannerGradientHex1)
            put("gradient_hex_2", CherrygramAppearanceConfig.bannerGradientHex2)
            if (mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && CherrygramAppearanceConfig.bannerImageVersion.isNotEmpty()) {
                put("image_version", CherrygramAppearanceConfig.bannerImageVersion)
            }
        }
        val json = obj.toString()
        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account) ?: run {
                Log.w(TAG, "pushCurrentBannerConfigAsync skipped: no session token")
                return@postRunnable
            }
            var ok = try {
                RustNativeBridge.nativeBannerSyncIfChanged(url, myUid, token, json)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeBannerSyncIfChanged failed", t)
                false
            }
            if (!ok) {
                ok = httpFallback("POST", "/v1/banner/update", json, token) != null
            }
            Log.i(TAG, "pushCurrentBannerConfigAsync mode=$typeStr ver=${CherrygramAppearanceConfig.bannerImageVersion} ok=$ok")
        }
    }

    private data class PreparedBanner(
        val fullFile: File,
        val width: Int,
        val height: Int,
        val previewB64: String,
        val isGif: Boolean = false
    )

    data class BannerMediaResult(
        val bitmap: Bitmap?,
        val gifFile: File? = null
    )

    private fun isGifBytes(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 6) return false
        return bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
    }

    private fun isGifFile(file: File): Boolean {
        if (!file.exists() || file.length() < 6L) return false
        return try {
            val head = ByteArray(6)
            file.inputStream().use { ins ->
                if (ins.read(head) < 6) return false
            }
            isGifBytes(head)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun uploadCustomBannerFromPath(account: Int, sourcePath: String, callback: (Boolean) -> Unit) {
        Utilities.globalQueue.postRunnable {
            val prepared = prepareCompressedBannerFile(sourcePath)
            if (prepared == null) {
                Log.e(TAG, "uploadCustomBannerFromPath: prepareCompressedBannerFile failed path=$sourcePath")
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            val outFile = prepared.fullFile
            val myUid = UserConfig.getInstance(account).clientUserId
            if (myUid <= 0L) {
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            val token = ensureSessionTokenBlocking(account)
            if (token.isNullOrEmpty()) {
                Log.e(TAG, "uploadCustomBannerFromPath: missing worker session token")
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            val imageBytes = try {
                outFile.readBytes()
            } catch (t: Throwable) {
                Log.e(TAG, "uploadCustomBannerFromPath readBytes failed", t)
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            val g1 = CherrygramAppearanceConfig.bannerGradientHex1.ifEmpty { "#2C6FB8" }
            val g2 = CherrygramAppearanceConfig.bannerGradientHex2.ifEmpty { "#163B66" }
            val workerUrl = getWorkerUrl()
            var version = try {
                RustNativeBridge.nativeBannerUploadImage(workerUrl, myUid, token, g1, g2, imageBytes)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeBannerUploadImage failed", t)
                null
            }
            if (version.isNullOrEmpty()) {
                val respBytes = httpFallbackBytes(
                    method = "POST",
                    path = "/v1/banner/image",
                    bodyBytes = imageBytes,
                    bearer = token,
                    extraHeaders = mapOf(
                        "Content-Type" to if (prepared.isGif) "image/gif" else "image/jpeg",
                        "X-Gradient-1" to g1,
                        "X-Gradient-2" to g2
                    )
                )
                if (respBytes != null) {
                    version = try {
                        JSONObject(String(respBytes, Charsets.UTF_8))
                            .optJSONObject("banner")
                            ?.optString("image_version", "")
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
            val ok = !version.isNullOrEmpty()
            if (ok) {
                val ver = version!!
                val ext = if (prepared.isGif) "gif" else "jpg"
                try {
                    val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
                    val cacheFile = File(cacheDir, "banner_${myUid}_${ver}.$ext")
                    outFile.copyTo(cacheFile, overwrite = true)
                } catch (_: Throwable) {
                }
                CherrygramAppearanceConfig.bannerImageVersion = ver
                CherrygramAppearanceConfig.bannerPreviewB64 = prepared.previewB64
                CherrygramAppearanceConfig.bannerLocalCachePath = outFile.absolutePath
                CherrygramAppearanceConfig.profileBannerMode = CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                Log.i(TAG, "Banner uploaded to Cloudflare Worker uid=$myUid ver=$ver gif=${prepared.isGif} bytes=${imageBytes.size}")
            } else {
                Log.e(TAG, "Banner upload to Cloudflare Worker failed bytes=${imageBytes.size}")
            }
            AndroidUtilities.runOnUIThread { callback(ok) }
        }
    }

    @Suppress("DEPRECATION")
    private fun prepareCompressedBannerFile(sourcePath: String): PreparedBanner? {
        return try {
            val srcFile = File(sourcePath)
            if (isGifFile(srcFile)) {
                val fileSize = srcFile.length()
                if (fileSize <= 0L || fileSize > 2_800_000L) {
                    Log.w(TAG, "GIF banner too large: $fileSize bytes")
                    return null
                }
                val movie = android.graphics.Movie.decodeFile(sourcePath) ?: return null
                val mw = movie.width()
                val mh = movie.height()
                if (mw <= 0 || mh <= 0) return null
                // Enforce short animated GIF banners (up to 10s).
                if (movie.duration() > 10_000) {
                    Log.w(TAG, "GIF banner too long: ${movie.duration()}ms")
                    return null
                }
                val frame0 = BitmapFactory.decodeFile(sourcePath)
                if (frame0 != null) {
                    RustNativeBridge.nativeExtractBannerGradient(frame0)?.split('|')?.takeIf { it.size == 2 }?.let { parts ->
                        CherrygramAppearanceConfig.bannerGradientHex1 = parts[0]
                        CherrygramAppearanceConfig.bannerGradientHex2 = parts[1]
                    }
                }
                val previewB64 = if (frame0 != null) {
                    val prevW = (mw * 0.25f).toInt().coerceIn(48, 240)
                    val prevH = (mh * 0.25f).toInt().coerceIn(32, 160)
                    val thumb = Bitmap.createScaledBitmap(frame0, prevW, prevH, true)
                    val baos = ByteArrayOutputStream()
                    thumb.compress(Bitmap.CompressFormat.JPEG, 52, baos)
                    thumb.recycle()
                    frame0.recycle()
                    Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
                } else {
                    ""
                }
                val dir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
                val outFile = File(dir, "profile_banner_${System.currentTimeMillis()}.gif")
                srcFile.copyTo(outFile, overwrite = true)
                return PreparedBanner(outFile, mw, mh, previewB64, isGif = true)
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourcePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 1440 * 2 || bounds.outHeight / sample > 900 * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawDecoded = BitmapFactory.decodeFile(sourcePath, opts) ?: return null
            val decoded = applyExifOrientation(sourcePath, rawDecoded)
            val scale = minOf(1440f / maxOf(decoded.width, decoded.height), 1f)
            val targetW = (decoded.width * scale).toInt().coerceAtLeast(16)
            val targetH = (decoded.height * scale).toInt().coerceAtLeast(16)
            val scaled = if (targetW != decoded.width || targetH != decoded.height) {
                val rustDst = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                val usedRust = try {
                    RustNativeBridge.nativeResizeBannerRgba(decoded, rustDst)
                } catch (_: Throwable) {
                    false
                }
                if (usedRust) {
                    decoded.recycle()
                    rustDst
                } else {
                    rustDst.recycle()
                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { decoded.recycle() }
                }
            } else {
                decoded
            }

            RustNativeBridge.nativeExtractBannerGradient(scaled)?.split('|')?.takeIf { it.size == 2 }?.let { parts ->
                CherrygramAppearanceConfig.bannerGradientHex1 = parts[0]
                CherrygramAppearanceConfig.bannerGradientHex2 = parts[1]
            }

            val dir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
            val outFile = File(dir, "profile_banner_${System.currentTimeMillis()}.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }

            val prevW = (targetW * 0.25f).toInt().coerceIn(64, 320)
            val prevH = (targetH * 0.25f).toInt().coerceIn(32, 160)
            val thumb = Bitmap.createScaledBitmap(scaled, prevW, prevH, true)
            val baos = ByteArrayOutputStream()
            thumb.compress(Bitmap.CompressFormat.JPEG, 52, baos)
            thumb.recycle()
            val previewB64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)

            scaled.recycle()
            PreparedBanner(outFile, targetW, targetH, previewB64, isGif = false)
        } catch (t: Throwable) {
            Log.e(TAG, "prepareCompressedBannerFile error", t)
            null
        }
    }

    private fun applyExifOrientation(path: String, src: Bitmap): Bitmap {
        return try {
            val exif = android.media.ExifInterface(path)
            val orientation = exif.getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL
            )
            val m = android.graphics.Matrix()
            when (orientation) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.preScale(-1f, 1f)
                android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.preScale(1f, -1f)
                else -> return src
            }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).also {
                if (it !== src) src.recycle()
            }
        } catch (_: Throwable) {
            src
        }
    }

    private val inFlightBannerMediaDownloads = HashMap<String, MutableList<(BannerMediaResult?) -> Unit>>()

    @JvmStatic
    fun loadBannerBitmap(account: Int, info: RemoteBannerInfo, callback: (Bitmap?) -> Unit) {
        loadBannerMedia(account, info) { media ->
            callback(media?.bitmap)
        }
    }

    @JvmStatic
    fun loadBannerMedia(account: Int, info: RemoteBannerInfo, callback: (BannerMediaResult?) -> Unit) {
        if (info.bannerType != "custom") {
            callback(null)
            return
        }
        val verKey = info.imageVersion.ifEmpty { info.tgDocId.toString() }
        val cacheKey = "${info.userId}:$verKey"
        val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache")
        val gifCacheFile = if (info.userId > 0L && info.imageVersion.isNotEmpty()) {
            File(cacheDir, "banner_${info.userId}_${info.imageVersion}.gif")
        } else {
            null
        }
        val jpgCacheFile = if (info.userId > 0L && info.imageVersion.isNotEmpty()) {
            File(cacheDir, "banner_${info.userId}_${info.imageVersion}.jpg")
        } else if (info.tgDocId != 0L) {
            File(cacheDir, "banner_${info.tgDocId}.jpg")
        } else {
            null
        }
        if (gifCacheFile != null && gifCacheFile.exists()) {
            Utilities.globalQueue.postRunnable {
                val bmp = bannerBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }
                    ?: decodeScaledBitmap(gifCacheFile.absolutePath)?.also { bannerBitmapCache.put(cacheKey, it) }
                AndroidUtilities.runOnUIThread { callback(BannerMediaResult(bmp, gifCacheFile)) }
            }
            return
        }
        bannerBitmapCache.get(cacheKey)?.let { bmp ->
            if (!bmp.isRecycled) {
                callback(BannerMediaResult(bmp, null))
                return
            }
        }
        if (jpgCacheFile != null && jpgCacheFile.exists()) {
            Utilities.globalQueue.postRunnable {
                val isGif = isGifFile(jpgCacheFile)
                val resolvedGif = if (isGif) jpgCacheFile else null
                val bmp = decodeScaledBitmap(jpgCacheFile.absolutePath)
                if (bmp != null) bannerBitmapCache.put(cacheKey, bmp)
                AndroidUtilities.runOnUIThread { callback(BannerMediaResult(bmp, resolvedGif)) }
            }
            return
        }

        if (info.userId <= 0L) {
            callback(null)
            return
        }

        val waiters = inFlightBannerMediaDownloads.getOrPut(cacheKey) { mutableListOf() }
        val alreadyDownloading = waiters.isNotEmpty()
        waiters.add(callback)
        if (alreadyDownloading) return

        val workerUrl = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            var bytes = try {
                RustNativeBridge.nativeBannerFetchImage(workerUrl, info.userId, info.imageVersion)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeBannerFetchImage failed uid=${info.userId}", t)
                null
            }
            if (bytes == null || bytes.isEmpty()) {
                val q = if (info.imageVersion.isNotEmpty()) "?v=${info.imageVersion}" else ""
                bytes = httpFallbackBytes("GET", "/v1/banner/image/${info.userId}$q")
            }
            var result: BannerMediaResult? = null
            if (bytes != null && bytes.isNotEmpty()) {
                val isGif = isGifBytes(bytes)
                val targetFile = if (isGif) gifCacheFile ?: jpgCacheFile else jpgCacheFile
                try {
                    cacheDir.mkdirs()
                    targetFile?.writeBytes(bytes)
                } catch (_: Throwable) {
                }
                val bmp = decodeScaledBitmapBytes(bytes)
                if (bmp != null) {
                    bannerBitmapCache.put(cacheKey, bmp)
                }
                result = BannerMediaResult(bmp, if (isGif) targetFile else null)
            }
            val list = inFlightBannerMediaDownloads.remove(cacheKey) ?: emptyList()
            AndroidUtilities.runOnUIThread {
                for (cb in list) {
                    cb(result)
                }
            }
        }
    }

    private fun computeBannerSampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / sample > 1600) sample *= 2
        return sample
    }

    private fun decodeScaledBitmapBytes(bytes: ByteArray): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val sample = computeBannerSampleSize(opts.outWidth, opts.outHeight)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeScaledBitmap(path: String): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(path, opts)
            val sample = computeBannerSampleSize(opts.outWidth, opts.outHeight)
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        }
    }
}
