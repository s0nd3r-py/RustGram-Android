package org.rustgram.core

import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.tgnet.ConnectionsManager
import java.util.concurrent.atomic.AtomicBoolean

object RustEventDispatcher : RustCoreEventCallback {

    private val initialized = AtomicBoolean(false)
    private val nativeLoaded = AtomicBoolean(false)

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
        if (!ensureInitialized()) {
            return
        }
        try {
            openAccountStorage(account, dbPath)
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
        if (!initialized.get() || text.isEmpty()) {
            return
        }
        try {
            org.rustgram.core.indexMessageFts(account, dialogId, messageId, date, text)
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
}
