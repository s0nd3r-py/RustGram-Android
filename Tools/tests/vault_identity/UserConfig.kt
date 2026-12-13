package org.telegram.messenger

class UserConfig {
    @Volatile var userId = 0L
    @Volatile var activated = true
    fun getClientUserId() = userId
    fun isClientActivated() = activated && userId > 0
    companion object {
        const val MAX_ACCOUNT_COUNT = 2
        private val accounts = Array(MAX_ACCOUNT_COUNT) { UserConfig() }
        @JvmStatic fun getInstance(account: Int) = accounts[account]
    }
}

object FileLog {
    fun e(error: Throwable) { /* Expected synthetic failures are asserted by callers. */ }
}

object Utilities {
    val globalQueue = Queue()
    @JvmField val stageQueue = Queue()
    fun interface Callback2<T, U> { fun run(first: T, second: U) }
    class Queue {
        private val pending = java.util.ArrayDeque<Runnable>()
        fun postRunnable(task: Runnable): Boolean { pending.add(task); return true }
        fun size() = pending.size
        fun runNext() { pending.removeFirst().run() }
        fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
    }
}
