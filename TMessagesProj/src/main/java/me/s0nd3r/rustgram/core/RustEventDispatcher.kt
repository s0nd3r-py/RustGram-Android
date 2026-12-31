package me.s0nd3r.rustgram.core

import android.graphics.Bitmap
import android.util.LruCache
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object RustEventDispatcher : RustCoreEventCallback {

    private val initialized = AtomicBoolean(false)
    private val nativeLoaded = AtomicBoolean(false)
    private val dialogSortBufferTL = object : ThreadLocal<ByteBuffer>() {
        override fun initialValue(): ByteBuffer {
            return ByteBuffer.allocateDirect(4096 * 24).order(ByteOrder.LITTLE_ENDIAN)
        }
    }

    @JvmStatic
    fun ensureInitialized(): Boolean {
        if (initialized.get()) {
            return true
        }
        synchronized(this) {
            if (initialized.get()) {
                return true
            }
            return try {
                if (nativeLoaded.compareAndSet(false, true)) {
                    System.loadLibrary("rustgram_core")
                }
                // Pin JNA callbacks to daemon threads with detach=false so shared Tokio workers
                // are not detached from ART behind rustgram-core JNI callbacks.
                try {
                    com.sun.jna.Native.setCallbackThreadInitializer(
                        uniffiCallbackInterfaceRustCoreEventCallback.onEventBatch,
                        com.sun.jna.CallbackThreadInitializer(true, false, "rustgram-event")
                    )
                } catch (t: Throwable) {
                    FileLog.e(t)
                }
                initRustCore()
                registerRustEventCallback(this)
                initialized.set(true)
                true
            } catch (t: Throwable) {
                nativeLoaded.set(false)
                FileLog.e(t)
                false
            }
        }
    }

    @JvmStatic
    fun isReady(): Boolean = initialized.get()

    @JvmStatic
    fun setScrolling(isScrolling: Boolean) {
        if (!initialized.get()) {
            return
        }
        try {
            setUiScrolling(isScrolling)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    override fun onEventBatch(events: List<RustCoreEvent>) {
        // FTS returns its own results directly. A hit count is not a Telegram
        // search guid, and ConnectionsManager owns tgnet connection changes.
        // Rust event numbers are independent of NotificationCenter's runtime ids.
        if (events.none { it.notificationId in 1003..1008 }) return
        AndroidUtilities.runOnUIThread {
            for (event in events) {
                if (event.account !in 0 until UserConfig.MAX_ACCOUNT_COUNT || event.notificationId !in 1003..1008) continue
                val center = NotificationCenter.getInstance(event.account)
                when (event.notificationId) {
                    1003 -> {
                        MessagesController.getInstance(event.account).triggerRustGetDifference()
                        center.postNotificationName(NotificationCenter.dialogsNeedReload)
                    }
                    1004 -> {
                        MessagesController.getInstance(event.account).triggerRustGetChannelDifference(event.arg0)
                    }
                    1005, 1006 -> {
                        // Chunk completion (1005) still precedes publication of the file.
                        val total = when {
                            event.notificationId == 1005 -> event.arg1
                            event.payload.size == Long.SIZE_BYTES -> ByteBuffer.wrap(event.payload).order(ByteOrder.LITTLE_ENDIAN).long
                            else -> continue
                        }
                        if (total <= 0L || event.arg1 !in 0L..total) continue
                        center.postNotificationName(
                            NotificationCenter.fileLoadProgressChanged,
                            event.arg0.toString(), event.arg1, total
                        )
                    }
                    1007 -> center.postNotificationName(
                        NotificationCenter.fileLoadFailed,
                        event.arg0.toString(),
                        0
                    )
                    1008 -> {
                        if (event.payload.isEmpty()) continue
                        val finalFile = File(String(event.payload, Charsets.UTF_8))
                        center.postNotificationName(NotificationCenter.fileLoaded, event.arg0.toString(), finalFile)
                    }
                }
            }
        }
    }

    // BEGIN ACCOUNT STORAGE IDENTITY
    private data class StorageSession(val identity: Long, val generation: ULong, val path: String)
    private val storagePaths = ConcurrentHashMap<Int, String>()
    private val storageSessions = ConcurrentHashMap<Int, StorageSession>()
    private val storageLocks = ConcurrentHashMap<Int, Any>()
    private val deletedVaultCache = LruCache<String, Boolean>(4096)
    private val storageWorkGeneration = ThreadLocal<Map<Int, Long>>()
    private data class PendingStorageOwner(val identity: Long, val token: Long, var generation: Long = 0L)
    private val pendingStorageOwners = ConcurrentHashMap<Int, PendingStorageOwner>()
    private val nextPendingStorageToken = java.util.concurrent.atomic.AtomicLong(-1L)

    private fun storageLock(account: Int): Any = storageLocks.computeIfAbsent(account) { Any() }

    private fun authenticatedIdentity(account: Int): Long {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) return 0L
        val config = UserConfig.getInstance(account)
        return if (config.isClientActivated()) config.getClientUserId().coerceAtLeast(0L) else 0L
    }

    // Caller holds this slot's lock across native calls and cache publication.
    private fun closeStorageSessionLocked(account: Int) {
        storageSessions.remove(account)
        pendingStorageOwners.remove(account)
        for (key in deletedVaultCache.snapshot().keys) {
            if (key.startsWith("$account:")) deletedVaultCache.remove(key)
        }
        if (initialized.get()) {
            try {
                closeAccountStorageChecked(account)
            } catch (t: Throwable) {
                FileLog.e(t)
            }
        }
    }

    private fun storageSessionLocked(account: Int, allowPendingOpen: Boolean = false): StorageSession? {
        val path = storagePaths[account] ?: return null
        val identity = authenticatedIdentity(account)
        val current = storageSessions[account]
        if (identity > 0L && current != null && current.identity == identity && current.path == path) return current
        if (current != null) closeStorageSessionLocked(account)
        if (identity <= 0L || !ensureInitialized()) return null
        // Reads/prewarm wait for the successful primary open to resolve the epoch.
        if (!allowPendingOpen && pendingStorageOwners[account]?.generation == 0L) return null
        val pending = pendingStorageOwners[account]?.takeIf { it.identity == identity }
            ?: PendingStorageOwner(identity, nextPendingStorageToken.getAndDecrement()).also { pendingStorageOwners[account] = it }
        return try {
            val generation = openAccountStorageForIdentity(account, path, identity)
            check(generation != 0uL)
            if (authenticatedIdentity(account) != identity) {
                closeStorageSessionLocked(account)
                null
            } else {
                val session = StorageSession(identity, generation, path)
                storageSessions[account] = session
                pending.generation = generation.toLong()
                session
            }
        } catch (t: Throwable) {
            closeStorageSessionLocked(account)
            FileLog.e(t)
            null
        }
    }

    private fun <T> withStorageSession(account: Int, expectedGeneration: Long? = null, discard: (T) -> Unit = {}, action: (StorageSession) -> T): T? {
        return synchronized(storageLock(account)) {
            // A delayed producer may not open a new generation on its own.
            val session = if (expectedGeneration != null) {
                val current = storageSessions[account]
                val generation = if (expectedGeneration < 0L) {
                    val pending = pendingStorageOwners[account]
                    if (pending == null || pending.token != expectedGeneration ||
                        pending.identity != authenticatedIdentity(account)) return@synchronized null
                    pending.generation
                } else expectedGeneration
                if (generation == 0L || current == null ||
                    current.generation.toLong() != generation) return@synchronized null
                if (current.identity != authenticatedIdentity(account) || current.path != storagePaths[account]) {
                    closeStorageSessionLocked(account)
                    return@synchronized null
                }
                current
            } else {
                storageSessionLocked(account) ?: return@synchronized null
            }
            try {
                val result = action(session)
                if (authenticatedIdentity(account) != session.identity) {
                    try {
                        discard(result)
                    } finally {
                        closeStorageSessionLocked(account)
                    }
                    null
                } else {
                    result
                }
            } catch (t: Throwable) {
                FileLog.e(t)
                null
            }
        }
    }

    @JvmStatic
    fun openStorage(account: Int, dbPath: String) {
        synchronized(storageLock(account)) {
            storagePaths[account] = dbPath
            storageSessionLocked(account, allowPendingOpen = true)
        }
    }

    /** Positive: open generation; negative: authenticated pending epoch; zero: no owner. */
    @JvmStatic
    fun captureStorageGeneration(account: Int): Long {
        storageWorkGeneration.get()?.get(account)?.let { return it }
        return synchronized(storageLock(account)) {
            val pending = pendingStorageOwners[account]
            if (pending != null && pending.generation == 0L && pending.identity > 0L &&
                pending.identity == authenticatedIdentity(account)) pending.token
            else withStorageSession(account) { it.generation.toLong() } ?: 0L
        }
    }

    /** Check the live owner, never the task's captured context, without opening storage. */
    @JvmStatic
    fun isStorageGenerationCurrent(account: Int, generation: Long): Boolean {
        if (generation == 0L || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) return false
        return synchronized(storageLock(account)) {
            val identity = authenticatedIdentity(account)
            if (identity <= 0L) return@synchronized false
            val current = storageSessions[account]
            val expectedGeneration = if (generation < 0L) {
                val pending = pendingStorageOwners[account]
                if (pending == null || pending.token != generation || pending.identity != identity) {
                    return@synchronized false
                }
                if (pending.generation == 0L) return@synchronized current == null
                pending.generation
            } else generation
            current != null && current.identity == identity && current.path == storagePaths[account] &&
                current.generation.toLong() == expectedGeneration
        }
    }

    /** Revoke old work, reserving a new authenticated epoch before queuing an open. */
    @JvmStatic
    fun beginStorageLifecycle(account: Int) {
        synchronized(storageLock(account)) {
            storagePaths.remove(account)
            closeStorageSessionLocked(account)
            val identity = authenticatedIdentity(account)
            if (identity > 0L) {
                pendingStorageOwners[account] = PendingStorageOwner(identity, nextPendingStorageToken.getAndDecrement())
            }
        }
    }

    /** Nested cleanup/open steps preserve only the still-pending epoch. */
    @JvmStatic
    fun prepareStorageOpen(account: Int) {
        synchronized(storageLock(account)) {
            val pending = pendingStorageOwners[account]
            if (pending == null || pending.generation != 0L || pending.identity != authenticatedIdentity(account)) {
                beginStorageLifecycle(account)
            }
        }
    }

    /** Carry the originating generation through a queue and nested sync helpers. */
    @JvmStatic
    fun bindStorageTask(account: Int, task: Runnable): Runnable {
        val generation = captureStorageGeneration(account)
        return Runnable { runStorageTask(account, generation, task) }
    }

    @JvmStatic
    fun runStorageTask(account: Int, generation: Long, task: Runnable) {
        callStorageTask(account, generation, java.util.concurrent.Callable { task.run() })
    }

    @JvmStatic
    fun <T> callStorageTask(account: Int, generation: Long, task: java.util.concurrent.Callable<T>): T {
        val previous = storageWorkGeneration.get()
        storageWorkGeneration.set((previous ?: emptyMap()) + (account to generation))
        try {
            return task.call()
        } finally {
            if (previous == null) storageWorkGeneration.remove() else storageWorkGeneration.set(previous)
        }
    }

    /** Revoke synchronously before logout clears UserConfig or queues DB cleanup. */
    @JvmStatic
    fun closeStorage(account: Int) {
        synchronized(storageLock(account)) {
            storagePaths.remove(account)
            closeStorageSessionLocked(account)
        }
    }
    // END ACCOUNT STORAGE IDENTITY

    // BEGIN CACHE IDENTITY WRITES
    // Java overloads without a generation remain link-compatible and decline
    // writes. Producers must capture a generation before their queue/callback.
    @JvmOverloads
    @JvmStatic
    fun cacheDialog(
        account: Int,
        dialogId: Long,
        date: Int,
        unreadCount: Int,
        topMessage: Int,
        rawTl: ByteArray,
        generation: Long = 0L
    ) {
        withStorageSession(account, generation) {
            putDialogCache(account, CachedDialog(dialogId, date, unreadCount, topMessage, rawTl))
        }
    }

    @JvmOverloads
    @JvmStatic
    fun cacheDialogsBatch(account: Int, dialogs: List<CachedDialog>, generation: Long = 0L) {
        if (dialogs.isEmpty()) return
        withStorageSession(account, generation) {
            putDialogsCache(account, dialogs)
        }
    }
    // END CACHE IDENTITY WRITES

    @JvmStatic
    fun recommendFilePolicy(account: Int, totalBytes: Long, isStream: Boolean, isPremium: Boolean, forceSmall: Boolean): FileChunkPolicy? {
        if (!initialized.get()) {
            return null
        }
        return try {
            fileRecommendPolicy(account, totalBytes.coerceAtLeast(0L).toULong(), isStream, isPremium, forceSmall)
        } catch (_: Throwable) {
            null
        }
    }

    // BEGIN CACHE IDENTITY ACCESS
    @JvmStatic
    fun getDialogsFromCache(account: Int, limit: Int, offset: Int): List<CachedDialog> {
        return withStorageSession(account) {
            getDialogsCache(account, limit.toUInt(), offset.toUInt())
        } ?: emptyList()
    }

    @JvmOverloads
    @JvmStatic
    fun cacheMessages(account: Int, messages: List<CachedMessage>, generation: Long = 0L) {
        if (messages.isEmpty()) return
        withStorageSession(account, generation) {
            putMessagesCache(account, messages)
        }
    }

    @JvmStatic
    fun getMessagesFromCache(account: Int, dialogId: Long, limit: Int, maxId: Int): List<CachedMessage> {
        return withStorageSession(account) {
            getMessagesCache(account, dialogId, limit.toUInt(), maxId)
        } ?: emptyList()
    }

    @JvmOverloads
    @JvmStatic
    fun cacheUser(account: Int, userId: Long, rawTl: ByteArray, generation: Long = 0L) {
        withStorageSession(account, generation) {
            putUserCache(account, CachedEntity(userId, rawTl))
        }
    }

    @JvmStatic
    fun getUserFromCache(account: Int, userId: Long): ByteArray? {
        return withStorageSession(account) {
            getUserCache(account, userId)
        }
    }

    @JvmOverloads
    @JvmStatic
    fun cacheChat(account: Int, chatId: Long, rawTl: ByteArray, generation: Long = 0L) {
        withStorageSession(account, generation) {
            putChatCache(account, CachedEntity(chatId, rawTl))
        }
    }

    @JvmStatic
    fun getChatFromCache(account: Int, chatId: Long): ByteArray? {
        return withStorageSession(account) {
            getChatCache(account, chatId)
        }
    }

    @JvmOverloads
    @JvmStatic
    fun deleteMessageFromCache(account: Int, dialogId: Long, messageId: Int, generation: Long = 0L) {
        withStorageSession(account, generation) {
            deleteMessageCache(account, dialogId, messageId)
        }
    }

    @JvmOverloads
    @JvmStatic
    fun indexMessageFts(account: Int, dialogId: Long, messageId: Int, date: Int, text: String, generation: Long = 0L) {
        if (text.isEmpty()) return
        withStorageSession(account, generation) {
            me.s0nd3r.rustgram.core.indexMessageFts(account, dialogId, messageId, date, text)
        }
    }

    @JvmStatic
    fun searchFts(account: Int, dialogId: Long?, query: String, limit: Int): List<FtsSearchHit> {
        if (query.isBlank()) return emptyList()
        return withStorageSession(account) {
            searchMessagesFts(account, dialogId, query, limit.toUInt())
        } ?: emptyList()
    }
    // END CACHE IDENTITY ACCESS

    @JvmStatic
    fun notifyNetworkChanged(account: Int, hasNetwork: Boolean) {
        if (!initialized.get()) {
            return
        }
        try {
            onNetworkChanged(account, hasNetwork)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun aesIge(data: ByteArray, key: ByteArray, iv: ByteArray, encrypt: Boolean): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            mtprotoAesIge(data, key, iv, encrypt)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun syncUpdateState(account: Int, pts: Int, qts: Int, seq: Int, date: Int) {
        if (!initialized.get()) {
            return
        }
        try {
            setUpdateState(account, pts, qts, seq, date)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun syncChannelPts(account: Int, channelId: Long, pts: Int) {
        if (!initialized.get()) {
            return
        }
        try {
            setChannelPts(account, channelId, pts)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun checkUpdateGap(
        account: Int,
        channelId: Long,
        pts: Int,
        ptsCount: Int,
        qts: Int,
        seq: Int,
        date: Int
    ): GapResolutionStatus {
        if (!initialized.get()) {
            return GapResolutionStatus.APPLY_IMMEDIATELY
        }
        return try {
            val res = processUpdateEnvelope(
                account,
                UpdateEnvelope(channelId, pts, ptsCount, qts, seq, date, ByteArray(0))
            )
            res.status
        } catch (t: Throwable) {
            FileLog.e(t)
            GapResolutionStatus.APPLY_IMMEDIATELY
        }
    }

    @JvmStatic
    fun planChunks(account: Int, totalBytes: Long, isStream: Boolean): List<ChunkPlanItem> {
        if (!initialized.get() || totalBytes <= 0L) {
            return emptyList()
        }
        return try {
            planFileChunks(account, totalBytes.toULong(), isStream)
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun writeChunkResume(
        account: Int,
        fileId: Long,
        partPath: String,
        totalBytes: Long,
        chunkIndex: Int,
        offset: Long,
        data: ByteArray
    ): FileTransferProgress? {
        if (!initialized.get()) {
            return null
        }
        return try {
            writeFileChunkResume(
                account,
                fileId,
                partPath,
                totalBytes.toULong(),
                chunkIndex.toUInt(),
                offset.toULong(),
                data
            )
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun finalizeDownload(account: Int, fileId: Long, finalPath: String) {
        if (!initialized.get()) {
            return
        }
        try {
            finalizeFileDownload(account, fileId, finalPath)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun inflateWidget(payload: ByteArray): String? = try {
        String(inflateWidgetBytes(payload), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    @JvmStatic
    fun decompressTgs(path: String): String? {
        if (!ensureInitialized()) {
            return null
        }
        return try {
            val raw = decompressTgsStickerFile(path)
            String(raw, Charsets.UTF_8)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun decodeStrippedThumbBytes(stripped: ByteArray): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            decodeStrippedThumb(stripped)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun sha256(data: ByteArray): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            cryptoSha256(data)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun sha512(data: ByteArray): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            cryptoSha512(data)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun pbkdf2Sha512(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            cryptoPbkdf2Sha512(password, salt, iterations.toUInt())
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun aesCbc(data: ByteArray, key: ByteArray, iv: ByteArray, encrypt: Boolean): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            cryptoAesCbc(data, key, iv, encrypt)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun aesCtr(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            cryptoAesCtr(data, key, iv)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun mixStereoPcm16ToMono(
        stereoPcm: ByteArray,
        sampleRate: Float,
        gainA: Float,
        gainB: Float,
        energyA: Float,
        energyB: Float
    ): StereoMixResult? {
        if (!initialized.get()) {
            return null
        }
        return try {
            dspMixStereoToMono(stereoPcm, sampleRate, gainA, gainB, energyA, energyB)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun analyzePcmBeat(pcm: ByteArray, isFloat: Boolean, prevEma: Float): PcmBeatResult? {
        if (!initialized.get()) {
            return null
        }
        return try {
            dspAnalyzePcmBeat(pcm, isFloat, prevEma)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun themePresets(): List<RustThemePreset> {
        if (!ensureInitialized()) {
            return emptyList()
        }
        return try {
            themeListPresets()
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun themePreset(id: String): RustThemePreset? {
        if (!ensureInitialized()) {
            return null
        }
        return try {
            themeGetPreset(id)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun compileStyleSheet(
        styleId: Int,
        dark: Boolean,
        presetId: String,
        customAccentArgb: Int = 0
    ): RustThemeStyleSheet? {
        if (!ensureInitialized()) {
            return null
        }
        return try {
            themeCompileStyleSheet(styleId.toUByte(), dark, presetId, customAccentArgb.toUInt())
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    private fun bitmapToRgba(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val rgba = ByteArray(pixels.size * 4)
        for (i in pixels.indices) {
            val p = pixels[i]
            val o = i * 4
            rgba[o] = ((p ushr 16) and 0xFF).toByte()
            rgba[o + 1] = ((p ushr 8) and 0xFF).toByte()
            rgba[o + 2] = (p and 0xFF).toByte()
            rgba[o + 3] = ((p ushr 24) and 0xFF).toByte()
        }
        return rgba
    }

    private fun rgbaToBitmap(rgba: ByteArray, w: Int, h: Int, config: Bitmap.Config): Bitmap {
        val pixels = IntArray(w * h)
        for (i in pixels.indices) {
            val o = i * 4
            val r = rgba[o].toInt() and 0xFF
            val g = rgba[o + 1].toInt() and 0xFF
            val b = rgba[o + 2].toInt() and 0xFF
            val a = rgba[o + 3].toInt() and 0xFF
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val out = Bitmap.createBitmap(w, h, config)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    @JvmStatic
    fun stackBlurBitmap(bitmap: Bitmap?, radius: Int): Boolean {
        if (bitmap == null || !initialized.get() || bitmap.config != Bitmap.Config.ARGB_8888) {
            return false
        }
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) {
            return false
        }
        try {
            if (RustNativeBridge.nativeStackBlurBitmap(bitmap, radius.coerceAtLeast(1))) {
                return true
            }
        } catch (_: Throwable) {
        }
        if (w * h > 512 * 512) {
            return false
        }
        return try {
            val rgba = bitmapToRgba(bitmap)
            val blurred = fxStackBlurRgba(rgba, w.toUInt(), h.toUInt(), radius.coerceAtLeast(1).toUInt())
            val pixels = IntArray(w * h)
            for (i in pixels.indices) {
                val o = i * 4
                val r = blurred[o].toInt() and 0xFF
                val g = blurred[o + 1].toInt() and 0xFF
                val b = blurred[o + 2].toInt() and 0xFF
                val a = blurred[o + 3].toInt() and 0xFF
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    @JvmStatic
    fun extractBitmapPalette(bitmap: Bitmap?): RustImagePalette? {
        if (bitmap == null || !initialized.get()) {
            return null
        }
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) {
            return null
        }
        return try {
            val scaled = if (w > 64 || h > 64) Bitmap.createScaledBitmap(bitmap, 48, 48, true) else bitmap
            val sw = scaled.width
            val sh = scaled.height
            val rgba = bitmapToRgba(scaled)
            fxExtractPalette(rgba, sw.toUInt(), sh.toUInt())
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun scanEntities(text: String): List<RustTextEntity> {
        if (!initialized.get() || text.isEmpty()) {
            return emptyList()
        }
        return try {
            textScanEntities(text)
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun normalizeQuery(query: String): String {
        if (!initialized.get()) {
            return query.trim().lowercase()
        }
        return try {
            textNormalizeQuery(query)
        } catch (t: Throwable) {
            query.trim().lowercase()
        }
    }

    @JvmStatic
    fun crc32(data: ByteArray): Long {
        if (!initialized.get()) {
            return 0L
        }
        return try {
            cryptoCrc32(data).toLong()
        } catch (t: Throwable) {
            0L
        }
    }

    @JvmStatic
    fun modpow(base: ByteArray, exp: ByteArray, modulus: ByteArray): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            cryptoModpow(base, exp, modulus)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    // BEGIN STORAGE FLUSH
    @JvmStatic
    fun flushStorage(account: Int) {
        flushStorageChecked(account)
    }

    /** Auxiliary cache persistence barrier; false includes any preceding writer failure. */
    @JvmStatic
    fun flushStorageChecked(account: Int): Boolean = withStorageSession(account) {
        flushAccountStorage(account)
        true
    } ?: false
    // END STORAGE FLUSH

    @JvmStatic
    fun getCachedStats(account: Int): StorageStats? {
        return withStorageSession(account) {
            getStorageStats(account)
        }
    }

    @JvmStatic
    fun probeDcLatencies(endpoints: List<String>, timeoutMs: Long): List<RustDcLatency> {
        if (!ensureInitialized()) {
            return emptyList()
        }
        return try {
            netProbeDcLatencies(endpoints, timeoutMs.toULong())
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun downloadFileVerified(url: String, destPath: String, expectedSha256Hex: String): Boolean {
        if (!ensureInitialized()) {
            return false
        }
        return try {
            val res = netDownloadFileVerified(url, destPath, expectedSha256Hex)
            res.bytesWritten > 0uL
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    data class UrlAuditResult(
        @JvmField val cleanUrl: String,
        @JvmField val strippedParams: Int,
        @JvmField val suspicious: Boolean,
        @JvmField val reason: String
    )

    @JvmStatic
    fun inspectUrlSafe(url: String): UrlAuditResult? {
        val audit = inspectUrl(url) ?: return null
        return UrlAuditResult(
            cleanUrl = audit.cleanUrl,
            strippedParams = audit.strippedParams.toInt(),
            suspicious = audit.suspicious,
            reason = audit.reason
        )
    }

    @JvmStatic
    fun inspectUrl(url: String): RustUrlAudit? {
        if (!ensureInitialized()) {
            return null
        }
        return try {
            netSanitizeAndInspectUrl(url)
        } catch (_: Throwable) {
            null
        }
    }

    // BEGIN VAULT IDENTITY
    // An account slot alone cannot authenticate content delivered by a late callback.
    // Retain these signatures for binary compatibility and fail closed until callers
    // pass a generation captured when their work was accepted.
    @Deprecated("Capture the storage generation before queueing and pass it to the overload")
    @JvmStatic
    fun recordDeletedMessage(
        account: Int,
        dialogId: Long,
        msgId: Int,
        senderId: Long,
        msgDate: Int,
        text: String,
        mediaKind: String
    ) {
        // No identity/generation was supplied. Preserve existing retained data.
    }

    @JvmStatic
    fun recordDeletedMessage(account: Int, generation: Long, dialogId: Long, msgId: Int, senderId: Long, msgDate: Int, text: String, mediaKind: String) {
        withStorageSession(account, generation) { session ->
            vaultRecordDeletedForGeneration(account, session.generation, dialogId, msgId, senderId, msgDate.toLong(), text, mediaKind)
            deletedVaultCache.put("$account:${session.generation}:$dialogId:$msgId", true)
        }
    }

    @JvmStatic
    fun isMessageDeletedInVault(account: Int, dialogId: Long, msgId: Int): Boolean {
        return withStorageSession(account) { session ->
            val key = "$account:${session.generation}:$dialogId:$msgId"
            deletedVaultCache.get(key)?.let { return@withStorageSession it }
            val deleted = vaultIsMessageDeletedForGeneration(account, session.generation, dialogId, msgId)
            deletedVaultCache.put(key, deleted)
            deleted
        } ?: false
    }

    @Deprecated("Capture the storage generation before queueing and pass it to the overload")
    @JvmStatic
    fun recordMessageEdit(account: Int, dialogId: Long, msgId: Int, oldText: String, newText: String) {
        // No identity/generation was supplied.
    }

    @JvmStatic
    fun recordMessageEdit(account: Int, generation: Long, dialogId: Long, msgId: Int, oldText: String, newText: String) {
        withStorageSession(account, generation) { session ->
            vaultRecordEditForGeneration(account, session.generation, dialogId, msgId, oldText, newText)
        }
    }

    @JvmStatic
    fun getDeletedMessages(account: Int, dialogId: Long, limit: Int): List<RustDeletedMessage> {
        return withStorageSession(account) { session ->
            vaultGetDeletedForGeneration(account, session.generation, dialogId, limit.coerceIn(1, 500).toUInt())
        } ?: emptyList()
    }

    @JvmStatic
    fun getMessageEdits(account: Int, dialogId: Long, msgId: Int): List<RustMessageEdit> {
        return withStorageSession(account) { session ->
            vaultGetEditsForGeneration(account, session.generation, dialogId, msgId)
        } ?: emptyList()
    }

    @JvmStatic
    fun getVaultStats(account: Int): RustVaultStats? {
        return withStorageSession(account) { session -> vaultStatsForGeneration(account, session.generation) }
    }
    // END VAULT IDENTITY

    @JvmStatic
    fun enhanceVoicePcm(pcm: ByteArray, profile: Int): ByteArray {
        if (!initialized.get() || profile <= 0 || pcm.isEmpty()) {
            return pcm
        }
        return try {
            dspEnhanceVoice(pcm, profile.toUByte())
        } catch (_: Throwable) {
            pcm
        }
    }

    @JvmStatic
    fun motionBlurBitmap(source: Bitmap, vx: Float, vy: Float, intensity: Float): Bitmap {
        if (!initialized.get() || intensity <= 0.01f) {
            return source
        }
        return try {
            val w = source.width
            val h = source.height
            if (w <= 0 || h <= 0) return source
            val rgba = bitmapToRgba(source)
            val blurred = fxMotionBlurRgba(rgba, w.toUInt(), h.toUInt(), vx, vy, intensity)
            rgbaToBitmap(blurred, w, h, source.config ?: Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            source
        }
    }

    // BEGIN COLD START IDENTITY
    @JvmStatic
    fun prewarmColdStart(filesDir: String, account: Int) {
        if (filesDir.isEmpty()) return
        val base = if (account == 0) java.io.File(filesDir) else java.io.File(filesDir, "account$account")
        synchronized(storageLock(account)) {
            storagePaths.putIfAbsent(account, java.io.File(base, "rust_cache.db").absolutePath)
        }
        val generation = captureStorageGeneration(account)
        if (generation == 0L) return
        org.telegram.messenger.Utilities.globalQueue.postRunnable {
            withStorageSession(account, generation) { getDialogsCache(account, 30u, 0u) }
        }
    }

    @JvmStatic
    fun getPrewarmedDialogs(account: Int): List<CachedDialog> {
        // The process-wide legacy snapshot is keyed only by slot. Read the
        // authenticated cache instead of adopting an unbound prewarm result.
        return getDialogsFromCache(account, 30, 0)
    }
    // END COLD START IDENTITY

    @JvmStatic
    fun getColdStartWarmupMs(): Long {
        if (!initialized.get()) {
            return 0L
        }
        return try {
            coldStartWarmupMs().toLong()
        } catch (_: Throwable) {
            0L
        }
    }

    @JvmStatic
    fun encodeVoiceWaveform(pcm: ByteArray): ByteArray? {
        if (!initialized.get() || pcm.isEmpty()) {
            return null
        }
        return try {
            val out = RustNativeBridge.nativeEncodeWaveform(pcm)
            if (out.isNotEmpty()) out else dspEncodeWaveform(pcm)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    external fun nativeCacheUserBuffer(account: Int, userId: Long, nbAddress: Long, statusExpires: Int)

    @JvmStatic
    external fun nativeUpdateUserStatus(account: Int, userId: Long, statusExpires: Int)

    @JvmStatic
    external fun nativeGetCachedUserBuffer(account: Int, userId: Long, outStatus: IntArray): Long

    @JvmStatic
    external fun nativeCacheChatBuffer(account: Int, chatId: Long, nbAddress: Long)

    @JvmStatic
    external fun nativeGetCachedChatBuffer(account: Int, chatId: Long): Long

    @JvmStatic
    external fun nativeValidateUpdateState(
        account: Int,
        channelId: Long,
        updateType: Int,
        seqVal: Int,
        ptsVal: Int,
        ptsCount: Int,
        updateCount: Int
    ): Int

    @JvmStatic
    external fun nativeSortDialogsBuffer(buffer: ByteBuffer, count: Int, mode: Int): Boolean

    @JvmStatic
    external fun nativeIndexPeerUsernames(account: Int, peerId: Long, usernamesCsv: String)

    @JvmStatic
    external fun nativeResolveUsernamePeerId(account: Int, username: String): Long

    // BEGIN DIRECT CACHE IDENTITY
    @JvmOverloads
    @JvmStatic
    fun cacheUserBuffer(account: Int, userId: Long, nbAddress: Long, statusExpires: Int, generation: Long = 0L) {
        if (nbAddress == 0L) return
        withStorageSession(account, generation) {
            nativeCacheUserBuffer(account, userId, nbAddress, statusExpires)
        }
    }

    @JvmOverloads
    @JvmStatic
    fun updateUserStatusL1(account: Int, userId: Long, statusExpires: Int, generation: Long = 0L) {
        withStorageSession(account, generation) {
            nativeUpdateUserStatus(account, userId, statusExpires)
        }
    }

    @JvmStatic
    fun getCachedUserBuffer(account: Int, userId: Long, outStatus: IntArray): Long {
        val address = withStorageSession(account, discard = { address: Long ->
            if (address != 0L) org.telegram.tgnet.NativeByteBuffer.wrap(address).reuse()
        }) {
            nativeGetCachedUserBuffer(account, userId, outStatus)
        } ?: 0L
        if (address == 0L && outStatus.isNotEmpty()) outStatus[0] = 0
        return address
    }

    @JvmOverloads
    @JvmStatic
    fun cacheChatBuffer(account: Int, chatId: Long, nbAddress: Long, generation: Long = 0L) {
        if (nbAddress == 0L) return
        withStorageSession(account, generation) {
            nativeCacheChatBuffer(account, chatId, nbAddress)
        }
    }

    @JvmStatic
    fun getCachedChatBuffer(account: Int, chatId: Long): Long {
        return withStorageSession(account, discard = { address: Long ->
            if (address != 0L) org.telegram.tgnet.NativeByteBuffer.wrap(address).reuse()
        }) {
            nativeGetCachedChatBuffer(account, chatId)
        } ?: 0L
    }
    // END DIRECT CACHE IDENTITY

    @JvmStatic
    fun validateUpdateState(
        account: Int,
        channelId: Long,
        updateType: Int,
        seqVal: Int,
        ptsVal: Int,
        ptsCount: Int,
        updateCount: Int
    ): Int {
        if (!initialized.get()) {
            return -1
        }
        return try {
            nativeValidateUpdateState(account, channelId, updateType, seqVal, ptsVal, ptsCount, updateCount)
        } catch (_: Throwable) {
            -1
        }
    }

    @JvmStatic
    fun acquireDialogSortBuffer(requiredBytes: Int): ByteBuffer {
        var buf = dialogSortBufferTL.get()
        if (buf == null || buf.capacity() < requiredBytes) {
            val newCap = Integer.highestOneBit(requiredBytes.coerceAtLeast(24 * 64) - 1) shl 1
            buf = ByteBuffer.allocateDirect(newCap.coerceAtLeast(requiredBytes)).order(ByteOrder.LITTLE_ENDIAN)
            dialogSortBufferTL.set(buf)
        }
        buf.clear()
        return buf
    }

    @JvmStatic
    fun sortDialogsBuffer(buffer: ByteBuffer, count: Int, mode: Int): Boolean {
        if (!initialized.get() || count <= 1) {
            return false
        }
        return try {
            nativeSortDialogsBuffer(buffer, count, mode)
        } catch (_: Throwable) {
            false
        }
    }
}
