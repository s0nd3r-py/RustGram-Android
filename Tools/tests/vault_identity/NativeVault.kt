package me.s0nd3r.rustgram.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class RustDeletedMessage(val dialogId: Long, val msgId: Int, val text: String)
data class RustMessageEdit(val oldText: String, val newText: String)
data class RustVaultStats(val deletedCount: ULong, val editsCount: ULong)
object RustPluginController { fun ensureInitialized() {} }

object NativeVault {
    data class Data(
        val deleted: MutableList<RustDeletedMessage> = mutableListOf(),
        val edits: MutableList<RustMessageEdit> = mutableListOf(),
        val dialogs: MutableMap<Long, CachedDialog> = linkedMapOf(),
        val messages: MutableMap<Pair<Long, Int>, CachedMessage> = linkedMapOf(),
        val users: MutableMap<Long, ByteArray> = linkedMapOf(),
        val chats: MutableMap<Long, ByteArray> = linkedMapOf(),
    )
    data class Session(
        val generation: ULong,
        val data: Data,
        val usersL1: MutableMap<Long, ByteArray> = linkedMapOf(),
        val statusesL1: MutableMap<Long, Int> = linkedMapOf(),
        val chatsL1: MutableMap<Long, ByteArray> = linkedMapOf(),
    )
    private val next = AtomicLong(1)
    private val disk = ConcurrentHashMap<Pair<String, Long>, Data>()
    val sessions = ConcurrentHashMap<Int, Session>()
    @Volatile var failOpen = false
    @Volatile var failFlush = false
    @Volatile var readStarted: CountDownLatch? = null
    @Volatile var readRelease: CountDownLatch? = null
    val queries = AtomicLong()

    fun open(account: Int, path: String, identity: Long): ULong {
        sessions.remove(account)
        check(!failOpen)
        check(identity > 0)
        val generation = next.getAndIncrement().toULong()
        sessions[account] = Session(generation, disk.computeIfAbsent(path to identity) { Data() })
        return generation
    }

    fun data(account: Int, generation: ULong): Data {
        val session = sessions[account]
        check(generation != 0uL && session != null && session.generation == generation)
        return session.data
    }

    fun currentSession(account: Int) = checkNotNull(sessions[account])
    fun currentData(account: Int) = currentSession(account).data

    fun pauseRead() {
        readStarted?.countDown()
        readRelease?.let { check(it.await(10, TimeUnit.SECONDS)) }
    }
}

fun openAccountStorageForIdentity(account: Int, path: String, identity: Long) = NativeVault.open(account, path, identity)
fun closeAccountStorageChecked(account: Int) { NativeVault.sessions.remove(account) }
fun flushAccountStorage(account: Int) { check(NativeVault.sessions.containsKey(account) && !NativeVault.failFlush) }
fun vaultRecordDeletedForGeneration(account: Int, generation: ULong, dialogId: Long, msgId: Int, senderId: Long, msgDate: Long, text: String, mediaKind: String) {
    NativeVault.data(account, generation).deleted.add(RustDeletedMessage(dialogId, msgId, text))
}
fun vaultRecordEditForGeneration(account: Int, generation: ULong, dialogId: Long, msgId: Int, oldText: String, newText: String) {
    NativeVault.data(account, generation).edits.add(RustMessageEdit(oldText, newText))
}
fun vaultIsMessageDeletedForGeneration(account: Int, generation: ULong, dialogId: Long, msgId: Int): Boolean {
    val result = NativeVault.data(account, generation).deleted.any { it.dialogId == dialogId && it.msgId == msgId }
    NativeVault.queries.incrementAndGet()
    NativeVault.pauseRead()
    return result
}
fun vaultGetDeletedForGeneration(account: Int, generation: ULong, dialogId: Long, limit: UInt) =
    NativeVault.data(account, generation).deleted.filter { dialogId == 0L || it.dialogId == dialogId }.take(limit.toInt())
fun vaultGetEditsForGeneration(account: Int, generation: ULong, dialogId: Long, msgId: Int) = NativeVault.data(account, generation).edits.toList()
fun vaultStatsForGeneration(account: Int, generation: ULong): RustVaultStats {
    val data = NativeVault.data(account, generation)
    return RustVaultStats(data.deleted.size.toULong(), data.edits.size.toULong())
}
