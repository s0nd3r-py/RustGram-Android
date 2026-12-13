package me.s0nd3r.rustgram.core

import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.tgnet.BufferPool
import org.telegram.tgnet.NativeByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private fun record(account: Int, generation: Long, text: String) =
    RustEventDispatcher.recordDeletedMessage(account, generation, 42, 7, 11, 123, text, "text")
private fun texts(account: Int) = RustEventDispatcher.getDeletedMessages(account, 0, 40).map { it.text }

fun main() {
    val dispatcher = RustEventDispatcher
    dispatcher.openStorage(0, "/synthetic/slot0/rust_cache.db")
    check(dispatcher.captureStorageGeneration(0) == 0L)
    record(0, 0, "unopened")
    check(texts(0).isEmpty())
    check(!dispatcher.isMessageDeletedInVault(0, 42, 7))
    check(dispatcher.getVaultStats(0) == null)
    check(!NativeVault.sessions.containsKey(0))
    UserConfig.getInstance(0).userId = 101
    UserConfig.getInstance(1).userId = 202
    // A path registered before authentication opens lazily once authenticated.
    check(texts(0).isEmpty())
    dispatcher.openStorage(1, "/synthetic/slot1/rust_cache.db")
    val a = dispatcher.captureStorageGeneration(0)
    val other = dispatcher.captureStorageGeneration(1)
    check(a != 0L && other != 0L && a != other)
    val marker = byteArrayOf(10, 11)
    val source = BufferPool.allocate(marker)
    dispatcher.cacheDialog(0, 42, 123, 0, 7, marker, a)
    dispatcher.cacheDialogsBatch(0, listOf(CachedDialog(43, 124, 0, 8, marker)), a)
    dispatcher.cacheUserBuffer(0, 11, source, 777, a)
    dispatcher.cacheChatBuffer(0, 42, source, a)
    dispatcher.indexMessageFts(0, 42, 7, 123, "indexed A", a)
    dispatcher.prewarmColdStart("/synthetic/slot0", 0)
    record(0, a, "synthetic A")
    record(1, other, "synthetic other slot")
    dispatcher.recordMessageEdit(0, a, 42, 7, "before A", "after A")
    check(dispatcher.isMessageDeletedInVault(0, 42, 7))
    UserConfig.getInstance(0).userId = 202
    check(texts(0).isEmpty())
    val b = dispatcher.captureStorageGeneration(0)
    check(b != a)
    val cacheReads = NativeCache.reads.get()
    Utilities.globalQueue.drain()
    check(NativeCache.reads.get() == cacheReads) // A's queued warmup cannot open/read B.
    dispatcher.cacheDialog(0, 42, 123, 0, 7, marker, a)
    dispatcher.cacheDialogsBatch(0, listOf(CachedDialog(43, 124, 0, 8, marker)), a)
    dispatcher.cacheMessages(0, listOf(CachedMessage(42, 7, 123, 0, "late A", marker)), a)
    dispatcher.cacheUser(0, 11, marker, a)
    dispatcher.cacheChat(0, 42, marker, a)
    dispatcher.cacheUserBuffer(0, 11, source, 777, a)
    dispatcher.cacheChatBuffer(0, 42, source, a)
    dispatcher.updateUserStatusL1(0, 11, 777, a)
    dispatcher.indexMessageFts(0, 42, 7, 123, "late A", a)
    // Old JVM overloads also decline mutation rather than acquiring B's token.
    dispatcher.cacheUser(0, 11, marker)
    dispatcher.cacheChatBuffer(0, 42, source)
    dispatcher.indexMessageFts(0, 42, 7, 123, "unbound A")
    check(dispatcher.getPrewarmedDialogs(0).isEmpty())
    check(dispatcher.getMessagesFromCache(0, 42, 10, 0).isEmpty())
    check(dispatcher.getUserFromCache(0, 11) == null)
    check(dispatcher.getChatFromCache(0, 42) == null)
    check(dispatcher.searchFts(0, null, "A", 40).isEmpty())
    val status = intArrayOf(999)
    check(dispatcher.getCachedUserBuffer(0, 11, status) == 0L && status[0] == 0)
    check(dispatcher.getCachedChatBuffer(0, 42) == 0L)
    record(0, a, "late A")
    dispatcher.recordMessageEdit(0, a, 42, 7, "late", "edit")
    check(texts(0).isEmpty())
    check(!dispatcher.isMessageDeletedInVault(0, 42, 7))
    check(dispatcher.getMessageEdits(0, 42, 7).isEmpty())
    val queries = NativeVault.queries.get()
    check(dispatcher.isMessageDeletedInVault(1, 42, 7))
    check(NativeVault.queries.get() == queries) // Closing slot 0 preserves slot 1's cache.
    check(texts(1) == listOf("synthetic other slot"))
    record(0, b, "synthetic B")
    dispatcher.cacheMessages(0, listOf(CachedMessage(42, 7, 123, 0, "B survives late deletion", marker)), b)
    dispatcher.deleteMessageFromCache(0, 42, 7, a)
    check(dispatcher.getMessagesFromCache(0, 42, 10, 0).single().text == "B survives late deletion")
    dispatcher.closeStorage(0)
    record(0, b, "after close")
    check(texts(0).isEmpty())
    UserConfig.getInstance(0).userId = 101
    dispatcher.openStorage(0, "/synthetic/slot0/rust_cache.db")
    val restarted = dispatcher.captureStorageGeneration(0)
    check(restarted != a && restarted != b)
    check(texts(0) == listOf("synthetic A"))
    check(dispatcher.getPrewarmedDialogs(0).map { it.dialogId } == listOf(43L, 42L))
    check(dispatcher.getMessagesFromCache(0, 42, 10, 0).single().text == "indexed A")
    check(dispatcher.getCachedUserBuffer(0, 11, status) == 0L && status[0] == 0)
    check(dispatcher.getCachedChatBuffer(0, 42) == 0L)
    check(dispatcher.getUserFromCache(0, 11)!!.contentEquals(marker))
    dispatcher.updateUserStatusL1(0, 11, 888, restarted)
    val userAddress = dispatcher.getCachedUserBuffer(0, 11, status)
    check(userAddress != 0L && status[0] == 888)
    check(BufferPool.live[userAddress]!!.contentEquals(marker))
    NativeByteBuffer.wrap(userAddress).reuse()
    check(dispatcher.getChatFromCache(0, 42)!!.contentEquals(marker))
    val chatAddress = dispatcher.getCachedChatBuffer(0, 42)
    check(chatAddress != 0L && BufferPool.live[chatAddress]!!.contentEquals(marker))
    NativeByteBuffer.wrap(chatAddress).reuse()
    check(dispatcher.getMessageEdits(0, 42, 7).single().oldText == "before A")
    record(0, a, "late same identity")
    check(texts(0) == listOf("synthetic A"))
    dispatcher.recordDeletedMessage(0, 42, 9, 11, 123, "unbound caller", "text")
    dispatcher.recordMessageEdit(0, 42, 9, "unbound", "caller")
    check(texts(0) == listOf("synthetic A"))
    check(dispatcher.getMessageEdits(0, 42, 7).size == 1)
    NativeVault.failFlush = true
    check(!dispatcher.flushStorageChecked(0))
    NativeVault.failFlush = false
    check(dispatcher.flushStorageChecked(0))
    check(dispatcher.captureStorageGeneration(0) == restarted) // Flush never reopens the handle.
    // Suspend a real production cache lookup, change identity, then release it.
    vaultRecordDeletedForGeneration(0, restarted.toULong(), 42, 99, 11, 123, "in flight A", "text")
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    NativeVault.readStarted = started
    NativeVault.readRelease = release
    val result = AtomicReference<Boolean>()
    val reader = thread { result.set(dispatcher.isMessageDeletedInVault(0, 42, 99)) }
    check(started.await(10, TimeUnit.SECONDS))
    UserConfig.getInstance(0).userId = 202
    val closer = thread { dispatcher.closeStorage(0) }
    release.countDown()
    reader.join(10_000)
    closer.join(10_000)
    check(!reader.isAlive && !closer.isAlive && result.get() == false)
    NativeVault.readStarted = null
    NativeVault.readRelease = null
    // A native-owned buffer returned after auth changes must be freed and hidden.
    UserConfig.getInstance(0).userId = 101
    dispatcher.openStorage(0, "/synthetic/slot0/rust_cache.db")
    dispatcher.cacheUserBuffer(0, 11, source, 777, dispatcher.captureStorageGeneration(0))
    val bufferStarted = CountDownLatch(1)
    val bufferRelease = CountDownLatch(1)
    NativeVault.readStarted = bufferStarted
    NativeVault.readRelease = bufferRelease
    val liveBefore = BufferPool.live.keys.toSet()
    val bufferResult = AtomicReference<Long>()
    val bufferReader = thread { bufferResult.set(dispatcher.getCachedUserBuffer(0, 11, status)) }
    check(bufferStarted.await(10, TimeUnit.SECONDS))
    UserConfig.getInstance(0).userId = 202
    bufferRelease.countDown()
    bufferReader.join(10_000)
    check(!bufferReader.isAlive && bufferResult.get() == 0L && status[0] == 0)
    check(BufferPool.live.keys.toSet() == liveBefore)
    NativeVault.readStarted = null
    NativeVault.readRelease = null
    dispatcher.openStorage(0, "/synthetic/slot0/rust_cache.db")
    check(texts(0) == listOf("synthetic B"))
    check(!dispatcher.isMessageDeletedInVault(0, 42, 99))
    UserConfig.getInstance(0).activated = false
    check(texts(0).isEmpty() && dispatcher.captureStorageGeneration(0) == 0L)
    check(!NativeVault.sessions.containsKey(0))
    UserConfig.getInstance(0).activated = true
    UserConfig.getInstance(0).userId = 303
    NativeVault.failOpen = true
    check(texts(0).isEmpty())
    check(dispatcher.captureStorageGeneration(0) == 0L)
    check(!NativeVault.sessions.containsKey(0))
    NativeVault.failOpen = false
    UserConfig.getInstance(0).userId = 0
    check(texts(0).isEmpty())
    check(dispatcher.getVaultStats(0) == null)
    NativeByteBuffer.wrap(source).reuse()
    check(BufferPool.live.isEmpty())
    println("Dispatcher vault/cache identity, two-slot, reopen, unopened, late-callback and flush regressions passed")
}
