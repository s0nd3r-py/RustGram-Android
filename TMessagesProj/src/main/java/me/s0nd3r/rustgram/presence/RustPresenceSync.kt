package me.s0nd3r.rustgram.presence

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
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
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

data class RemoteBannerInfo(
    val bannerType: String,
    val tgDocId: Long,
    val accessHash: Long,
    val fileRef: ByteArray?,
    val dcId: Int,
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

    private const val ROOM_RECONNECT_COOLDOWN_MS = 2500L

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
        val token = RustNativeBridge.nativePresenceRegisterSession(getWorkerUrl(), myUid, cached)
        if (!token.isNullOrEmpty() && token != cached) {
            CherrygramAppearanceConfig.cachedWorkerTokenUid = uidStr
            CherrygramAppearanceConfig.cachedWorkerSessionToken = token
        }
        return token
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
                overlay.setRealtimeTransport(true) { pkt -> sendRoomPacket(key, pkt) }
                return
            }
            val now = System.currentTimeMillis()
            if (activeRoomKey == key && now - lastConnectAttemptMs < ROOM_RECONNECT_COOLDOWN_MS) {
                return
            }
            closeActiveSocketLocked()
            activeRoomKey = key
            lastConnectAttemptMs = now
        }

        overlay.setRealtimeTransport(true) { pkt -> sendRoomPacket(key, pkt) }

        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account) ?: return@postRunnable
            val wsUrl = RustNativeBridge.nativePresenceBuildWsUrl(getWorkerUrl(), myUid, peerUid, token)
            synchronized(lock) {
                if (activeRoomKey != key) return@postRunnable
            }
            try {
                val ws = WebSocketFactory().setConnectionTimeout(6000).createSocket(wsUrl)
                ws.addListener(object : WebSocketAdapter() {
                    override fun onTextMessage(websocket: WebSocket?, text: String?) {
                        if (text.isNullOrEmpty()) return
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
                        synchronized(lock) {
                            if (activeWs === websocket) {
                                activeWs = null
                            }
                        }
                    }

                    override fun onError(websocket: WebSocket?, cause: WebSocketException?) {
                        synchronized(lock) {
                            if (activeWs === websocket) {
                                activeWs = null
                            }
                        }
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
            overlay?.setRealtimeTransport(false, null)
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
            val raw = try {
                RustNativeBridge.nativeProfileFetchCached(url, userId, forceRefresh)
            } catch (_: Throwable) {
                null
            }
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
                val raw = RustNativeBridge.nativePresenceFetchBatch(url, body)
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
            try {
                RustNativeBridge.nativePresenceSyncDedup(url, myUid, token, dedupKey, json)
            } catch (_: Throwable) {
            }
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
            }
        }
        val json = obj.toString()
        val url = getWorkerUrl()
        Utilities.globalQueue.postRunnable {
            val token = ensureSessionTokenBlocking(account) ?: return@postRunnable
            try {
                RustNativeBridge.nativeBannerSyncIfChanged(url, myUid, token, json)
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun uploadCustomBannerFromPath(account: Int, sourcePath: String, callback: (Boolean) -> Unit) {
        Utilities.globalQueue.postRunnable {
            val outFile = prepareCompressedBannerFile(sourcePath)
            if (outFile == null) {
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            AndroidUtilities.runOnUIThread {
                try {
                    FileLoader.getInstance(account).uploadFile(outFile.absolutePath) { inputFile ->
                        if (inputFile == null) {
                            callback(false)
                            return@uploadFile
                        }
                        val req = TLRPC.TL_messages_uploadMedia().apply {
                            peer = TLRPC.TL_inputPeerSelf()
                            media = TLRPC.TL_inputMediaUploadedDocument().apply {
                                file = inputFile
                                mime_type = "image/jpeg"
                            }
                        }
                        ConnectionsManager.getInstance(account).sendRequest(req, { response, _ ->
                            var ok = false
                            if (response is TLRPC.TL_messageMediaDocument && response.document != null) {
                                val doc = response.document
                                CherrygramAppearanceConfig.bannerTgDocId = doc.id.toString()
                                CherrygramAppearanceConfig.bannerTgAccessHash = doc.access_hash.toString()
                                CherrygramAppearanceConfig.bannerTgFileRefB64 = if (doc.file_reference != null) {
                                    Base64.encodeToString(doc.file_reference, Base64.NO_WRAP or Base64.URL_SAFE)
                                } else ""
                                CherrygramAppearanceConfig.bannerTgDcId = doc.dc_id
                                CherrygramAppearanceConfig.bannerLocalCachePath = outFile.absolutePath
                                CherrygramAppearanceConfig.profileBannerMode = CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                                ok = true
                            }
                            AndroidUtilities.runOnUIThread {
                                if (ok) {
                                    pushCurrentBannerConfigAsync(account)
                                }
                                callback(ok)
                            }
                        }, ConnectionsManager.RequestFlagFailOnServerErrors)
                    }
                } catch (_: Throwable) {
                    callback(false)
                }
            }
        }
    }

    private fun prepareCompressedBannerFile(sourcePath: String): File? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourcePath, bounds)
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
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { decoded.recycle() }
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
            scaled.recycle()
            outFile
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun loadBannerBitmap(account: Int, info: RemoteBannerInfo, callback: (Bitmap?) -> Unit) {
        if (info.bannerType != "custom" || info.tgDocId == 0L || info.accessHash == 0L || info.dcId == 0) {
            callback(null)
            return
        }
        bannerBitmapCache.get(info.tgDocId)?.let {
            callback(it)
            return
        }
        val doc = TLRPC.TL_document().apply {
            id = info.tgDocId
            access_hash = info.accessHash
            file_reference = info.fileRef ?: ByteArray(0)
            dc_id = info.dcId
            mime_type = "image/jpeg"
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
                        val bmp = if (loaded != null && loaded.exists()) decodeScaledBitmap(loaded.absolutePath) else null
                        if (bmp != null) bannerBitmapCache.put(info.tgDocId, bmp)
                        AndroidUtilities.runOnUIThread { list.forEach { it(bmp) } }
                    }
                } else {
                    list.forEach { it(null) }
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
