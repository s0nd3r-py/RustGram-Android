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
import me.s0nd3r.rustgram.features.RustControlCenterConfig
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
    // Blocking JNI/HTTP requests and media probes must never stall Telegram's shared queue.
    private val transportQueue by lazy { org.telegram.messenger.DispatchQueue("RustPresenceTransport") }
    private val bannerQueue by lazy { org.telegram.messenger.DispatchQueue("RustBannerMedia") }
    private val bannerTransportQueue by lazy { org.telegram.messenger.DispatchQueue("RustBannerTransport") }

    private fun httpFallback(
        method: String, path: String, bodyJson: String? = null, bearer: String? = null,
        origin: String = getWorkerUrl(), retryOn401OwnerUid: Long = 0L,
        stillAllowed: (() -> Boolean)? = null
    ): String? {
        val bytes = httpFallbackBytes(
            method = method,
            path = path,
            bodyBytes = bodyJson?.toByteArray(Charsets.UTF_8),
            bearer = bearer,
            extraHeaders = if (bodyJson != null) mapOf("Content-Type" to "application/json") else emptyMap(),
            origin = origin, retryOn401OwnerUid = retryOn401OwnerUid, stillAllowed = stillAllowed
        ) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun httpFallbackBytes(
        method: String,
        path: String,
        bodyBytes: ByteArray? = null,
        bearer: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        retryOn401OwnerUid: Long = 0L,
        origin: String = getWorkerUrl(),
        stillAllowed: (() -> Boolean)? = null
    ): ByteArray? {
        if (origin.isEmpty() || origin != getWorkerUrl() || stillAllowed?.invoke() == false) return null
        var connection: HttpURLConnection? = null
        try {
            val conn = URL("$origin$path").openConnection() as HttpURLConnection
            connection = conn
            conn.requestMethod = method
            conn.connectTimeout = 7000
            conn.readTimeout = 28000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", "RustGram-Android")
            if (!bearer.isNullOrEmpty()) conn.setRequestProperty("Authorization", "Bearer $bearer")
            for ((k, v) in extraHeaders) conn.setRequestProperty(k, v)
            if (bodyBytes != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bodyBytes.size)
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val maxBytes = if (method == "GET" && path.startsWith("/v1/banner/image/")) {
                    3 * 1024 * 1024
                } else 512 * 1024
                if (conn.contentLength > maxBytes) return null
                return conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    val output = ByteArrayOutputStream()
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0 || output.size() + count > maxBytes) return null
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray().takeIf { getWorkerUrl() == origin }
                }
            }
            conn.errorStream?.close()
            if (code != 401 || retryOn401OwnerUid <= 0L || bearer.isNullOrEmpty()) return null
        } catch (_: Exception) {
            return null
        } finally {
            connection?.disconnect()
        }
        // An in-flight 401 may arrive after a publication was disabled or its owner changed.
        if (getWorkerUrl() != origin || stillAllowed?.invoke() == false) return null
        val rejected = bearer ?: return null
        invalidateSessionTokenForOwner(retryOn401OwnerUid, origin, rejected)
        val fresh = ensureSessionTokenForOwnerBlocking(retryOn401OwnerUid, origin) ?: return null
        if (fresh == bearer) return null
        return httpFallbackBytes(method, path, bodyBytes, fresh, extraHeaders, origin = origin, stillAllowed = stillAllowed)
    }

    @JvmStatic
    fun invalidateSessionToken() {
        val ownerUid = UserConfig.getInstance(UserConfig.selectedAccount).clientUserId
        if (ownerUid > 0L) invalidateSessionTokenForOwner(ownerUid)
    }

    internal fun invalidateWorkerSessionToken(ownerUid: Long, origin: String = getWorkerUrl(), rejected: String? = null) {
        invalidateSessionTokenForOwner(ownerUid, origin, rejected)
    }

    private fun invalidateSessionTokenForOwner(ownerUid: Long, origin: String = getWorkerUrl(), rejected: String? = null) {
        val prefs = CherrygramAppearanceConfig.forOwnerUid(ownerUid)
        val token = rejected ?: prefs.workerToken(origin)
        if (token.isEmpty()) return
        prefs.clearRejectedToken(origin, token)
        try {
            RustNativeBridge.nativePresenceInvalidateSession(origin, ownerUid, token)
        } catch (_: UnsatisfiedLinkError) {
            // Java-only builds use the same owner-scoped HTTP fallback.
        }
    }

    private val lock = Any()
    private var activeRoomKey: String = ""
    private var activeRoomOrigin: String = ""
    private var roomGeneration: Long = 0L
    private var activeWs: WebSocket? = null
    private var activeOverlay: ChatPetOverlayView? = null
    private var lastConnectAttemptMs: Long = 0L
    private var pausedRoomAccount: Int = 0
    private var pausedRoomMyUid: Long = 0L
    private var pausedRoomPeerUid: Long = 0L
    private var pausedRoomOverlay: ChatPetOverlayView? = null

    private val bannerBitmapCache = object : LruCache<String, BannerMediaResult>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: BannerMediaResult): Int =
            (value.bitmap?.allocationByteCount ?: 0).coerceAtLeast(64 * 1024)
    }

    @JvmStatic
    fun normalizeWorkerUrl(input: String): String? {
        val raw = input.trim().ifEmpty { org.telegram.messenger.BuildVars.RUSTGRAM_WORKER_URL }
        val uri = try { java.net.URI(raw) } catch (_: Exception) { return null }
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || uri.rawQuery != null ||
            uri.rawFragment != null || !(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")) return null
        val host = uri.host?.lowercase() ?: return null
        val port = uri.port
        if (host.isEmpty() || uri.rawAuthority.endsWith(":") || (port != -1 && port !in 1..65535)) return null
        return if (port == -1 || port == 443) "https://$host" else "https://$host:$port"
    }

    @JvmStatic
    fun setWorkerUrl(input: String) {
        val origin = normalizeWorkerUrl(input) ?: return
        synchronized(lock) {
            if (origin == getWorkerUrl()) return
            CherrygramAppearanceConfig.rustgramWorkerUrl = origin
            disconnectPetRoom(activeOverlay)
            lastConnectAttemptMs = 0L
            profileMemCache.evictAll()
            partialProfileCache.clear()
            bannerBitmapCache.evictAll()
            lastProfileForceFetchMs.evictAll()
            lastProfileFetchMs.evictAll()
            badgeLoadScheduled = false
            badgeCache.evictAll()
            badgeFetchAtMs.evictAll()
        }
        notifyBadgeInterfacesChanged()
    }

    @Volatile private var normalizedWorker: Pair<String, String>? = null

    @JvmStatic
    fun getWorkerUrl(): String {
        val raw = CherrygramAppearanceConfig.rustgramWorkerUrl
        normalizedWorker?.let { if (it.first == raw) return it.second }
        val origin = normalizeWorkerUrl(raw).orEmpty()
        normalizedWorker = raw to origin
        return origin
    }

    @JvmStatic
    fun ensureSessionTokenBlocking(account: Int): String? {
        return ensureSessionTokenForOwnerBlocking(UserConfig.getInstance(account).clientUserId)
    }

    internal fun ensureWorkerSessionTokenBlocking(myUid: Long, origin: String = getWorkerUrl()): String? {
        return ensureSessionTokenForOwnerBlocking(myUid, origin)
    }

    private fun ensureSessionTokenForOwnerBlocking(myUid: Long, origin: String = getWorkerUrl()): String? {
        if (myUid <= 0L || origin.isEmpty() || getWorkerUrl() != origin) return null
        val prefs = CherrygramAppearanceConfig.forOwnerUid(myUid)
        val cached = prefs.workerToken(origin)
        var token = try {
            RustNativeBridge.nativePresenceRegisterSession(origin, myUid, cached)
        } catch (_: Throwable) {
            null
        }
        if (token.isNullOrEmpty()) {
            val raw = httpFallback("POST", "/v1/auth/register", """{"user_id":$myUid}""", origin = origin)
            if (!raw.isNullOrEmpty()) {
                token = try {
                    JSONObject(raw).optString("session_token", "")
                } catch (_: Exception) {
                    null
                }
            }
        }
        if (token.isNullOrEmpty() || token.length > 4096 || token.any { it.code !in 33..126 } ||
            getWorkerUrl() != origin) return null
        if (token != cached) prefs.saveWorkerToken(origin, token)
        return token
    }

    @JvmStatic
    fun checkWorkerHealthAsync(callback: (Long) -> Unit) {
        val url = getWorkerUrl()
        transportQueue.postRunnable {
            val rtt = try {
                if (url.isEmpty() || url != getWorkerUrl()) -1L else RustNativeBridge.nativePresenceHealthCheck(url)
            } catch (_: Throwable) {
                -1L
            }
            AndroidUtilities.runOnUIThread { callback(if (url == getWorkerUrl()) rtt else -1L) }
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
    fun petSupportsChat(): Boolean = when (CherrygramAppearanceConfig.clawdPetMode) {
        CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE, CherrygramAppearanceConfig.CLAWD_MODE_CHATS_ONLY -> true
        else -> false
    }

    @JvmStatic
    fun petSupportsSync(): Boolean = petSupportsChat() && when (CherrygramAppearanceConfig.clawdCompanionMode) {
        CherrygramAppearanceConfig.CLAWD_COMPANION_AUTO, CherrygramAppearanceConfig.CLAWD_COMPANION_DM_ALWAYS -> true
        else -> false
    }

    @JvmStatic
    @JvmOverloads
    fun canSharePetRoom(account: Int, myUid: Long, peerUid: Long, origin: String = getWorkerUrl()): Boolean =
            myUid > 0L && peerUid > 0L && myUid != peerUid &&
            origin.isNotEmpty() && origin == getWorkerUrl() && account == UserConfig.selectedAccount &&
            UserConfig.getInstance(account).clientUserId == myUid &&
            CherrygramAppearanceConfig.forOwnerUid(myUid).petRealtimeSync &&
            petSupportsSync() &&
            !RustControlCenterConfig.isPetSuppressed(peerUid)

    @JvmStatic
    fun connectPetRoom(account: Int, myUid: Long, peerUid: Long, overlay: ChatPetOverlayView) {
        val origin = getWorkerUrl()
        fun canConnect() = canSharePetRoom(account, myUid, peerUid, origin)
        if (!canConnect()) {
            disconnectPetRoom(overlay)
            return
        }
        val lo = minOf(myUid, peerUid)
        val hi = maxOf(myUid, peerUid)
        val key = "${lo}_${hi}"
        val generation: Long
        synchronized(lock) {
            if (pausedRoomAccount != account || pausedRoomMyUid != myUid || activeRoomOrigin != origin) {
                activeRoomKey = ""
                closeActiveSocketLocked()
            }
            if (activeOverlay !== overlay) {
                activeOverlay?.setRemotePeerPresence(false)
                activeOverlay?.setRealtimeTransport(false, null, null)
            }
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
                // A recreated overlay can take over a connection still being established.
                overlay.setRealtimeTransport(true, { pkt -> sendRoomPacket(key, pkt) }, { bin -> sendRoomBinary(key, bin) })
                overlay.setRemotePeerPresence(false)
                return
            }
            closeActiveSocketLocked()
            generation = roomGeneration
            activeRoomKey = key
            activeRoomOrigin = origin
            peerPresentInActiveRoom = false
            lastConnectAttemptMs = now
        }

        overlay.setRemotePeerPresence(false)
        overlay.setRealtimeTransport(true, { pkt -> sendRoomPacket(key, pkt) }, { bin -> sendRoomBinary(key, bin) })

        fun currentRoom(): Boolean = synchronized(lock) { generation == roomGeneration && activeRoomKey == key }
        transportQueue.postRunnable {
            if (!currentRoom() || !canConnect()) return@postRunnable
            val token = ensureSessionTokenForOwnerBlocking(myUid, origin) ?: return@postRunnable
            if (!currentRoom() || !canConnect()) return@postRunnable
            try {
                val wsUrl = RustNativeBridge.nativePresenceBuildWsUrl(origin, myUid, peerUid, token)
                val ws = WebSocketFactory().setConnectionTimeout(6000).createSocket(wsUrl)
                ws.pingInterval = 15_000L
                ws.addListener(object : WebSocketAdapter() {
                    private var lastPingSentMs = 0L

                    override fun onConnected(websocket: WebSocket?, headers: MutableMap<String, MutableList<String>>?) {
                        if (websocket == null || !ownsSocket(key, websocket)) return
                        lastPingSentMs = System.currentTimeMillis()
                        websocket.sendText("""{"type":"ping","ts":$lastPingSentMs}""")
                    }

                    private fun acceptPong(websocket: WebSocket?, sent: Long) {
                        synchronized(lock) {
                            if (generation != roomGeneration || websocket == null || activeWs !== websocket ||
                                sent <= 0L || sent != lastPingSentMs) return
                            lastRoomRttMs = (System.currentTimeMillis() - sent).coerceAtLeast(1L)
                            lastPingSentMs = 0L
                        }
                    }

                    override fun onBinaryMessage(websocket: WebSocket?, binary: ByteArray?) {
                        if (binary == null || binary.size != 16) return
                        deliverRoomEvent(generation, websocket, present = true, binary = binary)
                    }

                    override fun onTextMessage(websocket: WebSocket?, text: String?) {
                        if (text.isNullOrEmpty() || text.length > 4096 || !currentRoom()) return
                        if (text == "pong") {
                            acceptPong(websocket, lastPingSentMs)
                            return
                        }
                        val obj = try { JSONObject(text) } catch (_: Exception) { return }
                        when (val kind = obj.optString("type")) {
                            "pong" -> acceptPong(websocket, obj.optLong("client_ts", 0L))
                            "peer_joined", "peer_left" -> if (obj.optString("user_id") == peerUid.toString()) {
                                deliverRoomEvent(generation, websocket, present = kind == "peer_joined")
                            }
                            "grab", "throw", "tap_peer" -> deliverRoomEvent(generation, websocket, text = text)
                        }
                    }

                    override fun onDisconnected(
                        websocket: WebSocket?,
                        serverCloseFrame: WebSocketFrame?,
                        clientCloseFrame: WebSocketFrame?,
                        closedByServer: Boolean
                    ) {
                        loseRoomSocket(generation, websocket)
                    }

                    override fun onError(websocket: WebSocket?, cause: WebSocketException?) {
                        loseRoomSocket(generation, websocket, close = true)
                    }
                })
                if (!canConnect()) return@postRunnable
                synchronized(lock) {
                    if (generation != roomGeneration || activeRoomKey != key) return@postRunnable
                    activeWs = ws
                }
                ws.connect()
                if (!currentRoom() || !canConnect()) ws.disconnect()
            } catch (_: LinkageError) {
                loseRoomSocket(generation, synchronized(lock) { activeWs }, close = true)
            } catch (_: Exception) {
                loseRoomSocket(generation, synchronized(lock) { activeWs }, close = true)
            }
        }
    }

    private fun deliverRoomEvent(
        generation: Long, socket: WebSocket?, present: Boolean? = null, text: String? = null, binary: ByteArray? = null
    ) {
        val target = synchronized(lock) {
            if (generation != roomGeneration || socket == null || activeWs !== socket) return
            activeOverlay ?: return
        }
        // Queue on the UI thread, never on a detached View whose callbacks may survive reattachment.
        AndroidUtilities.runOnUIThread {
            if (!target.isAttachedToWindow) return@runOnUIThread
            synchronized(lock) {
                if (generation != roomGeneration || activeWs !== socket || activeOverlay !== target ||
                    !roomAllowedLocked()) return@runOnUIThread
                if (present != null) peerPresentInActiveRoom = present
            }
            if (present != null) target.setRemotePeerPresence(present)
            if (binary != null) target.applyRemoteBinary(binary)
            if (text != null) target.applyRemotePacket(text)
        }
    }

    private fun loseRoomSocket(generation: Long, socket: WebSocket?, close: Boolean = false) {
        if (socket == null) return
        val target = synchronized(lock) {
            if (generation != roomGeneration || activeWs !== socket) return
            activeWs = null
            peerPresentInActiveRoom = false
            lastRoomRttMs = -1L
            activeOverlay
        }
        if (close) releaseSocket(socket)
        if (target != null) AndroidUtilities.runOnUIThread {
            val disconnected = synchronized(lock) {
                generation == roomGeneration && activeWs == null && activeOverlay === target
            }
            if (disconnected) target.setRemotePeerPresence(false)
        }
    }

    @JvmStatic
    fun disconnectPetRoom(overlay: ChatPetOverlayView? = null) {
        synchronized(lock) {
            if (overlay != null && activeOverlay != null && activeOverlay !== overlay) {
                return
            }
            peerPresentInActiveRoom = false
            val target = activeOverlay ?: pausedRoomOverlay ?: overlay
            target?.setRemotePeerPresence(false)
            target?.setRealtimeTransport(false, null, null)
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
        val generation: Long
        synchronized(lock) {
            overlayToReset = activeOverlay
            peerPresentInActiveRoom = false
            activeRoomKey = ""
            closeActiveSocketLocked()
            generation = roomGeneration
        }
        if (overlayToReset != null) AndroidUtilities.runOnUIThread {
            val paused = synchronized(lock) {
                generation == roomGeneration && activeWs == null && activeOverlay === overlayToReset
            }
            if (paused) {
                overlayToReset.setRemotePeerPresence(false)
                overlayToReset.setRealtimeTransport(false, null, null)
            }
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
        roomGeneration++
        lastRoomRttMs = -1L
        activeRoomOrigin = ""
        val old = activeWs
        activeWs = null
        if (old != null) releaseSocket(old)
    }

    private fun releaseSocket(socket: WebSocket) {
        Utilities.globalQueue.postRunnable {
            try { socket.disconnect() } catch (_: Exception) {}
        }
    }

    private fun roomAllowedLocked(): Boolean = canSharePetRoom(
        pausedRoomAccount, pausedRoomMyUid, pausedRoomPeerUid, activeRoomOrigin
    )

    private fun ownsSocket(roomKey: String, socket: WebSocket): Boolean = synchronized(lock) {
        activeWs === socket && activeRoomKey == roomKey && roomAllowedLocked()
    }

    private fun sendRoomPacket(roomKey: String, json: String) {
        val ws = synchronized(lock) {
            if (activeRoomKey == roomKey) activeWs else null
        } ?: return
        if (!ws.isOpen) return
        Utilities.globalQueue.postRunnable {
            try {
                if (ws.isOpen && ownsSocket(roomKey, ws)) {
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
                if (ws.isOpen && ownsSocket(roomKey, ws)) {
                    ws.sendBinary(bytes)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun parsePresence(obj: JSONObject?): RemotePresenceInfo? {
        val kind = obj?.optString("kind", "none") ?: return null
        if (kind != "voice" && kind != "game" && kind != "music") return null
        return RemotePresenceInfo(
            kind = kind,
            title = obj.optString("title", "").take(256),
            subtitle = obj.optString("subtitle", "").take(256),
            extraId = obj.optString("extra_id", "").take(256),
            username = obj.optString("username", "").take(64),
            iconKey = obj.optString("icon_key", "").take(128),
            startedAtSec = obj.optLong("started_at", 0L).coerceAtLeast(0L),
            artB64 = obj.optString("art_b64", "").takeIf { it.length <= 16_384 }.orEmpty()
        )
    }

    private fun parseProfileJson(userId: Long, rawJson: String?, origin: String): RemoteProfileData? {
        if (rawJson.isNullOrEmpty()) return null
        return try {
            val root = JSONObject(rawJson)
            if (!root.optBoolean("ok", true)) return null
            val bObj = root.optJSONObject("banner")
            val banner = if (bObj != null) {
                val docIdStr = bObj.optString("tg_doc_id", "")
                val hashStr = bObj.optString("access_hash", "")
                val refB64 = bObj.optString("file_ref_b64", "").takeIf { it.length <= 4096 }.orEmpty()
                val refBytes = if (refB64.isNotEmpty()) {
                    try {
                        Base64.decode(refB64, Base64.NO_WRAP or Base64.URL_SAFE)
                    } catch (_: Throwable) {
                        null
                    }
                } else null
                RemoteBannerInfo(
                    userId = userId,
                    bannerType = bObj.optString("banner_type", "auto").takeIf {
                        it == "auto" || it == "custom" || it == "off"
                    } ?: "off",
                    imageVersion = bObj.optString("image_version", "").takeIf(::validBannerVersion).orEmpty(),
                    tgDocId = docIdStr.toLongOrNull() ?: 0L,
                    accessHash = hashStr.toLongOrNull() ?: 0L,
                    fileRef = refBytes,
                    dcId = bObj.optInt("dc_id", 0),
                    docSize = bObj.optLong("doc_size", 0L),
                    previewB64 = bObj.optString("preview_b64", "").takeIf { it.length <= 65_536 }.orEmpty(),
                    gradientHex1 = bObj.optString("gradient_hex_1", "").takeIf { it.length == 7 } ?: "#2C6FB8",
                    gradientHex2 = bObj.optString("gradient_hex_2", "").takeIf { it.length == 7 } ?: "#163B66",
                    scale = bObj.optDouble("scale", 1.0).toFloat().coerceIn(0.5f, 2.5f),
                    offsetX = bObj.optDouble("offset_x", 0.0).toFloat().coerceIn(-1.0f, 1.0f),
                    offsetY = bObj.optDouble("offset_y", 0.0).toFloat().coerceIn(-1.0f, 1.0f)
                )
            } else null

            val presence = parsePresence(root.optJSONObject("presence"))
            val badgeObj = root.optJSONObject("badge")
            val badge = parseBadgeJson(badgeObj)
            updateBadgeCacheEntry(userId, badge, origin, hasBadgeField = root.has("badge"))

            root.optJSONObject("cosmetics")?.let { cObj ->
                parseCosmeticsBackup(userId, cObj)?.let { restored ->
                    AndroidUtilities.runOnUIThread {
                        me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager.applyRemoteBackup(restored)
                    }
                }
            }

            root.optJSONObject("pet")?.let { petObj ->
                me.s0nd3r.rustgram.pet.PetSyncManager.ingestEmbeddedPet(userId, petObj)
            }

            RemoteProfileData(userId, banner, presence, badge)
        } catch (_: Throwable) {
            null
        }
    }

    private const val BADGES_PREFS = "rustgram_badges_cache"
    private const val BADGE_TTL_MS = 180_000L
    private val badgeFetchAtMs = LruCache<Long, Long>(512)
    @Volatile private var badgeLoadScheduled = false
    private val badgeCache = object : LruCache<Long, RemoteBadgeInfo>(256) {
        override fun entryRemoved(evicted: Boolean, key: Long, oldValue: RemoteBadgeInfo, newValue: RemoteBadgeInfo?) {
            if (evicted && badgeLoadScheduled) {
                badgeFetchAtMs.remove(key)
                persistBadge(key, null)
            }
        }
    }

    // A cell can read a badge while being bound. Do not open preferences or
    // parse a whole file of JSON on that path. This task runs before HTTP on
    // the same serial transport queue, so it cannot overwrite a newer reply.
    private fun ensureBadgePrefsLoaded() {
        if (badgeLoadScheduled) return
        synchronized(lock) {
            if (badgeLoadScheduled) return
            badgeLoadScheduled = true
            val origin = getWorkerUrl()
            if (origin.isEmpty()) return
            transportQueue.postRunnable {
                try {
                    val prefs = ApplicationLoader.applicationContext.getSharedPreferences(BADGES_PREFS, android.content.Context.MODE_PRIVATE)
                    if (prefs.getString("origin", null) != origin) {
                        synchronized(lock) {
                            if (origin == getWorkerUrl()) prefs.edit().clear().putString("origin", origin).apply()
                        }
                        return@postRunnable
                    }
                    val restored = mutableMapOf<Long, RemoteBadgeInfo>()
                    for ((k, v) in prefs.all) {
                        if (!k.startsWith("b_") || v !is String || v.length > 4096) continue
                        val uid = k.substring(2).toLongOrNull()?.takeIf { it > 0L } ?: continue
                        val obj = try { JSONObject(v) } catch (_: Exception) { continue }
                        restored[uid] = parseBadgeJson(obj) ?: continue
                        if (restored.size == 256) break
                    }
                    if (restored.isEmpty()) return@postRunnable
                    synchronized(lock) {
                        if (origin != getWorkerUrl()) return@postRunnable
                        for ((uid, badge) in restored) badgeCache.put(uid, badge)
                    }
                    notifyBadgeInterfacesChanged()
                } catch (_: Exception) {
                    // A damaged cache is rebuilt during the next server refresh.
                }
            }
        }
    }

    private fun parseBadgeJson(obj: JSONObject?): RemoteBadgeInfo? {
        if (obj == null) return null
        val tier = obj.optString("tier", "").trim()
        val method = obj.optString("method", "").trim()
        if (tier.isEmpty() || tier.length > 32 || method.length > 32) return null
        return RemoteBadgeInfo(
            tier = tier,
            method = method.ifEmpty { "manual" },
            note = obj.optString("note", "").take(256),
            ref = obj.optString("ref", "").takeIf { ref ->
                ref.length <= 256 && (ref.startsWith("https://t.me/nft/", true) || ref.startsWith("t.me/nft/", true))
            }.orEmpty(),
            grantedAtSec = obj.optLong("granted_at", 0L)
        )
    }

    private fun persistBadge(userId: Long, badge: RemoteBadgeInfo?) {
        try {
            val prefs = ApplicationLoader.applicationContext.getSharedPreferences(BADGES_PREFS, android.content.Context.MODE_PRIVATE)
            val editor = prefs.edit().putString("origin", getWorkerUrl())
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

    private fun updateBadgeCacheEntry(
        userId: Long, badge: RemoteBadgeInfo?, origin: String, hasBadgeField: Boolean = true
    ): Boolean = synchronized(lock) {
        if (userId <= 0L || !hasBadgeField || origin != getWorkerUrl()) return@synchronized false
        badgeFetchAtMs.put(userId, System.currentTimeMillis())
        if (badgeCache.get(userId) == badge) return@synchronized false
        if (badge == null) badgeCache.remove(userId) else badgeCache.put(userId, badge)
        persistBadge(userId, badge)
        true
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
        return badgeCache.get(userId)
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
        val stale = userIds.asSequence().filter { uid ->
            uid > 0L && now - (badgeFetchAtMs.get(uid) ?: 0L) !in 0L until BADGE_TTL_MS
        }.distinct().take(50).toList()
        if (stale.isEmpty()) return
        for (uid in stale) {
            badgeFetchAtMs.put(uid, now)
        }
        fetchPresenceBatchAsync(stale) {}
    }

    private val inFlightProfileCallbacks = HashMap<Pair<String, Long>, MutableList<(RemoteProfileData?) -> Unit>>()
    private val lastProfileForceFetchMs = LruCache<Long, Long>(256)
    private val lastProfileFetchMs = LruCache<Long, Long>(256)
    private val profileMemCache = LruCache<Long, RemoteProfileData>(256)
    private val partialProfileCache = ConcurrentHashMap.newKeySet<Long>()

    @JvmStatic
    fun getCachedProfileFast(userId: Long): RemoteProfileData? {
        return profileMemCache.get(userId)
    }

    @JvmStatic
    fun invalidateProfileCache(userId: Long) {
        if (userId > 0L) {
            profileMemCache.remove(userId)
            lastProfileFetchMs.remove(userId)
            partialProfileCache.remove(userId)
        }
    }

    @JvmStatic
    fun fetchProfileAsync(userId: Long, forceRefresh: Boolean = false, callback: (RemoteProfileData?) -> Unit) {
        val url = getWorkerUrl()
        if (userId <= 0L || url.isEmpty()) {
            callback(null)
            return
        }
        val nowMs = System.currentTimeMillis()
        val effectiveForce = synchronized(lock) {
            if (!forceRefresh) {
                false
            } else {
                val lastMs = lastProfileForceFetchMs.get(userId) ?: 0L
                nowMs - lastMs !in 0L until 12_000L
            }
        }
        val fresh = nowMs - (lastProfileFetchMs.get(userId) ?: 0L) in 0L until 120_000L
        if (!effectiveForce && fresh && !partialProfileCache.contains(userId)) {
            getCachedProfileFast(userId)?.let {
                callback(it)
                return
            }
        }
        val shouldStartNetwork = synchronized(lock) {
            val list = inFlightProfileCallbacks[url to userId]
            if (list != null) {
                list.add(callback)
                false
            } else {
                inFlightProfileCallbacks[url to userId] = mutableListOf(callback)
                if (effectiveForce) {
                    lastProfileForceFetchMs.put(userId, nowMs)
                }
                true
            }
        }
        if (!shouldStartNetwork) return
        ensureBadgePrefsLoaded()
        transportQueue.postRunnable {
            var raw = try {
                if (url == getWorkerUrl()) RustNativeBridge.nativeProfileFetchCached(url, userId, effectiveForce) else null
            } catch (_: LinkageError) {
                null
            } catch (_: Exception) {
                null
            }
            if (raw.isNullOrEmpty()) {
                raw = httpFallback("GET", "/v1/profile/$userId", origin = url)
            }
            val parsed = if (url == getWorkerUrl()) parseProfileJson(userId, raw, url) else null
            val callbacks = synchronized(lock) {
                if (url == getWorkerUrl() && parsed != null) {
                    profileMemCache.put(userId, parsed)
                    lastProfileFetchMs.put(userId, System.currentTimeMillis())
                    partialProfileCache.remove(userId)
                }
                inFlightProfileCallbacks.remove(url to userId) ?: emptyList()
            }
            AndroidUtilities.runOnUIThread {
                for (cb in callbacks) {
                    cb(parsed.takeIf { url == getWorkerUrl() })
                }
            }
        }
    }

    @JvmStatic
    fun fetchPresenceBatchAsync(userIds: List<Long>, callback: (Map<Long, RemotePresenceInfo?>) -> Unit) {
        val url = getWorkerUrl()
        val requested = userIds.asSequence().filter { it > 0 }.distinct().take(50).toSet()
        if (requested.isEmpty() || url.isEmpty()) {
            callback(emptyMap())
            return
        }
        ensureBadgePrefsLoaded()
        transportQueue.postRunnable {
            val outMap = HashMap<Long, RemotePresenceInfo?>()
            try {
                val arr = JSONArray()
                requested.forEach { arr.put(it.toString()) }
                val body = JSONObject().put("user_ids", arr).toString()
                var raw = try {
                    if (url == getWorkerUrl()) RustNativeBridge.nativePresenceFetchBatch(url, body) else null
                } catch (_: LinkageError) {
                    null
                } catch (_: Exception) {
                    null
                }
                if (raw.isNullOrEmpty()) {
                    raw = httpFallback("POST", "/v1/presence/batch", body, origin = url)
                }
                if (getWorkerUrl() == url && !raw.isNullOrEmpty()) {
                    val rootObj = JSONObject(raw)
                    val items = rootObj.optJSONObject("items")
                    if (items != null) {
                        val keys = items.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val uid = k.toLongOrNull()?.takeIf { it in requested } ?: continue
                            outMap[uid] = parsePresence(items.optJSONObject(k))
                        }
                    }
                    val badgesObj = rootObj.optJSONObject("badges")
                    if (badgesObj != null) {
                        var anyBadgeChanged = false
                        val bKeys = badgesObj.keys()
                        while (bKeys.hasNext()) {
                            val k = bKeys.next()
                            val uid = k.toLongOrNull()?.takeIf { it in requested } ?: continue
                            val parsedBadge = parseBadgeJson(badgesObj.optJSONObject(k))
                            if (updateBadgeCacheEntry(uid, parsedBadge, url)) {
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
            AndroidUtilities.runOnUIThread { callback(if (getWorkerUrl() == url) outMap else emptyMap()) }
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
        if (myUid <= 0L || url.isEmpty()) return
        val owner = CherrygramAppearanceConfig.forOwnerUid(myUid)
        fun stillAllowed(): Boolean = url == getWorkerUrl() && UserConfig.getInstance(account).clientUserId == myUid &&
            (kind == "none" || (UserConfig.selectedAccount == account && !RustControlCenterConfig.isPresenceSuppressedByAutomation())) &&
            owner.canPublishPresence(kind, url)
        if (!stillAllowed()) return
        transportQueue.postRunnable {
            if (!stillAllowed()) return@postRunnable
            val token = ensureSessionTokenForOwnerBlocking(myUid, url) ?: return@postRunnable
            if (!stillAllowed()) return@postRunnable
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
            if (!synced && stillAllowed()) {
                synced = httpFallback("POST", "/v1/presence/update", json, token, url, myUid, ::stillAllowed) != null
            }
            if (synced && stillAllowed()) {
                if (kind == "none") owner.finishPresenceClear(url)
                val presence = if (kind == "none") null else RemotePresenceInfo(
                    kind, title, subtitle, extraId, username, iconKey, startedAtSec, artB64
                )
                onPresencePublished(account, myUid, presence, url)
            }
        }
    }

    private fun onPresencePublished(account: Int, ownerUid: Long, presence: RemotePresenceInfo?, origin: String) {
        AndroidUtilities.runOnUIThread {
            // An account slot may have been logged out/reused while publishing.
            if (UserConfig.getInstance(account).clientUserId != ownerUid || getWorkerUrl() != origin) return@runOnUIThread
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
    fun syncAutoBannerFromAvatar(account: Int, avatarBitmap: Bitmap?): String? {
        val myUid = UserConfig.getInstance(account).clientUserId
        if (myUid <= 0L || avatarBitmap == null || avatarBitmap.isRecycled) return null
        val prefs = CherrygramAppearanceConfig.forOwnerUid(myUid)
        if (prefs.profileBannerMode != CherrygramAppearanceConfig.BANNER_MODE_AUTO) return null
        val colors = try {
            RustNativeBridge.nativeExtractBannerGradient(avatarBitmap)
        } catch (_: LinkageError) {
            null
        } catch (_: RuntimeException) {
            null
        } ?: return null
        if (colors.length != 15 || colors[0] != '#' || colors[7] != '|' || colors[8] != '#' ||
            colors.substring(1, 7).toIntOrNull(16) == null || colors.substring(9).toIntOrNull(16) == null ||
            UserConfig.getInstance(account).clientUserId != myUid ||
            prefs.profileBannerMode != CherrygramAppearanceConfig.BANNER_MODE_AUTO) return null
        prefs.updateAutoGradient(colors)
        val origin = getWorkerUrl()
        if (account == UserConfig.selectedAccount && prefs.needsAutoBannerSync(origin, colors)) {
            pushBannerConfigForOwnerAsync(myUid, origin)
        }
        return colors
    }

    @JvmStatic
    fun pushCurrentBannerConfigAsync(account: Int) {
        pushBannerConfigForOwnerAsync(UserConfig.getInstance(account).clientUserId)
    }

    private fun pushBannerConfigForOwnerAsync(myUid: Long, url: String = getWorkerUrl()) {
        if (myUid <= 0L) return
        val prefs = CherrygramAppearanceConfig.forOwnerUid(myUid)
        val mode = prefs.profileBannerMode
        val imageVersion = prefs.bannerImageVersion
        val autoColors = if (mode == CherrygramAppearanceConfig.BANNER_MODE_AUTO) prefs.autoBannerGradient else null
        fun current(): Boolean = url.isNotEmpty() && url == getWorkerUrl() && prefs.profileBannerMode == mode && when (mode) {
            CherrygramAppearanceConfig.BANNER_MODE_AUTO -> autoColors != null && prefs.needsAutoBannerSync(url, autoColors) &&
                UserConfig.getInstance(UserConfig.selectedAccount).clientUserId == myUid
            CherrygramAppearanceConfig.BANNER_MODE_CUSTOM -> prefs.bannerImageVersion == imageVersion
            CherrygramAppearanceConfig.BANNER_MODE_OFF -> true
            else -> false
        }
        if (!current()) return
        val typeStr = when (mode) {
            CherrygramAppearanceConfig.BANNER_MODE_CUSTOM -> "custom"
            CherrygramAppearanceConfig.BANNER_MODE_OFF -> "off"
            else -> "auto"
        }
        val obj = JSONObject().apply {
            put("banner_type", typeStr)
            if (mode == CherrygramAppearanceConfig.BANNER_MODE_OFF) return@apply
            if (autoColors != null) {
                put("gradient_hex_1", autoColors.substringBefore('|'))
                put("gradient_hex_2", autoColors.substringAfter('|'))
                return@apply
            }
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
        transportQueue.postRunnable {
            if (!current()) return@postRunnable
            val token = ensureSessionTokenForOwnerBlocking(myUid, url) ?: run {
                Log.w(TAG, "pushCurrentBannerConfigAsync skipped: no session token")
                return@postRunnable
            }
            if (!current()) return@postRunnable
            var ok = try {
                RustNativeBridge.nativeBannerSyncIfChanged(url, myUid, token, json)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeBannerSyncIfChanged failed", t)
                false
            }
            if (!ok && current()) {
                ok = httpFallbackBytes(
                    method = "POST",
                    path = "/v1/banner/update",
                    bodyBytes = json.toByteArray(Charsets.UTF_8),
                    bearer = token,
                    extraHeaders = mapOf("Content-Type" to "application/json"),
                    retryOn401OwnerUid = myUid, origin = url, stillAllowed = ::current
                ) != null
            }
            if (ok && autoColors != null && current()) prefs.markAutoBannerSynced(url, autoColors)
            if (!ok) Log.w(TAG, "Banner settings sync failed")
        }
    }

    private fun parseCosmeticsBackup(
        expectedUid: Long,
        obj: JSONObject
    ): me.s0nd3r.rustgram.cosmetics.UserCosmetics? {
        if (expectedUid <= 0L) return null
        val uidStr = obj.optString("uid", "")
        if (uidStr.isNotEmpty() && uidStr != expectedUid.toString()) return null
        val font = obj.optString("font", "default").ifEmpty { "default" }
        val color = obj.optString("color", "")
        val color2 = if (color.isNotEmpty()) obj.optString("color2", "") else ""
        val shape = obj.optString("avatar_shape", "circle").ifEmpty { "circle" }
        val effect = obj.optString("banner_effect", "none").ifEmpty { "none" }
        val updated = obj.optLong("updated_at", 0L)
        if (updated <= 0L) return null
        val builtin = me.s0nd3r.rustgram.cosmetics.CosmeticsDefaults.catalog
        if (builtin.fonts.none { it.id == font } || builtin.shapes.none { it.id == shape } ||
            builtin.effects.none { it.id == effect }) return null
        return me.s0nd3r.rustgram.cosmetics.UserCosmetics(expectedUid, font, color, color2, shape, effect, updated)
    }

    /** Persist the user's own cosmetics selection (font, color, gradient, shape, banner effect) to rustgram-sync. */
    @JvmStatic
    fun syncCosmeticsAsync(account: Int, data: me.s0nd3r.rustgram.cosmetics.UserCosmetics) {
        val url = getWorkerUrl()
        val myUid = UserConfig.getInstance(account).clientUserId
        if (url.isEmpty() || myUid <= 0L || myUid != data.uid) return
        val payload = JSONObject().apply {
            put("font", data.font)
            put("color", data.color)
            put("color2", if (data.color.isNotEmpty()) data.color2 else "")
            put("avatar_shape", data.avatarShape)
            put("banner_effect", data.bannerEffect)
        }.toString()
        fun current(): Boolean = url == getWorkerUrl() && UserConfig.getInstance(account).clientUserId == myUid
        transportQueue.postRunnable {
            if (!current()) return@postRunnable
            val token = ensureSessionTokenForOwnerBlocking(myUid, url) ?: run {
                Log.w(TAG, "syncCosmeticsAsync skipped: no session token")
                return@postRunnable
            }
            if (!current()) return@postRunnable
            val raw = httpFallbackBytes(
                method = "PUT",
                path = "/v1/cosmetics/me",
                bodyBytes = payload.toByteArray(Charsets.UTF_8),
                bearer = token,
                extraHeaders = mapOf("Content-Type" to "application/json"),
                retryOn401OwnerUid = myUid,
                origin = url,
                stillAllowed = ::current
            )?.let { String(it, Charsets.UTF_8) } ?: return@postRunnable
            val saved = try {
                val root = JSONObject(raw)
                if (!root.optBoolean("ok", false)) null
                else root.optJSONObject("cosmetics")?.let { parseCosmeticsBackup(myUid, it) }
            } catch (_: Throwable) {
                null
            } ?: return@postRunnable
            if (!current()) return@postRunnable
            AndroidUtilities.runOnUIThread {
                if (current()) {
                    me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager.applyRemoteBackup(saved, acknowledgeDraft = data)
                }
            }
        }
    }

    /** Restore the user's own cosmetics from rustgram-sync on fresh login/reinstall. */
    @JvmStatic
    fun restoreOwnCosmeticsAsync(account: Int) {
        val url = getWorkerUrl()
        val myUid = UserConfig.getInstance(account).clientUserId
        if (url.isEmpty() || myUid <= 0L) return
        fun current(): Boolean = url == getWorkerUrl() && UserConfig.getInstance(account).clientUserId == myUid
        transportQueue.postRunnable {
            if (!current()) return@postRunnable
            val token = ensureSessionTokenForOwnerBlocking(myUid, url) ?: return@postRunnable
            if (!current()) return@postRunnable
            val raw = httpFallbackBytes(
                method = "GET",
                path = "/v1/cosmetics/me",
                bearer = token,
                retryOn401OwnerUid = myUid,
                origin = url,
                stillAllowed = ::current
            )?.let { String(it, Charsets.UTF_8) } ?: return@postRunnable
            val restored = try {
                val root = JSONObject(raw)
                if (!root.optBoolean("ok", false)) null
                else root.optJSONObject("cosmetics")?.let { parseCosmeticsBackup(myUid, it) }
            } catch (_: Throwable) {
                null
            } ?: return@postRunnable
            if (!current()) return@postRunnable
            AndroidUtilities.runOnUIThread {
                if (current()) {
                    me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager.applyRemoteBackup(restored)
                }
            }
        }
    }

    /** Public, unauthenticated batch read of cosmetics (font, color, shape, effect) from rustgram-sync. */
    @JvmStatic
    fun fetchCosmeticsBatchAsync(userIds: Collection<Long>, callback: (Boolean, JSONObject?) -> Unit) {
        val url = getWorkerUrl()
        if (url.isEmpty() || userIds.isEmpty()) {
            callback(false, null)
            return
        }
        val payload = JSONObject().put("user_ids", JSONArray(userIds)).toString()
        fun current(): Boolean = url == getWorkerUrl()
        transportQueue.postRunnable {
            if (!current()) {
                AndroidUtilities.runOnUIThread { callback(false, null) }
                return@postRunnable
            }
            val raw = httpFallbackBytes(
                method = "POST",
                path = "/v1/cosmetics/batch",
                bodyBytes = payload.toByteArray(Charsets.UTF_8),
                bearer = null,
                extraHeaders = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                origin = url,
                stillAllowed = ::current
            )?.let { String(it, Charsets.UTF_8) }
            val items = try {
                val root = if (raw != null) JSONObject(raw) else null
                if (root != null && root.optBoolean("ok", false)) root.optJSONObject("items") else null
            } catch (_: Throwable) {
                null
            }
            AndroidUtilities.runOnUIThread {
                callback(items != null && current(), if (current()) items else null)
            }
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

    @JvmStatic
    fun isGifFile(file: File): Boolean {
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
        bannerQueue.postRunnable {
            val srcFile = File(rawPath)
            val video = isVideoFile(srcFile)
            if (!entry.isVideo && edited == null && !video) {
                val res = prepareCompressedBannerFile(rawPath)
                AndroidUtilities.runOnUIThread { callback(res) }
                return@postRunnable
            }
            val meta = probeVideoMeta(rawPath, includeFrame = false)
            val needsConvert = edited != null || !srcFile.exists() || srcFile.length() > 2_750_000L || !video
            if (!needsConvert && meta != null && meta.durationMs in 1L..16_000L && maxOf(meta.width, meta.height) <= 1920) {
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
            val outFile = try {
                File.createTempFile("banner_conv_", ".mp4", ApplicationLoader.applicationContext.cacheDir)
            } catch (_: Exception) {
                AndroidUtilities.runOnUIThread { callback(null) }
                return@postRunnable
            }
            msg.attachPath = outFile.absolutePath
            val msgObj = org.telegram.messenger.MessageObject(account, msg, false, false).apply {
                videoEditedInfo = info
            }
            AndroidUtilities.runOnUIThread {
                val nc = NotificationCenter.getInstance(account)
                val controller = org.telegram.messenger.MediaController.getInstance()
                lateinit var observer: NotificationCenter.NotificationCenterDelegate
                lateinit var timeout: Runnable
                var finished = false
                fun finish(success: Boolean, cancel: Boolean = false) {
                    if (finished) return
                    finished = true
                    AndroidUtilities.cancelRunOnUIThread(timeout)
                    nc.removeObserver(observer, NotificationCenter.filePreparingFailed)
                    nc.removeObserver(observer, NotificationCenter.fileNewChunkAvailable)
                    if (cancel) controller.cancelVideoConvert(msgObj)
                    bannerQueue.postRunnable {
                        val draft = try {
                            if (success) prepareCompressedBannerFile(outFile.absolutePath) else null
                        } finally {
                            outFile.delete()
                        }
                        AndroidUtilities.runOnUIThread { callback(draft) }
                    }
                }
                timeout = Runnable { finish(false, cancel = true) }
                observer = NotificationCenter.NotificationCenterDelegate { notifId, _, args ->
                    if (args == null || args.firstOrNull() !== msgObj) return@NotificationCenterDelegate
                    if (notifId == NotificationCenter.filePreparingFailed) {
                        finish(false)
                    } else if (notifId == NotificationCenter.fileNewChunkAvailable &&
                        (args.getOrNull(3) as? Number)?.toLong()?.let { it > 0L } == true) {
                        finish(true)
                    }
                }
                nc.addObserver(observer, NotificationCenter.filePreparingFailed)
                nc.addObserver(observer, NotificationCenter.fileNewChunkAvailable)
                AndroidUtilities.runOnUIThread(timeout, 120_000L)
                try {
                    // The controller rejects an exclusive request while another conversion is running.
                    if (!controller.scheduleVideoConvert(msgObj, true, true, false)) finish(false)
                } catch (_: RuntimeException) {
                    finish(false, cancel = true)
                }
            }
        }
    }

    private data class VideoMeta(val width: Int, val height: Int, val rotation: Int, val durationMs: Long, val frame0: Bitmap?)

    private fun probeVideoMeta(path: String, includeFrame: Boolean = true): VideoMeta? {
        val mmr = android.media.MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            val w = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = when {
                !includeFrame && w > 0 && h > 0 -> null
                android.os.Build.VERSION.SDK_INT >= 27 -> mmr.getScaledFrameAtTime(
                    0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720
                )
                w in 1..1920 && h in 1..1920 -> mmr.getFrameAtTime(0L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                else -> null
            }
            if (w <= 0 && frame == null) return null
            val rw = if (w > 0) w else (frame?.width ?: 0)
            val rh = if (h > 0) h else (frame?.height ?: 0)
            if (rw <= 0 || rh <= 0) {
                frame?.recycle()
                return null
            }
            if (!includeFrame) frame?.recycle()
            VideoMeta(rw, rh, rot, dur, if (includeFrame) frame else null)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to read banner metadata")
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
        val workerUrl = getWorkerUrl()
        bannerQueue.postRunnable {
            val prepared = prepareCompressedBannerFile(sourcePath)
            if (prepared == null) {
                Log.e(TAG, "Unable to prepare banner for upload")
                AndroidUtilities.runOnUIThread { callback(false) }
                return@postRunnable
            }
            bannerTransportQueue.postRunnable {
                uploadPreparedBannerInternal(prefs, workerUrl, prepared, scale, offsetX, offsetY) { ok ->
                    // Only this entry point owns the temporary prepared copy.
                    if (!ok) bannerQueue.postRunnable { prepared.fullFile.delete() }
                    callback(ok)
                }
            }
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
        val workerUrl = getWorkerUrl()
        bannerTransportQueue.postRunnable {
            uploadPreparedBannerInternal(prefs, workerUrl, prepared, scale, offsetX, offsetY, callback)
        }
    }

    private fun validBannerVersion(value: String?): Boolean {
        return value != null && value.length in 1..128 && value.all {
            it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || it == '.'
        }
    }

    private fun bannerPreferencesForAccount(account: Int): CherrygramAppearanceConfig.OwnerPreferences? {
        val ownerUid = UserConfig.getInstance(account).clientUserId
        return if (ownerUid > 0L) CherrygramAppearanceConfig.forOwnerUid(ownerUid) else null
    }

    private fun uploadPreparedBannerInternal(
        prefs: CherrygramAppearanceConfig.OwnerPreferences?,
        workerUrl: String,
        prepared: PreparedBanner,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        callback: (Boolean) -> Unit
    ) {
        val outFile = prepared.fullFile
        val size = outFile.length()
        if (prefs == null || workerUrl.isEmpty() || workerUrl != getWorkerUrl() || size !in 1L..(3L * 1024 * 1024)
            || !scale.isFinite() || !offsetX.isFinite() || !offsetY.isFinite()) {
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        val myUid = prefs.ownerUid
        val token = ensureSessionTokenForOwnerBlocking(myUid, workerUrl)
        if (token.isNullOrEmpty()) {
            Log.e(TAG, "uploadPreparedBannerInternal: missing worker session token")
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        val imageBytes = try {
            // A file may have been replaced after preparation. Never grow the buffer
            // to follow an unexpectedly large file or send a truncated upload.
            java.io.DataInputStream(outFile.inputStream()).use { stream ->
                ByteArray(size.toInt()).also {
                    stream.readFully(it)
                    if (stream.read() != -1) throw java.io.IOException("Banner size changed")
                }
            }
        } catch (_: java.io.IOException) {
            Log.e(TAG, "Unable to read the prepared banner")
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        if (workerUrl != getWorkerUrl()) {
            AndroidUtilities.runOnUIThread { callback(false) }
            return
        }
        val clampedScale = scale.coerceIn(0.5f, 2.5f)
        val clampedOx = offsetX.coerceIn(-1f, 1f)
        val clampedOy = offsetY.coerceIn(-1f, 1f)
        val g1 = prepared.gradientHex1.ifEmpty { prefs.bannerGradientHex1 }.ifEmpty { "#2C6FB8" }
        val g2 = prepared.gradientHex2.ifEmpty { prefs.bannerGradientHex2 }.ifEmpty { "#163B66" }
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
                retryOn401OwnerUid = myUid, origin = workerUrl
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
        val ok = validBannerVersion(version) && getWorkerUrl() == workerUrl
        if (ok) {
            val ver = version!!
            val retired = prefs.replaceCustomBanner(
                ver, outFile.absolutePath, prepared.previewB64, g1, g2, clampedScale, clampedOx, clampedOy
            )
            if (retired != null) {
                val oldSource = File(retired)
                val managedDir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache")
                if (oldSource.parentFile == managedDir &&
                    oldSource.name.matches(Regex("profile_banner_-?[0-9]+[.](jpg|gif|mp4|webm)"))) {
                    oldSource.delete()
                }
            }
            pushBannerConfigForOwnerAsync(myUid, workerUrl)
        } else {
            Log.e(TAG, "Banner upload to Worker failed ctype=$ctype bytes=${imageBytes.size}")
        }
        AndroidUtilities.runOnUIThread { callback(ok) }
    }

    @Suppress("DEPRECATION")
    private fun prepareCompressedBannerFile(sourcePath: String): PreparedBanner? {
        var gradientHex1 = ""
        var gradientHex2 = ""
        var partial: File? = null
        fun newSource(extension: String): File {
            val dir = File(ApplicationLoader.getFilesDirFixed(), "rust_cache").apply { mkdirs() }
            return File.createTempFile("profile_banner_", ".$extension", dir).also { partial = it }
        }
        fun copyAnimatedSource(source: File, extension: String, size: Long): File {
            val output = newSource(extension)
            source.inputStream().use { input ->
                output.outputStream().use { out ->
                    val buffer = ByteArray(32768)
                    var remaining = size
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        check(read > 0)
                        out.write(buffer, 0, read)
                        remaining -= read
                    }
                    check(input.read() == -1)
                }
            }
            return output
        }
        fun preview(frame: Bitmap?, width: Int, height: Int, animated: Boolean): String {
            if (frame == null) return ""
            try {
                val gradient = try {
                    RustNativeBridge.nativeExtractBannerGradient(frame)
                } catch (_: LinkageError) {
                    null
                }
                gradient?.split('|')?.takeIf { it.size == 2 }?.let { parts ->
                    gradientHex1 = parts[0]
                    gradientHex2 = parts[1]
                }
                val prevW = if (animated) (width / 4).coerceIn(48, 240) else (width / 4).coerceIn(64, 320)
                val prevH = (height / 4).coerceIn(32, 160)
                val thumb = Bitmap.createScaledBitmap(frame, prevW, prevH, true)
                val baos = ByteArrayOutputStream()
                try {
                    if (!thumb.compress(Bitmap.CompressFormat.JPEG, 52, baos)) return ""
                } finally {
                    if (thumb !== frame) thumb.recycle()
                }
                return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
            } finally {
                if (animated) frame.recycle()
            }
        }
        return try {
            val srcFile = File(sourcePath)
            if (isGifFile(srcFile)) {
                val fileSize = srcFile.length()
                if (fileSize <= 0L || fileSize > 2_900_000L) {
                    Log.w(TAG, "GIF banner too large: $fileSize bytes")
                    return null
                }
                val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(sourcePath, dimensions)
                val mw = dimensions.outWidth
                val mh = dimensions.outHeight
                if (mw !in 1..3840 || mh !in 1..3840 || mw * mh > 4_194_304) return null
                val previewB64 = preview(decodeScaledBitmap(sourcePath), mw, mh, true)
                val outFile = copyAnimatedSource(srcFile, "gif", fileSize)
                return PreparedBanner(outFile, mw, mh, previewB64, isGif = true, gradientHex1 = gradientHex1, gradientHex2 = gradientHex2)
            }

            if (isVideoFile(srcFile)) {
                val fileSize = srcFile.length()
                if (fileSize <= 0L || fileSize > 2_900_000L) {
                    Log.w(TAG, "Video banner too large for direct upload: $fileSize bytes")
                    return null
                }
                val meta = probeVideoMeta(sourcePath) ?: return null
                val previewB64 = preview(meta.frame0, meta.width, meta.height, true)
                val isWebm = try {
                    val h = ByteArray(4)
                    srcFile.inputStream().use { it.read(h) == 4 && h[0] == 0x1A.toByte() && h[1] == 0x45.toByte() }
                } catch (_: Throwable) {
                    false
                }
                val ext = if (isWebm) "webm" else "mp4"
                val outFile = copyAnimatedSource(srcFile, ext, fileSize)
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

            val outFile = newSource("jpg")
            val previewB64 = try {
                for (quality in intArrayOf(88, 78, 68, 60)) {
                    FileOutputStream(outFile).use { fos ->
                        check(scaled.compress(Bitmap.CompressFormat.JPEG, quality, fos))
                    }
                    if (outFile.length() <= 900_000L) break
                }
                preview(scaled, targetW, targetH, false)
            } finally {
                scaled.recycle()
            }
            PreparedBanner(outFile, targetW, targetH, previewB64, isGif = false, isVideo = false, gradientHex1 = gradientHex1, gradientHex2 = gradientHex2)
        } catch (t: Throwable) {
            partial?.delete()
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

    private fun beginBannerLoad(key: String, callback: (BannerMediaResult?) -> Unit): Boolean = synchronized(lock) {
        val waiting = inFlightBannerMediaDownloads[key]
        if (waiting != null) {
            waiting.add(callback)
            false
        } else {
            inFlightBannerMediaDownloads[key] = mutableListOf(callback)
            true
        }
    }

    // The settings header and self profile can be on the back stack together. Share the
    // decoded frame, never a running decoder. Receivers must not recycle the bitmap.
    @JvmStatic
    fun loadLocalBanner(path: String, callback: (BannerMediaResult?) -> Unit) {
        if (path.isEmpty()) {
            callback(null)
            return
        }
        val key = "local:$path"
        if (!beginBannerLoad(key, callback)) return
        bannerQueue.postRunnable {
            val media = try {
                decodeCachedBanner(File(path))
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            AndroidUtilities.runOnUIThread {
                val callbacks = synchronized(lock) { inFlightBannerMediaDownloads.remove(key) }
                callbacks?.forEach { it(media) }
            }
        }
    }

    @JvmStatic
    fun loadBannerBitmap(account: Int, info: RemoteBannerInfo, callback: (Bitmap?) -> Unit) {
        loadBannerMedia(account, info) { media ->
            callback(media?.bitmap)
        }
    }

    @JvmStatic
    fun loadBannerMedia(account: Int, info: RemoteBannerInfo, callback: (BannerMediaResult?) -> Unit) {
        val origin = getWorkerUrl()
        if (info.bannerType != "custom" || info.userId <= 0L || origin.isEmpty() ||
            (info.imageVersion.isNotEmpty() && !validBannerVersion(info.imageVersion))) {
            callback(null)
            return
        }
        val version = info.imageVersion.ifEmpty { "doc:${info.tgDocId}" }
        val key = "$origin:${info.userId}:$version"
        val cacheable = info.imageVersion.isNotEmpty() || info.tgDocId != 0L
        bannerBitmapCache.get(key)?.let { media ->
            if (media.bitmap?.isRecycled != true) {
                callback(media)
                return
            }
        }
        if (!beginBannerLoad(key, callback)) return

        // Cache lookup includes opening media headers. Keep it off the UI thread,
        // and do not let cache hits queue behind slow HTTP requests.
        bannerQueue.postRunnable {
            val cached = try {
                if (cacheable && origin == getWorkerUrl()) {
                    val file = remoteBannerFile(key)
                    if (file.isFile) decodeCachedBanner(file) else null
                } else null
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            if (cached != null || origin != getWorkerUrl()) {
                finishBannerLoad(origin, key, cacheable, cached)
            } else {
                bannerTransportQueue.postRunnable {
                    val downloaded = try {
                        if (origin == getWorkerUrl()) downloadBanner(origin, info, key) else null
                    } catch (_: Exception) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                    finishBannerLoad(origin, key, cacheable, downloaded)
                }
            }
        }
    }

    private fun finishBannerLoad(origin: String, key: String, cacheable: Boolean, media: BannerMediaResult?) {
        val callbacks = synchronized(lock) {
            if (cacheable && media != null && origin == getWorkerUrl()) bannerBitmapCache.put(key, media)
            inFlightBannerMediaDownloads.remove(key) ?: emptyList()
        }
        AndroidUtilities.runOnUIThread {
            for (cb in callbacks) cb(media.takeIf { origin == getWorkerUrl() })
        }
    }

    private fun downloadBanner(origin: String, info: RemoteBannerInfo, key: String): BannerMediaResult? {
        val nativeBytes = try {
            RustNativeBridge.nativeBannerFetchImage(origin, info.userId, info.imageVersion)
        } catch (_: LinkageError) {
            null
        } catch (_: Exception) {
            null
        }
        val bytes = nativeBytes?.takeIf { it.isNotEmpty() } ?: run {
            val query = if (info.imageVersion.isNotEmpty()) "?v=${info.imageVersion}" else ""
            httpFallbackBytes("GET", "/v1/banner/image/${info.userId}$query", origin = origin)
        } ?: return null
        if (origin != getWorkerUrl() || bytes.size !in 1..(3 * 1024 * 1024)) return null
        val target = remoteBannerFile(key)
        val dir = target.parentFile ?: return null
        dir.mkdirs()
        val temp = File.createTempFile("profile_", ".tmp", dir)
        try {
            temp.writeBytes(bytes)
            val media = decodeCachedBanner(temp) ?: return null
            if (!temp.renameTo(target)) return media.bitmap?.let { BannerMediaResult(it) }
            trimRemoteBannerCache(dir, target)
            return BannerMediaResult(media.bitmap, media.gifFile?.let { target }, media.videoFile?.let { target })
        } finally {
            temp.delete()
        }
    }

    private fun remoteBannerFile(key: String): File {
        val dir = File(ApplicationLoader.applicationContext.cacheDir, "rustgram_banners")
        val id = java.util.UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8))
        return File(dir, "$id.media")
    }

    private fun trimRemoteBannerCache(dir: File, keep: File) {
        val files = dir.listFiles { file -> file.name.endsWith(".media") } ?: return
        var total = files.sumOf { it.length() }
        val maxBytes = 48L * 1024L * 1024L
        if (total <= maxBytes && files.size <= 256) return
        var size = files.size
        for (file in files.sortedBy { it.lastModified() }) {
            if (file == keep) continue
            val length = file.length()
            if (file.delete()) {
                total -= length
                size--
            }
            if (total <= maxBytes && size <= 256) break
        }
    }

    private fun decodeCachedBanner(file: File): BannerMediaResult? {
        if (file.length() !in 1L..(3L * 1024L * 1024L)) return null
        val path = file.absolutePath
        if (isVideoFile(file)) {
            val meta = probeVideoMeta(path) ?: return null
            if (meta.width !in 1..3840 || meta.height !in 1..3840 || meta.width * meta.height > 8_294_400) {
                meta.frame0?.recycle()
                return null
            }
            return BannerMediaResult(meta.frame0, videoFile = file)
        }
        val gif = isGifFile(file)
        val image = decodeScaledBitmap(path) ?: return null
        return BannerMediaResult(image, gifFile = if (gif) file else null)
    }

    private fun computeBannerSampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (maxOf(width, height) / sample > 1600) sample *= 2
        return sample
    }

    @JvmStatic
    fun decodeScaledBitmap(path: String): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(path, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            if (opts.outMimeType == "image/gif" && (opts.outWidth > 3840 || opts.outHeight > 3840 ||
                    opts.outWidth * opts.outHeight > 4_194_304)) return null
            val sample = computeBannerSampleSize(opts.outWidth, opts.outHeight)
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        }
    }
}
