package org.telegram.tgnet

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object BufferPool {
    private val next = AtomicLong(1)
    val live = ConcurrentHashMap<Long, ByteArray>()
    val released = ConcurrentHashMap.newKeySet<Long>()
    fun allocate(bytes: ByteArray): Long {
        val address = next.getAndIncrement()
        live[address] = bytes.copyOf()
        return address
    }
}

class NativeByteBuffer private constructor(private val address: Long) {
    fun reuse() {
        check(BufferPool.live.remove(address) != null) { "Double free or invalid buffer" }
        check(BufferPool.released.add(address))
    }
    companion object { @JvmStatic fun wrap(address: Long) = NativeByteBuffer(address) }
}
