package me.s0nd3r.rustgram.vortex

import androidx.annotation.Keep

/**
 * Low-level JNI bridge to `rustgram-core/src/jni_vortex.rs`.
 * Every native entrypoint is guarded by `ffi_guard` on the Rust side.
 */
@Keep
object VortexStorageBridge {
    const val MODE_STANDARD = 0
    const val MODE_OPTIMIZED = 1

    const val OPT_RES_ERROR = -1
    const val OPT_RES_SKIPPED = 0
    const val OPT_RES_OPTIMIZED = 1
    const val OPT_RES_DEDUPED = 2

    const val CATEGORY_COUNT = 9
    const val STATS_ARRAY_LEN = 9 + CATEGORY_COUNT * 2

    @Volatile
    private var loaded: Boolean = false

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return try {
            System.loadLibrary("rustgram_core")
            loaded = true
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    external fun nativeInit(vaultDir: String): Boolean

    @JvmStatic
    external fun nativeGetMode(): Int

    @JvmStatic
    external fun nativeSetMode(mode: Int): Boolean

    @JvmStatic
    external fun nativeIsOptimized(path: String): Boolean

    @JvmStatic
    external fun nativeOptimizeFile(path: String, category: Int): Int

    @JvmStatic
    external fun nativeMaterializeTo(logicalPath: String, destPath: String): Long

    @JvmStatic
    external fun nativeRestoreFile(logicalPath: String): Long

    @JvmStatic
    external fun nativePurgePrefix(dirPrefix: String): Long

    @JvmStatic
    external fun nativeListOptimizedPaths(limit: Int): Array<String>?

    @JvmStatic
    external fun nativeGetStats(): LongArray?
}
