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
    val bannerType: String,
    val tgDocId: Long,
    val accessHash: Long,
    val fileRef: ByteArray?,
    val dcId: Int,
    val docSize: Long,
    val previewB64: String,
    val gradientHex1: String,
    val gradientHex2: String
)

data class RemotePresenceInfo(
    val kind: String,
    val title: String,
    val subtitle: String,
    val extraId: String,
    val username: String,
    val iconKey: String,
    val startedAtSec: Long
)

data class RemoteProfileData(
    val userId: Long,
    val banner: RemoteBannerInfo?,
    val presence: RemotePresenceInfo?
)

object RustPresenceSync {

    private const val TAG = "RustBanner"
    private const val ROOM_RECONNECT_COOLDOWN_MS = 2500L

    private fun httpFallback(method: String, path: String, bodyJson: String? = null, bearer: String? = null): String? {
        return try {
            val base = getWorkerUrl().trim().trimEnd('/')
            val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 5000
                readTimeout = 7000
                setRequestProperty("User-Agent", "RustGram-Android/13.2.2")
                if (!bearer.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
                if (bodyJson != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            if (code in 200..299) {
                text
            } else {
                Log.w(TAG, "httpFallback $method $path -> HTTP $code: $text")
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

    private val bannerBitmapCache = LruCache<Long, Bitmap>(24)
    private val inFlightBannerDownloads = ConcurrentHashMap<Long, MutableList<(Bitmap?) -> Unit>>()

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
            activeRoomKey = ""
            closeActiveSocketLocked()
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
                    bannerType = bObj.optString("banner_type", "auto"),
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
                if (kind != "none") {
                    RemotePresenceInfo(
                        kind = kind,
                        title = pObj.optString("title", ""),
                        subtitle = pObj.optString("subtitle", ""),
                        extraId = pObj.optString("extra_id", ""),
                        username = pObj.optString("username", ""),
                        iconKey = pObj.optString("icon_key", ""),
                        startedAtSec = pObj.optLong("started_at", 0L)
                    )
                } else null
            } else null

            RemoteProfileData(userId, banner, presence)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun getCachedProfileFast(userId: Long): RemoteProfileData? {
        val raw = RustNativeBridge.nativeProfileGetCachedOnly(userId) ?: return null
        return parseProfileJson(userId, raw)
    }

    @JvmStatic
    fun fetchProfileAsync(userId: Long, forceRefresh: Boolean = false, callback: (RemoteProfileData?) -> Unit) {
        if (userId <= 0L) {
            callback(null)
            return
        }
        if (!forceRefresh) {
            getCachedProfileFast(userId)?.let {
                callback(it)
                return
            }
        }
        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            var raw = try {
                RustNativeBridge.nativeProfileFetchCached(url, userId, forceRefresh)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeProfileFetchCached failed uid=$userId", t)
                null
            }
            if (raw.isNullOrEmpty()) {
                raw = httpFallback("GET", "/v1/profile/$userId")
            }
            Log.i(TAG, "fetchProfileAsync uid=$userId rawLen=${raw?.length ?: -1}")
            val parsed = parseProfileJson(userId, raw)
            AndroidUtilities.runOnUIThread { callback(parsed) }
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
                    val items = JSONObject(raw).optJSONObject("items")
                    if (items != null) {
                        val keys = items.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val uid = k.toLongOrNull() ?: continue
                            val pObj = items.optJSONObject(k)
                            if (pObj == null) {
                                outMap[uid] = null
                            } else {
                                outMap[uid] = RemotePresenceInfo(
                                    kind = pObj.optString("kind", "manual"),
                                    title = pObj.optString("title", ""),
                                    subtitle = pObj.optString("subtitle", ""),
                                    extraId = pObj.optString("extra_id", ""),
                                    username = pObj.optString("username", ""),
                                    iconKey = pObj.optString("icon_key", ""),
                                    startedAtSec = pObj.optLong("started_at", 0L)
                                )
                            }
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
        startedAtSec: Long = 0L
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
                    if (startedAtSec > 0L) put("started_at", startedAtSec)
                }
            }.toString()
            val dedupKey = "$kind|$title|$subtitle|$extraId|$username"
            var synced = try {
                RustNativeBridge.nativePresenceSyncDedup(url, myUid, token, dedupKey, json)
            } catch (_: Throwable) {
                false
            }
            if (!synced) {
                synced = httpFallback("POST", "/v1/presence/update", json, token) != null
            }
            Log.i(TAG, "syncPresenceAsync kind=$kind ok=$synced")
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
            if (mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && CherrygramAppearanceConfig.bannerTgDocId.isNotEmpty()) {
                put("tg_doc_id", CherrygramAppearanceConfig.bannerTgDocId)
                put("access_hash", CherrygramAppearanceConfig.bannerTgAccessHash)
                put("file_ref_b64", CherrygramAppearanceConfig.bannerTgFileRefB64)
                put("dc_id", CherrygramAppearanceConfig.bannerTgDcId)
                put("doc_size", CherrygramAppearanceConfig.bannerTgDocSize)
                if (CherrygramAppearanceConfig.bannerPreviewB64.isNotEmpty()) {
                    put("preview_b64", CherrygramAppearanceConfig.bannerPreviewB64)
                }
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
            Log.i(TAG, "pushCurrentBannerConfigAsync mode=$typeStr doc=${CherrygramAppearanceConfig.bannerTgDocId} ok=$ok")
        }
    }

    private data class PreparedBanner(
        val fullFile: File,
        val width: Int,
        val height: Int,
        val previewB64: String
    )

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
            Log.i(TAG, "uploadCustomBannerFromPath: prepared ${prepared.width}x${prepared.height} bytes=${outFile.length()} prevLen=${prepared.previewB64.length}")
            AndroidUtilities.runOnUIThread {
                try {
                    FileLoader.getInstance(account).uploadFile(outFile.absolutePath) { inputFile ->
                        if (inputFile == null) {
                            Log.e(TAG, "FileLoader.uploadFile returned null inputFile")
                            callback(false)
                            return@uploadFile
                        }
                        val req = TLRPC.TL_messages_sendMedia().apply {
                            peer = TLRPC.TL_inputPeerSelf()
                            silent = true
                            random_id = Utilities.random.nextLong()
                            media = TLRPC.TL_inputMediaUploadedDocument().apply {
                                file = inputFile
                                mime_type = "image/jpeg"
                                attributes.add(TLRPC.TL_documentAttributeFilename().apply {
                                    file_name = "rustgram_banner.jpg"
                                })
                                attributes.add(TLRPC.TL_documentAttributeImageSize().apply {
                                    w = prepared.width
                                    h = prepared.height
                                })
                            }
                        }
                        ConnectionsManager.getInstance(account).sendRequest(req, { response, error ->
                            var ok = false
                            var newMsgId = 0
                            var doc: TLRPC.Document? = null
                            if (error != null) {
                                Log.e(TAG, "TL_messages_sendMedia error code=${error.code} text=${error.text}")
                            }
                            if (response is TLRPC.Updates) {
                                for (upd in response.updates) {
                                    if (upd is org.telegram.tgnet.tl.TL_update.TL_updateNewMessage && upd.message != null) {
                                        newMsgId = upd.message.id
                                        doc = upd.message.media?.document
                                    } else if (upd is org.telegram.tgnet.tl.TL_update.TL_updateMessageID && newMsgId == 0) {
                                        newMsgId = upd.id
                                    }
                                }
                            }
                            if (doc != null) {
                                val prevSvcMsgId = CherrygramAppearanceConfig.bannerServiceMsgId
                                val myUid = UserConfig.getInstance(account).clientUserId
                                if (prevSvcMsgId > 0 && prevSvcMsgId != newMsgId && myUid > 0L) {
                                    MessagesController.authorizeServiceBannerDelete(myUid, prevSvcMsgId)
                                    val ids = ArrayList<Int>(1).apply { add(prevSvcMsgId) }
                                    MessagesController.getInstance(account).deleteMessages(ids, null, null, myUid, 0, true, 0)
                                }
                                try {
                                    val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
                                    val cacheFile = File(cacheDir, "banner_${doc.id}.jpg")
                                    outFile.copyTo(cacheFile, overwrite = true)
                                } catch (_: Throwable) {
                                }
                                CherrygramAppearanceConfig.bannerTgDocId = doc.id.toString()
                                CherrygramAppearanceConfig.bannerTgAccessHash = doc.access_hash.toString()
                                CherrygramAppearanceConfig.bannerTgFileRefB64 = if (doc.file_reference != null) {
                                    Base64.encodeToString(doc.file_reference, Base64.NO_WRAP or Base64.URL_SAFE)
                                } else ""
                                CherrygramAppearanceConfig.bannerTgDcId = doc.dc_id
                                CherrygramAppearanceConfig.bannerTgDocSize = doc.size
                                CherrygramAppearanceConfig.bannerPreviewB64 = prepared.previewB64
                                CherrygramAppearanceConfig.bannerServiceMsgId = newMsgId
                                CherrygramAppearanceConfig.bannerLocalCachePath = outFile.absolutePath
                                CherrygramAppearanceConfig.profileBannerMode = CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                                ok = true
                                Log.i(TAG, "Banner uploaded to TG CDN doc=${doc.id} dc=${doc.dc_id} size=${doc.size} msgId=$newMsgId")
                            } else {
                                Log.e(TAG, "Banner upload response had no document: ${response?.javaClass?.simpleName}")
                            }
                            AndroidUtilities.runOnUIThread {
                                if (ok) {
                                    pushCurrentBannerConfigAsync(account)
                                }
                                callback(ok)
                            }
                        }, ConnectionsManager.RequestFlagFailOnServerErrors)
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "uploadCustomBannerFromPath exception", t)
                    callback(false)
                }
            }
        }
    }

    private fun prepareCompressedBannerFile(sourcePath: String): PreparedBanner? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourcePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 1280 * 2 || bounds.outHeight / sample > 540 * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(sourcePath, opts) ?: return null
            val scale = minOf(1280f / decoded.width, 540f / decoded.height, 1f)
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
                scaled.compress(Bitmap.CompressFormat.JPEG, 86, fos)
            }

            val prevW = (targetW * 0.25f).toInt().coerceIn(64, 320)
            val prevH = (targetH * 0.25f).toInt().coerceIn(32, 160)
            val thumb = Bitmap.createScaledBitmap(scaled, prevW, prevH, true)
            val baos = ByteArrayOutputStream()
            thumb.compress(Bitmap.CompressFormat.JPEG, 52, baos)
            thumb.recycle()
            val previewB64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)

            scaled.recycle()
            PreparedBanner(outFile, targetW, targetH, previewB64)
        } catch (t: Throwable) {
            Log.e(TAG, "prepareCompressedBannerFile error", t)
            null
        }
    }

    @JvmStatic
    fun loadBannerBitmap(account: Int, info: RemoteBannerInfo, callback: (Bitmap?) -> Unit) {
        if (info.bannerType != "custom") {
            callback(null)
            return
        }
        if (info.tgDocId != 0L) {
            bannerBitmapCache.get(info.tgDocId)?.let {
                callback(it)
                return
            }
            val cachedFile = File(File(ApplicationLoader.getFilesDirFixed(), "rust_cache"), "banner_${info.tgDocId}.jpg")
            if (cachedFile.exists()) {
                Utilities.globalQueue.postRunnable {
                    val bmp = decodeScaledBitmap(cachedFile.absolutePath)
                    if (bmp != null) bannerBitmapCache.put(info.tgDocId, bmp)
                    AndroidUtilities.runOnUIThread { callback(bmp) }
                }
                return
            }
        }
        // Decode instant preview if available while full Telegram CDN document downloads
        if (info.previewB64.isNotEmpty()) {
            Utilities.globalQueue.postRunnable {
                val previewBmp = try {
                    val bytes = Base64.decode(info.previewB64, Base64.NO_WRAP or Base64.URL_SAFE)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } catch (_: Throwable) {
                    null
                }
                if (previewBmp != null) {
                    AndroidUtilities.runOnUIThread { callback(previewBmp) }
                }
            }
        }
        if (info.tgDocId == 0L || info.accessHash == 0L || info.dcId == 0) {
            return
        }
        val doc = TLRPC.TL_document().apply {
            id = info.tgDocId
            access_hash = info.accessHash
            file_reference = info.fileRef ?: ByteArray(0)
            dc_id = info.dcId
            size = info.docSize
            mime_type = "image/jpeg"
            attributes.add(TLRPC.TL_documentAttributeFilename().apply {
                file_name = "rustgram_banner.jpg"
            })
        }
        val attachFile = FileLoader.getInstance(account).getPathToAttach(doc, true)
        if (attachFile != null && attachFile.exists()) {
            Utilities.globalQueue.postRunnable {
                val bmp = decodeScaledBitmap(attachFile.absolutePath)
                if (bmp != null) bannerBitmapCache.put(info.tgDocId, bmp)
                AndroidUtilities.runOnUIThread { callback(bmp) }
            }
            return
        }

        val waiters = inFlightBannerDownloads.getOrPut(info.tgDocId) { mutableListOf() }
        val alreadyDownloading = waiters.isNotEmpty()
        waiters.add(callback)
        if (alreadyDownloading) return

        val fileName = FileLoader.getAttachFileName(doc)
        val nc = NotificationCenter.getInstance(account)
        val observer = object : NotificationCenter.NotificationCenterDelegate {
            override fun didReceivedNotification(id: Int, accountIdx: Int, vararg args: Any?) {
                val name = args.firstOrNull() as? String ?: return
                if (name != fileName) return
                nc.removeObserver(this, NotificationCenter.fileLoaded)
                nc.removeObserver(this, NotificationCenter.fileLoadFailed)
                val list = inFlightBannerDownloads.remove(info.tgDocId) ?: emptyList()
                if (id == NotificationCenter.fileLoaded) {
                    val loaded = FileLoader.getInstance(account).getPathToAttach(doc, true)
                    Utilities.globalQueue.postRunnable {
                        val bmp = if (loaded != null && loaded.exists()) {
                            try {
                                val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
                                loaded.copyTo(File(cacheDir, "banner_${info.tgDocId}.jpg"), overwrite = true)
                            } catch (_: Throwable) {
                            }
                            decodeScaledBitmap(loaded.absolutePath)
                        } else null
                        if (bmp != null) bannerBitmapCache.put(info.tgDocId, bmp)
                        AndroidUtilities.runOnUIThread { list.forEach { it(bmp) } }
                    }
                } else {
                    Log.w(TAG, "FileLoader failed to load banner doc=${info.tgDocId}; keeping preview/gradient")
                }
            }
        }
        nc.addObserver(observer, NotificationCenter.fileLoaded)
        nc.addObserver(observer, NotificationCenter.fileLoadFailed)
        FileLoader.getInstance(account).loadFile(doc, doc, FileLoader.PRIORITY_NORMAL, 1)
    }

    private fun decodeScaledBitmap(path: String): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while (opts.outWidth / sample > 1280 * 2) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        }
    }
}
