package me.s0nd3r.rustgram.core

import android.graphics.Bitmap
import android.util.LruCache
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.tgnet.ConnectionsManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object RustEventDispatcher : RustCoreEventCallback {

    private val initialized = AtomicBoolean(false)
    private val nativeLoaded = AtomicBoolean(false)
    private val storagePaths = ConcurrentHashMap<Int, String>()
    private val deletedVaultCache = LruCache<String, Boolean>(4096)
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
        if (events.isEmpty()) {
            return
        }
        AndroidUtilities.runOnUIThread {
            for (event in events) {
                val center = NotificationCenter.getInstance(event.account)
                when (event.notificationId) {
                    1001 -> center.postNotificationName(
                        NotificationCenter.chatSearchResultsAvailable,
                        event.arg0.toInt(),
                        event.arg1.toInt()
                    )
                    1002 -> {
                        val state = when (event.arg0.toInt()) {
                            2 -> ConnectionsManager.ConnectionStateWaitingForNetwork
                            3 -> ConnectionsManager.ConnectionStateConnected
                            else -> ConnectionsManager.ConnectionStateConnecting
                        }
                        center.postNotificationName(NotificationCenter.didUpdateConnectionState, state)
                    }
                    1003 -> {
                        MessagesController.getInstance(event.account).triggerRustGetDifference()
                        center.postNotificationName(NotificationCenter.dialogsNeedReload)
                    }
                    1004 -> {
                        MessagesController.getInstance(event.account).triggerRustGetChannelDifference(event.arg0)
                    }
                    1005 -> center.postNotificationName(
                        NotificationCenter.fileLoaded,
                        event.arg0.toString(),
                        event.arg1
                    )
                    1006 -> center.postNotificationName(
                        NotificationCenter.fileLoadProgressChanged,
                        event.arg0.toString(),
                        event.arg1
                    )
                    else -> if (event.notificationId > 0) {
                        center.postNotificationName(event.notificationId, event.arg0, event.arg1, event.payload)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun openStorage(account: Int, dbPath: String) {
        storagePaths[account] = dbPath
        if (!ensureInitialized()) {
            return
        }
        try {
            openAccountStorage(account, dbPath)
            val vaultPath = dbPath.removeSuffix(".db") + "_vault.db"
            vaultOpen(account, vaultPath)
            RustPluginController.ensureInitialized()
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun cacheDialog(
        account: Int,
        dialogId: Long,
        date: Int,
        unreadCount: Int,
        topMessage: Int,
        rawTl: ByteArray
    ) {
        if (!initialized.get()) {
            return
        }
        try {
            putDialogCache(account, CachedDialog(dialogId, date, unreadCount, topMessage, rawTl))
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun cacheDialogsBatch(account: Int, dialogs: List<CachedDialog>) {
        if (!initialized.get() || dialogs.isEmpty()) {
            return
        }
        try {
            putDialogsCache(account, dialogs)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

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

    @JvmStatic
    fun getDialogsFromCache(account: Int, limit: Int, offset: Int): List<CachedDialog> {
        if (!initialized.get()) {
            return emptyList()
        }
        return try {
            getDialogsCache(account, limit.toUInt(), offset.toUInt())
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun cacheMessages(account: Int, messages: List<CachedMessage>) {
        if (!initialized.get() || messages.isEmpty()) {
            return
        }
        try {
            putMessagesCache(account, messages)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun getMessagesFromCache(account: Int, dialogId: Long, limit: Int, maxId: Int): List<CachedMessage> {
        if (!initialized.get()) {
            return emptyList()
        }
        return try {
            getMessagesCache(account, dialogId, limit.toUInt(), maxId)
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun cacheUser(account: Int, userId: Long, rawTl: ByteArray) {
        if (!initialized.get()) {
            return
        }
        try {
            putUserCache(account, CachedEntity(userId, rawTl))
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun getUserFromCache(account: Int, userId: Long): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            getUserCache(account, userId)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun cacheChat(account: Int, chatId: Long, rawTl: ByteArray) {
        if (!initialized.get()) {
            return
        }
        try {
            putChatCache(account, CachedEntity(chatId, rawTl))
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun getChatFromCache(account: Int, chatId: Long): ByteArray? {
        if (!initialized.get()) {
            return null
        }
        return try {
            getChatCache(account, chatId)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun deleteMessageFromCache(account: Int, dialogId: Long, messageId: Int) {
        if (!initialized.get()) {
            return
        }
        try {
            deleteMessageCache(account, dialogId, messageId)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun indexMessageFts(account: Int, dialogId: Long, messageId: Int, date: Int, text: String) {
        if (!initialized.get()) {
            return
        }
        try {
            me.s0nd3r.rustgram.core.indexMessageFts(account, dialogId, messageId, date, text)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun indexMessageFtsBatch(account: Int, messages: List<FtsMessageText>) {
        if (!initialized.get() || messages.isEmpty()) {
            return
        }
        try {
            me.s0nd3r.rustgram.core.indexMessagesFts(account, messages)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun searchFts(account: Int, dialogId: Long?, query: String, limit: Int): List<FtsSearchHit> {
        if (!initialized.get() || query.isBlank()) {
            return emptyList()
        }
        return try {
            searchMessagesFts(account, dialogId, query, limit.toUInt())
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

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

    @JvmStatic
    fun flushStorage(account: Int) {
        if (!initialized.get()) {
            return
        }
        try {
            closeAccountStorage(account)
            val path = storagePaths[account]
            if (path != null) {
                openAccountStorage(account, path)
            }
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun getCachedStats(account: Int): StorageStats? {
        if (!initialized.get()) {
            return null
        }
        return try {
            getStorageStats(account)
        } catch (t: Throwable) {
            null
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
        if (!ensureInitialized()) {
            return
        }
        try {
            val path = storagePaths[account]
            if (path != null) {
                vaultRecordDeleted(account, dialogId, msgId, senderId, msgDate.toLong(), text, mediaKind)
                deletedVaultCache.put("$account:$dialogId:$msgId", true)
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun isMessageDeletedInVault(account: Int, dialogId: Long, msgId: Int): Boolean {
        if (!initialized.get() || !storagePaths.containsKey(account)) {
            return false
        }
        val key = "$account:$dialogId:$msgId"
        deletedVaultCache.get(key)?.let { return it }
        return try {
            val deleted = vaultIsMessageDeleted(account, dialogId, msgId)
            deletedVaultCache.put(key, deleted)
            deleted
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun recordMessageEdit(account: Int, dialogId: Long, msgId: Int, oldText: String, newText: String) {
        if (!ensureInitialized()) {
            return
        }
        try {
            vaultRecordEdit(account, dialogId, msgId, oldText, newText)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getDeletedMessages(account: Int, dialogId: Long, limit: Int): List<RustDeletedMessage> {
        if (!ensureInitialized()) {
            return emptyList()
        }
        return try {
            vaultGetDeleted(account, dialogId, limit.toUInt())
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @JvmStatic
    fun getMessageEdits(account: Int, dialogId: Long, msgId: Int): List<RustMessageEdit> {
        if (!ensureInitialized()) {
            return emptyList()
        }
        return try {
            vaultGetEdits(account, dialogId, msgId)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @JvmStatic
    fun getVaultStats(account: Int): RustVaultStats? {
        if (!ensureInitialized()) {
            return null
        }
        return try {
            vaultStats(account)
        } catch (_: Throwable) {
            null
        }
    }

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

    @JvmStatic
    fun prewarmColdStart(filesDir: String, account: Int) {
        if (!ensureInitialized() || filesDir.isEmpty()) {
            return
        }
        try {
            coldStartPrewarm(filesDir, account)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getPrewarmedDialogs(account: Int): List<CachedDialog> {
        if (!initialized.get()) {
            return emptyList()
        }
        return try {
            coldStartGetDialogs(account)
        } catch (_: Throwable) {
            emptyList()
        }
    }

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

    @JvmStatic
    fun cacheUserBuffer(account: Int, userId: Long, nbAddress: Long, statusExpires: Int) {
        if (!initialized.get() || nbAddress == 0L) {
            return
        }
        try {
            nativeCacheUserBuffer(account, userId, nbAddress, statusExpires)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun updateUserStatusL1(account: Int, userId: Long, statusExpires: Int) {
        if (!initialized.get()) {
            return
        }
        try {
            nativeUpdateUserStatus(account, userId, statusExpires)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getCachedUserBuffer(account: Int, userId: Long, outStatus: IntArray): Long {
        if (!initialized.get()) {
            return 0L
        }
        return try {
            nativeGetCachedUserBuffer(account, userId, outStatus)
        } catch (_: Throwable) {
            0L
        }
    }

    @JvmStatic
    fun cacheChatBuffer(account: Int, chatId: Long, nbAddress: Long) {
        if (!initialized.get() || nbAddress == 0L) {
            return
        }
        try {
            nativeCacheChatBuffer(account, chatId, nbAddress)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getCachedChatBuffer(account: Int, chatId: Long): Long {
        if (!initialized.get()) {
            return 0L
        }
        return try {
            nativeGetCachedChatBuffer(account, chatId)
        } catch (_: Throwable) {
            0L
        }
    }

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
