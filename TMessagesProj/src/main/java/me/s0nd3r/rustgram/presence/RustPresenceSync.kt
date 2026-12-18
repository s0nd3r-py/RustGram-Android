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
    val gradientHex2: String = "#163B66",
    val scale: Float = 1.0f,
    val offsetX: Float = 0.0f,
    val offsetY: Float = 0.0f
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
        extraHeaders: Map<String, String> = emptyMap(),
        retryOn401OwnerUid: Long = 0L
    ): ByteArray? {
        return try {
            val base = getWorkerUrl().trim().trimEnd('/')
            val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 7000
                readTimeout = 28000
                setRequestProperty("User-Agent", "RustGram-Android/13.2.2")
                if (!bearer.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
                for ((k, v) in extraHeaders) {
                    setRequestProperty(k, v)
                }
                if (bodyBytes != null) {
                    doOutput = true
                    setFixedLengthStreamingMode(bodyBytes.size)
                    outputStream.use { it.write(bodyBytes) }
                }
            }
            val code = conn.responseCode
            if (code == 401 && retryOn401OwnerUid > 0L && !bearer.isNullOrEmpty()) {
                try {
                    conn.errorStream?.close()
                } catch (_: Throwable) {
                }
                invalidateSessionTokenForOwner(retryOn401OwnerUid)
                val fresh = ensureSessionTokenForOwnerBlocking(retryOn401OwnerUid)
                if (!fresh.isNullOrEmpty() && fresh != bearer) {
                    return httpFallbackBytes(method, path, bodyBytes, fresh, extraHeaders)
                }
            }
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

    @JvmStatic
    fun invalidateSessionToken() {
        val ownerUid = UserConfig.getInstance(UserConfig.selectedAccount).clientUserId
        if (ownerUid > 0L) invalidateSessionTokenForOwner(ownerUid)
    }

    private fun invalidateSessionTokenForOwner(ownerUid: Long) {
        val prefs = CherrygramAppearanceConfig.forOwnerUid(ownerUid)
        prefs.cachedWorkerSessionToken = ""
        prefs.cachedWorkerTokenUid = ""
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
        return ensureSessionTokenForOwnerBlocking(UserConfig.getInstance(account).clientUserId)
    }

    private fun ensureSessionTokenForOwnerBlocking(myUid: Long): String? {
        if (myUid <= 0L) return null
        val prefs = CherrygramAppearanceConfig.forOwnerUid(myUid)
        val uidStr = myUid.toString()
        val cached = if (prefs.cachedWorkerTokenUid == uidStr) {
            prefs.cachedWorkerSessionToken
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
            prefs.cachedWorkerTokenUid = uidStr
            prefs.cachedWorkerSessionToken = token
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
            val token = ensureSessionTokenForOwnerBlocking(myUid) ?: return@postRunnable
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
                    gradientHex2 = bObj.optString("gradient_hex_2", "#163B66"),
                    scale = bObj.optDouble("scale", 1.0).toFloat().coerceIn(0.5f, 2.5f),
                    offsetX = bObj.optDouble("offset_x", 0.0).toFloat().coerceIn(-1.0f, 1.0f),
                    offsetY = bObj.optDouble("offset_y", 0.0).toFloat().coerceIn(-1.0f, 1.0f)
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
            val token = ensureSessionTokenForOwnerBlocking(uid)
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
            val token = ensureSessionTokenForOwnerBlocking(uid)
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

    private val inFlightProfileCallbacks = HashMap<Long, MutableList<(RemoteProfileData?) -> Unit>>()
    private val lastProfileForceFetchMs = HashMap<Long, Long>()
    private val profileMemCache = LruCache<Long, RemoteProfileData>(256)
    private val partialProfileCache = ConcurrentHashMap.newKeySet<Long>()

    @JvmStatic
    fun getCachedProfileFast(userId: Long): RemoteProfileData? {
        profileMemCache.get(userId)?.let { return it }
        val raw = RustNativeBridge.nativeProfileGetCachedOnly(userId) ?: return null
        return parseProfileJson(userId, raw)?.also { profileMemCache.put(userId, it) }
    }

    @JvmStatic
    fun invalidateProfileCache(userId: Long) {
        if (userId > 0L) {
            profileMemCache.remove(userId)
            partialProfileCache.remove(userId)
        }
    }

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
        if (!effectiveForce && !partialProfileCache.contains(userId)) {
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
            if (parsed != null) {
                profileMemCache.put(userId, parsed)
                partialProfileCache.remove(userId)
            }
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
            val token = ensureSessionTokenForOwnerBlocking(myUid) ?: return@postRunnable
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
            if (synced) {
                val presence = if (kind == "none") null else RemotePresenceInfo(
                    kind, title, subtitle, extraId, username, iconKey, startedAtSec, artB64
                )
                onPresencePublished(account, myUid, presence)
            }
            Log.i(TAG, "syncPresenceAsync kind=$kind hasArt=${artB64.isNotEmpty()} ok=$synced")
        }
    }

    private fun onPresencePublished(account: Int, ownerUid: Long, presence: RemotePresenceInfo?) {
        AndroidUtilities.runOnUIThread {
            // An account slot may have been logged out/reused while publishing.
            if (UserConfig.getInstance(account).clientUserId != ownerUid) return@runOnUIThread
            // HTTP publication also works when the native library is unavailable.
            val previous = runCatching { getCachedProfileFast(ownerUid) }.getOrNull()
            val updated = previous?.copy(presence = presence)
                ?: RemoteProfileData(ownerUid, null, presence, getCachedBadge(ownerUid))
            // A presence-only entry must not prevent the first full profile fetch.
            if (previous == null) partialProfileCache.add(ownerUid)
            profileMemCache.put(ownerUid, updated)
            if (previous == null || previous.presence != presence) {
                // The UID lets open profiles consume this cache update without a fetch.
                NotificationCenter.getInstance(account).postNotificationName(
                    NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_STATUS, ownerUid
                )
            }
        }
    }

    @JvmStatic
    fun syncAutoBannerFromAvatar(account: Int, avatarBitmap: Bitmap?) {
        val myUid = UserConfig.getInstance(account).clientUserId
        if (myUid <= 0L) return
        val prefs = CherrygramAppearanceConfig.forOwnerUid(myUid)
        if (avatarBitmap == null || prefs.profileBannerMode != CherrygramAppearanceConfig.BANNER_MODE_AUTO) {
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
        prefs.bannerGradientHex1 = hex1
        prefs.bannerGradientHex2 = hex2
        pushBannerConfigForOwnerAsync(myUid)
    }

    @JvmStatic
    fun pushCurrentBannerConfigAsync(account: Int) {
        pushBannerConfigForOwnerAsync(UserConfig.getInstance(account).clientUserId)
    }

    private fun pushBannerConfigForOwnerAsync(myUid: Long) {
        if (myUid <= 0L) return
        val prefs = CherrygramAppearanceConfig.forOwnerUid(myUid)
        val mode = prefs.profileBannerMode
        val imageVersion = prefs.bannerImageVersion
        val typeStr = when (mode) {
            CherrygramAppearanceConfig.BANNER_MODE_CUSTOM -> "custom"
            CherrygramAppearanceConfig.BANNER_MODE_OFF -> "off"
            else -> "auto"
        }
        val obj = JSONObject().apply {
            put("banner_type", typeStr)
            put("gradient_hex_1", prefs.bannerGradientHex1)
            put("gradient_hex_2", prefs.bannerGradientHex2)
            put("scale", prefs.bannerScale.coerceIn(0.5f, 2.5f).toDouble())
            put("offset_x", prefs.bannerOffsetX.coerceIn(-1f, 1f).toDouble())
            put("offset_y", prefs.bannerOffsetY.coerceIn(-1f, 1f).toDouble())
            if (mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && imageVersion.isNotEmpty()) {
                put("image_version", imageVersion)
            }
        }
        val json = obj.toString()
        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenForOwnerBlocking(myUid) ?: run {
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
                ok = httpFallbackBytes(
                    method = "POST",
                    path = "/v1/banner/update",
                    bodyBytes = json.toByteArray(Charsets.UTF_8),
                    bearer = token,
                    extraHeaders = mapOf("Content-Type" to "application/json"),
                    retryOn401OwnerUid = myUid
                ) != null
            }
            Log.i(TAG, "pushCurrentBannerConfigAsync mode=$typeStr ver=$imageVersion ok=$ok")
        }
    }

    data class PreparedBanner(
        val fullFile: File,
        val width: Int,
        val height: Int,
        val previewB64: String,
        val isGif: Boolean = false,
        val isVideo: Boolean = false,
        val gradientHex1: String = "",
        val gradientHex2: String = ""
    )

    data class BannerMediaResult(
        val bitmap: Bitmap?,
        val gifFile: File? = null,
        val videoFile: File? = null
    )

    @JvmStatic
    fun computeBannerDrawRect(
        containerW: Float,
        containerH: Float,
        mediaW: Int,
        mediaH: Int,
        userScale: Float,
        offsetX: Float,
        offsetY: Float,
        parallaxPx: Float,
        outRect: android.graphics.RectF
    ) {
        val mw = maxOf(1, mediaW).toFloat()
        val mh = maxOf(1, mediaH).toFloat()
        val widthScale = containerW / mw
        val coverScale = maxOf(widthScale, containerH / mh)
        val wideFit = mw * containerH > mh * containerW
        val baseScale = if (wideFit) widthScale else coverScale
        val s = userScale.coerceIn(0.5f, 2.5f)
        val dw = mw * baseScale * s
        val dh = mh * baseScale * s
        val defaultLeft = (containerW - dw) * 0.5f
        val defaultTop = if (wideFit && s <= 1.02f) {
            0f
        } else {
            (containerH - dh) * 0.42f
        }
        val panRangeX = maxOf(kotlin.math.abs(dw - containerW) * 0.5f, containerW * 0.35f)
        val panRangeY = maxOf(kotlin.math.abs(dh - containerH) * 0.5f, containerH * 0.35f)
        val left = defaultLeft + offsetX.coerceIn(-1f, 1f) * panRangeX
        val top = RustBannerLayout.clampTop(
            defaultTop + offsetY.coerceIn(-1f, 1f) * panRangeY + parallaxPx,
            containerH, dh
        )
        outRect.set(left, top, left + dw, top + dh)
    }

    private fun isGifBytes(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 6) return false
        return bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
    }

    @JvmStatic
    fun isVideoBytes(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 12) return false
        val isMp4 = bytes[4] == 'f'.code.toByte() &&
            bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() &&
            bytes[7] == 'p'.code.toByte()
        val isWebm = bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
        return isMp4 || isWebm
    }

    @JvmStatic
    fun isVideoFile(file: File): Boolean {
        if (!file.exists() || file.length() < 12L) return false
        return try {
            val head = ByteArray(12)
            file.inputStream().use { ins ->
                if (ins.read(head) < 12) return false
            }
            isVideoBytes(head)
        } catch (_: Throwable) {
            false
        }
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
    fun prepareBannerDraftSync(sourcePath: String): PreparedBanner? {
        return prepareCompressedBannerFile(sourcePath)
    }

    @JvmStatic
    fun prepareBannerVideoFromEntryAsync(
        account: Int,
        entry: org.telegram.messenger.MediaController.PhotoEntry,
        callback: (PreparedBanner?) -> Unit
    ) {
        val rawPath = entry.imagePath ?: entry.path
        if (rawPath.isNullOrEmpty()) {
            AndroidUtilities.runOnUIThread { callback(null) }
            return
        }
        val edited = entry.editedInfo
        if (!entry.isVideo && edited == null) {
            Utilities.globalQueue.postRunnable {
                val res = prepareCompressedBannerFile(rawPath)
                AndroidUtilities.runOnUIThread { callback(res) }
            }
            return
        }
        Utilities.globalQueue.postRunnable {
            val srcFile = File(rawPath)
            val meta = probeVideoMeta(rawPath)
            val needsConvert = edited != null || !srcFile.exists() || srcFile.length() > 2_750_000L || !isVideoFile(srcFile)
            if (!needsConvert && meta != null && meta.durationMs <= 16_000L) {
                val direct = prepareCompressedBannerFile(rawPath)
                AndroidUtilities.runOnUIThread { callback(direct) }
                return@postRunnable
            }
            val vw = edited?.originalWidth?.takeIf { it > 0 } ?: (meta?.width ?: 720)
            val vh = edited?.originalHeight?.takeIf { it > 0 } ?: (meta?.height ?: 720)
            val rot = edited?.rotationValue ?: (meta?.rotation ?: 0)
            val durMs = (edited?.originalDuration ?: meta?.durationMs ?: 6000L).coerceAtLeast(1000L)
            val info = org.telegram.messenger.VideoEditedInfo().apply {
                originalPath = rawPath
                originalWidth = vw
                originalHeight = vh
                rotationValue = rot
                originalDuration = durMs
                val reqStart = edited?.startTime?.takeIf { it >= 0L } ?: 0L
                val maxEnd = reqStart + 10_000_000L
                val reqEnd = edited?.endTime?.takeIf { it > reqStart } ?: (durMs * 1000L)
                startTime = reqStart
                endTime = minOf(reqEnd, maxEnd)
                val clipSec = ((endTime - startTime) / 1_000_000.0).coerceIn(1.0, 10.0)
                val maxSide = maxOf(vw, vh).coerceAtLeast(1)
                val scale = minOf(720f / maxSide, 1f)
                var outW = ((vw * scale).toInt() and -2).coerceAtLeast(16)
                var outH = ((vh * scale).toInt() and -2).coerceAtLeast(16)
                if (rot == 90 || rot == 270) {
                    val tmp = outW; outW = outH; outH = tmp
                }
                resultWidth = outW
                resultHeight = outH
                // Keep final video cleanly <= 2.3 MB for instant Worker upload
                bitrate = ((2_100_000.0 * 8.0) / clipSec).toInt().coerceIn(550_000, 1_800_000)
                framerate = 30
                muted = true
                volume = 0f
                shouldLimitFps = false
                filterState = edited?.filterState
                cropState = edited?.cropState
                paintPath = edited?.paintPath
                mediaEntities = edited?.mediaEntities
            }
            val msg = org.telegram.tgnet.TLRPC.TL_message().apply {
                id = 0
                message = ""
                media = org.telegram.tgnet.TLRPC.TL_messageMediaEmpty()
                action = org.telegram.tgnet.TLRPC.TL_messageActionEmpty()
                dialog_id = 0L
            }
            val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
            val outFile = File(cacheDir, "banner_conv_${System.currentTimeMillis()}.mp4")
            msg.attachPath = outFile.absolutePath
            val msgObj = org.telegram.messenger.MessageObject(account, msg, false, false).apply {
                videoEditedInfo = info
            }
            AndroidUtilities.runOnUIThread {
                val nc = NotificationCenter.getInstance(account)
                lateinit var observer: NotificationCenter.NotificationCenterDelegate
                observer = NotificationCenter.NotificationCenterDelegate { notifId, _, args ->
                    if (args == null || args.isEmpty() || args[0] !== msgObj) return@NotificationCenterDelegate
                    if (notifId == NotificationCenter.filePreparingFailed) {
                        nc.removeObserver(observer, NotificationCenter.filePreparingFailed)
                        nc.removeObserver(observer, NotificationCenter.fileNewChunkAvailable)
                        Log.e(TAG, "prepareBannerVideoFromEntryAsync video convert failed for $rawPath")
                        callback(null)
                    } else if (notifId == NotificationCenter.fileNewChunkAvailable) {
                        val finalPath = args[1] as? String ?: outFile.absolutePath
                        val finalSize = args[3] as? Long ?: 0L
                        if (finalSize > 0L) {
                            nc.removeObserver(observer, NotificationCenter.filePreparingFailed)
                            nc.removeObserver(observer, NotificationCenter.fileNewChunkAvailable)
                            Utilities.globalQueue.postRunnable {
                                val prepared = prepareCompressedBannerFile(finalPath)
                                AndroidUtilities.runOnUIThread { callback(prepared) }
                            }
                        }
                    }
                }
                nc.addObserver(observer, NotificationCenter.filePreparingFailed)
                nc.addObserver(observer, NotificationCenter.fileNewChunkAvailable)
                org.telegram.messenger.MediaController.getInstance().scheduleVideoConvert(msgObj, true, true, false)
            }
        }
    }

    private data class VideoMeta(val width: Int, val height: Int, val rotation: Int, val durationMs: Long, val frame0: Bitmap?)

    private fun probeVideoMeta(path: String): VideoMeta? {
        val mmr = android.media.MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            val w = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = mmr.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (w <= 0 && frame == null) return null
            val rw = if (w > 0) w else (frame?.width ?: 0)
            val rh = if (h > 0) h else (frame?.height ?: 0)
            if (rw <= 0 || rh <= 0) {
                frame?.recycle()
                return null
            }
            VideoMeta(rw, rh, rot, dur, frame)
        } catch (t: Throwable) {
            Log.w(TAG, "probeVideoMeta failed path=$path", t)
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmOverloads
    @JvmStatic
    fun uploadCustomBannerFromPath(
        account: Int,
        sourcePath: String,
        scale: Float = bannerPreferencesForAccount(account)?.bannerScale ?: 1.0f,
        offsetX: Float = bannerPreferencesForAccount(account)?.bannerOffsetX ?: 0.0f,
        offsetY: Float = bannerPreferencesForAccount(account)?.bannerOffsetY ?: 0.0f,
        callback: (Boolean) -> Unit
    ) {
        val prefs = bannerPreferencesForAccount(account)
        Utilities.globalQueue.postRunnable {
            val prepared = prepareCompressedBannerFile(sourcePath)
            if (prepared == null) {
                Log.e(TAG, "uploadCustomBannerFromPath: prepareCompressedBannerFile failed path=$sourcePath")
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            uploadPreparedBannerInternal(prefs, prepared, scale, offsetX, offsetY, callback)
        }
    }

    @JvmStatic
    fun uploadPreparedBannerFile(
        account: Int,
        prepared: PreparedBanner,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        callback: (Boolean) -> Unit
    ) {
        val prefs = bannerPreferencesForAccount(account)
        Utilities.globalQueue.postRunnable {
            uploadPreparedBannerInternal(prefs, prepared, scale, offsetX, offsetY, callback)
        }
    }

    private fun bannerPreferencesForAccount(account: Int): CherrygramAppearanceConfig.OwnerPreferences? {
        val ownerUid = UserConfig.getInstance(account).clientUserId
        return if (ownerUid > 0L) CherrygramAppearanceConfig.forOwnerUid(ownerUid) else null
    }

    private fun uploadPreparedBannerInternal(
        prefs: CherrygramAppearanceConfig.OwnerPreferences?,
        prepared: PreparedBanner,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        callback: (Boolean) -> Unit
    ) {
        val outFile = prepared.fullFile
        if (prefs == null) {
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        val myUid = prefs.ownerUid
        val token = ensureSessionTokenForOwnerBlocking(myUid)
        if (token.isNullOrEmpty()) {
            Log.e(TAG, "uploadPreparedBannerInternal: missing worker session token")
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        val imageBytes = try {
            outFile.readBytes()
        } catch (t: Throwable) {
            Log.e(TAG, "uploadPreparedBannerInternal readBytes failed", t)
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        val clampedScale = scale.coerceIn(0.5f, 2.5f)
        val clampedOx = offsetX.coerceIn(-1f, 1f)
        val clampedOy = offsetY.coerceIn(-1f, 1f)
        val g1 = prepared.gradientHex1.ifEmpty { prefs.bannerGradientHex1 }.ifEmpty { "#2C6FB8" }
        val g2 = prepared.gradientHex2.ifEmpty { prefs.bannerGradientHex2 }.ifEmpty { "#163B66" }
        val workerUrl = getWorkerUrl()
        val ctype = when {
            prepared.isGif -> "image/gif"
            prepared.isVideo -> if (isVideoBytes(imageBytes) && imageBytes[0] == 0x1A.toByte()) "video/webm" else "video/mp4"
            else -> "image/jpeg"
        }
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
                    "Content-Type" to ctype,
                    "X-Gradient-1" to g1,
                    "X-Gradient-2" to g2,
                    "X-Scale" to clampedScale.toString(),
                    "X-Offset-X" to clampedOx.toString(),
                    "X-Offset-Y" to clampedOy.toString()
                ),
                retryOn401OwnerUid = myUid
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
            val ext = when {
                prepared.isGif -> "gif"
                prepared.isVideo -> "mp4"
                else -> "jpg"
            }
            try {
                val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
                val cacheFile = File(cacheDir, "banner_${myUid}_${ver}.$ext")
                outFile.copyTo(cacheFile, overwrite = true)
            } catch (_: Throwable) {
            }
            prefs.bannerGradientHex1 = g1
            prefs.bannerGradientHex2 = g2
            prefs.bannerImageVersion = ver
            prefs.bannerPreviewB64 = prepared.previewB64
            prefs.bannerLocalCachePath = outFile.absolutePath
            prefs.bannerScale = clampedScale
            prefs.bannerOffsetX = clampedOx
            prefs.bannerOffsetY = clampedOy
            prefs.profileBannerMode = CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
            pushBannerConfigForOwnerAsync(myUid)
            Log.i(TAG, "Banner uploaded uid=$myUid ver=$ver ctype=$ctype bytes=${imageBytes.size} scale=$clampedScale")
        } else {
            Log.e(TAG, "Banner upload to Worker failed ctype=$ctype bytes=${imageBytes.size}")
        }
        AndroidUtilities.runOnUIThread { callback(ok) }
    }

    @Suppress("DEPRECATION")
    private fun prepareCompressedBannerFile(sourcePath: String): PreparedBanner? {
        var gradientHex1 = ""
        var gradientHex2 = ""
        return try {
            val srcFile = File(sourcePath)
            if (isGifFile(srcFile)) {
                val fileSize = srcFile.length()
                if (fileSize <= 0L || fileSize > 2_900_000L) {
                    Log.w(TAG, "GIF banner too large: $fileSize bytes")
                    return null
                }
                val movie = android.graphics.Movie.decodeFile(sourcePath)
                var mw = movie?.width() ?: 0
                var mh = movie?.height() ?: 0
                val frame0 = BitmapFactory.decodeFile(sourcePath)
                if ((mw <= 0 || mh <= 0) && frame0 != null) {
                    mw = frame0.width
                    mh = frame0.height
                }
                if (mw <= 0 || mh <= 0) {
                    frame0?.recycle()
                    return null
                }
                if (frame0 != null) {
                    RustNativeBridge.nativeExtractBannerGradient(frame0)?.split('|')?.takeIf { it.size == 2 }?.let { parts ->
                        gradientHex1 = parts[0]
                        gradientHex2 = parts[1]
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
                return PreparedBanner(outFile, mw, mh, previewB64, isGif = true, gradientHex1 = gradientHex1, gradientHex2 = gradientHex2)
            }

            if (isVideoFile(srcFile)) {
                val fileSize = srcFile.length()
                if (fileSize <= 0L || fileSize > 2_900_000L) {
                    Log.w(TAG, "Video banner too large for direct upload: $fileSize bytes")
                    return null
                }
                val meta = probeVideoMeta(sourcePath) ?: return null
                val frame0 = meta.frame0
                if (frame0 != null) {
                    RustNativeBridge.nativeExtractBannerGradient(frame0)?.split('|')?.takeIf { it.size == 2 }?.let { parts ->
                        gradientHex1 = parts[0]
                        gradientHex2 = parts[1]
                    }
                }
                val previewB64 = if (frame0 != null) {
                    val prevW = (meta.width * 0.25f).toInt().coerceIn(48, 240)
                    val prevH = (meta.height * 0.25f).toInt().coerceIn(32, 160)
                    val thumb = Bitmap.createScaledBitmap(frame0, prevW, prevH, true)
                    val baos = ByteArrayOutputStream()
                    thumb.compress(Bitmap.CompressFormat.JPEG, 52, baos)
                    thumb.recycle()
                    frame0.recycle()
                    Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
                } else {
                    ""
                }
                val isWebm = try {
                    val h = ByteArray(4)
                    srcFile.inputStream().use { it.read(h) == 4 && h[0] == 0x1A.toByte() && h[1] == 0x45.toByte() }
                } catch (_: Throwable) {
                    false
                }
                val ext = if (isWebm) "webm" else "mp4"
                val dir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
                val outFile = File(dir, "profile_banner_${System.currentTimeMillis()}.$ext")
                srcFile.copyTo(outFile, overwrite = true)
                return PreparedBanner(outFile, meta.width, meta.height, previewB64, isGif = false, isVideo = true, gradientHex1 = gradientHex1, gradientHex2 = gradientHex2)
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourcePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 1280 * 2 || bounds.outHeight / sample > 900 * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawDecoded = BitmapFactory.decodeFile(sourcePath, opts) ?: return null
            val decoded = applyExifOrientation(sourcePath, rawDecoded)
            val scale = minOf(1280f / maxOf(decoded.width, decoded.height), 1f)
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
                gradientHex1 = parts[0]
                gradientHex2 = parts[1]
            }

            val dir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
            val outFile = File(dir, "profile_banner_${System.currentTimeMillis()}.jpg")
            var jpegQuality = 88
            while (jpegQuality >= 60) {
                FileOutputStream(outFile).use { fos ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, fos)
                }
                if (outFile.length() <= 900_000L || jpegQuality == 60) break
                jpegQuality -= 10
            }

            val prevW = (targetW * 0.25f).toInt().coerceIn(64, 320)
            val prevH = (targetH * 0.25f).toInt().coerceIn(32, 160)
            val thumb = Bitmap.createScaledBitmap(scaled, prevW, prevH, true)
            val baos = ByteArrayOutputStream()
            thumb.compress(Bitmap.CompressFormat.JPEG, 52, baos)
            thumb.recycle()
            val previewB64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)

            scaled.recycle()
            PreparedBanner(outFile, targetW, targetH, previewB64, isGif = false, isVideo = false, gradientHex1 = gradientHex1, gradientHex2 = gradientHex2)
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
        } else null
        val videoCacheFile = if (info.userId > 0L && info.imageVersion.isNotEmpty()) {
            File(cacheDir, "banner_${info.userId}_${info.imageVersion}.mp4")
        } else null
        val jpgCacheFile = if (info.userId > 0L && info.imageVersion.isNotEmpty()) {
            File(cacheDir, "banner_${info.userId}_${info.imageVersion}.jpg")
        } else if (info.tgDocId != 0L) {
            File(cacheDir, "banner_${info.tgDocId}.jpg")
        } else null

        if (videoCacheFile != null && videoCacheFile.exists() && isVideoFile(videoCacheFile)) {
            Utilities.globalQueue.postRunnable {
                val bmp = bannerBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }
                    ?: probeVideoMeta(videoCacheFile.absolutePath)?.frame0?.also { bannerBitmapCache.put(cacheKey, it) }
                AndroidUtilities.runOnUIThread { callback(BannerMediaResult(bmp, null, videoCacheFile)) }
            }
            return
        }
        if (gifCacheFile != null && gifCacheFile.exists()) {
            Utilities.globalQueue.postRunnable {
                val bmp = bannerBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }
                    ?: decodeScaledBitmap(gifCacheFile.absolutePath)?.also { bannerBitmapCache.put(cacheKey, it) }
                AndroidUtilities.runOnUIThread { callback(BannerMediaResult(bmp, gifCacheFile, null)) }
            }
            return
        }
        bannerBitmapCache.get(cacheKey)?.let { bmp ->
            if (!bmp.isRecycled) {
                callback(BannerMediaResult(bmp, null, null))
                return
            }
        }
        if (jpgCacheFile != null && jpgCacheFile.exists()) {
            Utilities.globalQueue.postRunnable {
                val isGif = isGifFile(jpgCacheFile)
                val isVid = !isGif && isVideoFile(jpgCacheFile)
                val resolvedGif = if (isGif) jpgCacheFile else null
                val resolvedVid = if (isVid) jpgCacheFile else null
                val bmp = if (isVid) {
                    probeVideoMeta(jpgCacheFile.absolutePath)?.frame0
                } else {
                    decodeScaledBitmap(jpgCacheFile.absolutePath)
                }
                if (bmp != null) bannerBitmapCache.put(cacheKey, bmp)
                AndroidUtilities.runOnUIThread { callback(BannerMediaResult(bmp, resolvedGif, resolvedVid)) }
            }
            return
        }

        if (info.userId <= 0L) {
            callback(null)
            return
        }

        val shouldStartDownload = synchronized(lock) {
            val waiters = inFlightBannerMediaDownloads[cacheKey]
            if (waiters != null) {
                waiters.add(callback)
                false
            } else {
                inFlightBannerMediaDownloads[cacheKey] = mutableListOf(callback)
                true
            }
        }
        if (!shouldStartDownload) return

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
                val isVid = !isGif && isVideoBytes(bytes)
                val targetFile = when {
                    isGif -> gifCacheFile ?: jpgCacheFile
                    isVid -> videoCacheFile ?: jpgCacheFile
                    else -> jpgCacheFile
                }
                try {
                    cacheDir.mkdirs()
                    targetFile?.writeBytes(bytes)
                } catch (_: Throwable) {
                }
                val bmp = if (isVid && targetFile != null) {
                    probeVideoMeta(targetFile.absolutePath)?.frame0
                } else {
                    decodeScaledBitmapBytes(bytes)
                }
                if (bmp != null) {
                    bannerBitmapCache.put(cacheKey, bmp)
                }
                result = BannerMediaResult(
                    bitmap = bmp,
                    gifFile = if (isGif) targetFile else null,
                    videoFile = if (isVid) targetFile else null
                )
            }
            // Callers append on the UI thread while this request completes on
            // globalQueue. Transfer ownership of the complete waiter list atomically.
            val list = synchronized(lock) {
                inFlightBannerMediaDownloads.remove(cacheKey) ?: emptyList()
            }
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
