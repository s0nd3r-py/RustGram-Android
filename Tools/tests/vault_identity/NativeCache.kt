package me.s0nd3r.rustgram.core

import java.util.concurrent.atomic.AtomicLong
import org.telegram.tgnet.BufferPool

data class CachedDialog(val dialogId: Long, val date: Int, val unreadCount: Int, val topMessage: Int, val rawTl: ByteArray)
data class CachedMessage(val dialogId: Long, val messageId: Int, val date: Int, val flags: Int, val text: String, val rawTl: ByteArray)
data class CachedEntity(val id: Long, val rawTl: ByteArray)
data class FtsSearchHit(val dialogId: Long, val messageId: Int, val date: Int, val snippet: String)

object NativeCache { val reads = AtomicLong() }

fun putDialogCache(account: Int, dialog: CachedDialog) { NativeVault.currentData(account).dialogs[dialog.dialogId] = dialog }
fun putDialogsCache(account: Int, dialogs: List<CachedDialog>) { dialogs.forEach { putDialogCache(account, it) } }
fun getDialogsCache(account: Int, limit: UInt, offset: UInt): List<CachedDialog> {
    NativeCache.reads.incrementAndGet()
    val result = NativeVault.currentData(account).dialogs.values.sortedByDescending { it.date }.drop(offset.toInt()).take(limit.toInt())
    NativeVault.pauseRead()
    return result
}
fun putMessagesCache(account: Int, messages: List<CachedMessage>) {
    messages.forEach { NativeVault.currentData(account).messages[it.dialogId to it.messageId] = it }
}
fun getMessagesCache(account: Int, dialogId: Long, limit: UInt, maxId: Int): List<CachedMessage> =
    NativeVault.currentData(account).messages.values.filter { it.dialogId == dialogId && (maxId <= 0 || it.messageId < maxId) }.take(limit.toInt())
fun putUserCache(account: Int, user: CachedEntity) {
    val session = NativeVault.currentSession(account)
    session.data.users[user.id] = user.rawTl.copyOf()
    session.usersL1[user.id] = user.rawTl.copyOf()
}
fun getUserCache(account: Int, userId: Long): ByteArray? {
    val session = NativeVault.currentSession(account)
    val bytes = session.data.users[userId]?.copyOf() ?: return null
    session.usersL1[userId] = bytes
    return bytes
}
fun putChatCache(account: Int, chat: CachedEntity) {
    val session = NativeVault.currentSession(account)
    session.data.chats[chat.id] = chat.rawTl.copyOf()
    session.chatsL1[chat.id] = chat.rawTl.copyOf()
}
fun getChatCache(account: Int, chatId: Long): ByteArray? {
    val session = NativeVault.currentSession(account)
    val bytes = session.data.chats[chatId]?.copyOf() ?: return null
    session.chatsL1[chatId] = bytes
    return bytes
}
fun deleteMessageCache(account: Int, dialogId: Long, messageId: Int) { NativeVault.currentData(account).messages.remove(dialogId to messageId) }
fun indexMessageFts(account: Int, dialogId: Long, messageId: Int, date: Int, text: String) {
    putMessagesCache(account, listOf(CachedMessage(dialogId, messageId, date, 0, text, byteArrayOf())))
}
fun searchMessagesFts(account: Int, dialogId: Long?, query: String, limit: UInt): List<FtsSearchHit> =
    NativeVault.currentData(account).messages.values.filter { (dialogId == null || it.dialogId == dialogId) && query in it.text }
        .take(limit.toInt()).map { FtsSearchHit(it.dialogId, it.messageId, it.date, it.text) }

fun nativeCacheUserBuffer(account: Int, userId: Long, address: Long, statusExpires: Int) {
    putUserCache(account, CachedEntity(userId, checkNotNull(BufferPool.live[address])))
    nativeUpdateUserStatus(account, userId, statusExpires)
}
fun nativeUpdateUserStatus(account: Int, userId: Long, statusExpires: Int) { NativeVault.currentSession(account).statusesL1[userId] = statusExpires }
fun nativeGetCachedUserBuffer(account: Int, userId: Long, outStatus: IntArray): Long {
    val session = NativeVault.currentSession(account)
    val bytes = session.usersL1[userId] ?: return 0
    if (outStatus.isNotEmpty()) outStatus[0] = session.statusesL1[userId] ?: 0
    val address = BufferPool.allocate(bytes)
    NativeVault.pauseRead()
    return address
}
fun nativeCacheChatBuffer(account: Int, chatId: Long, address: Long) {
    putChatCache(account, CachedEntity(chatId, checkNotNull(BufferPool.live[address])))
}
fun nativeGetCachedChatBuffer(account: Int, chatId: Long): Long {
    val bytes = NativeVault.currentSession(account).chatsL1[chatId] ?: return 0
    val address = BufferPool.allocate(bytes)
    NativeVault.pauseRead()
    return address
}
