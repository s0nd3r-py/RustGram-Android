package me.s0nd3r.rustgram.vortex

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates RustGram Compact Storage (formerly Vortex) on Android:
 * - Default mode is STANDARD on upgrade (no automatic conversion until user opts in).
 * - Maintains an O(1) in-memory map of optimized logical paths for zero-cost checks.
 * - Materializes original bytes transparently into a bounded LRU temp cache when read/shared/exported.
 * - Runs gradual, interrupt-safe, low-priority mode conversions respecting Power Save and free space.
 */
object VortexStorageManager {
    const val MODE_STANDARD = VortexStorageBridge.MODE_STANDARD
    const val MODE_OPTIMIZED = VortexStorageBridge.MODE_OPTIMIZED

    const val CAT_PHOTO = 0
    const val CAT_VIDEO = 1
    const val CAT_DOCUMENT = 2
    const val CAT_MUSIC = 3
    const val CAT_AUDIO = 4
    const val CAT_STORIES = 5
    const val CAT_STICKERS = 6
    const val CAT_PROFILE_CACHE = 7
    const val CAT_OTHER = 8

    private const val MIN_FREE_SPACE_BYTES = 64L * 1024L * 1024L
    private const val MAX_MATERIALIZED_CACHE_BYTES = 128L * 1024L * 1024L
    private const val MIN_FILE_AGE_MS = 30_000L
    private const val PRELOAD_LIMIT = 2000
    private const val MAX_SCAN_FILES_PER_PASS = 4000

    data class VortexStatsSnapshot(
        @JvmField val mode: Int,
        @JvmField val available: Boolean,
        @JvmField val actualVaultBytes: Long,
        @JvmField val logicalOptimizedBytes: Long,
        @JvmField val savedBytes: Long,
        @JvmField val optimizedCount: Long,
        @JvmField val distinctBlobCount: Long,
        @JvmField val dedupCount: Long,
        @JvmField val skippedCount: Long,
        @JvmField val errorCount: Long,
        @JvmField val tempCacheBytes: Long,
        @JvmField val pendingCount: Int,
        @JvmField val workerActive: Boolean,
        @JvmField val lowSpacePaused: Boolean,
        @JvmField val perCategoryStoredBytes: LongArray,
        @JvmField val perCategorySavedBytes: LongArray,
    ) {
        val savedPercent: Float
            get() = if (logicalOptimizedBytes > 0L && savedBytes > 0L) {
                ((savedBytes.toDouble() / logicalOptimizedBytes.toDouble()) * 100.0).toFloat()
            } else {
                0f
            }

        companion object {
            @JvmStatic
            fun empty(mode: Int): VortexStatsSnapshot = VortexStatsSnapshot(
                mode = mode,
                available = false,
                actualVaultBytes = 0L,
                logicalOptimizedBytes = 0L,
                savedBytes = 0L,
                optimizedCount = 0L,
                distinctBlobCount = 0L,
                dedupCount = 0L,
                skippedCount = 0L,
                errorCount = 0L,
                tempCacheBytes = 0L,
                pendingCount = 0,
                workerActive = false,
                lowSpacePaused = false,
                perCategoryStoredBytes = LongArray(VortexStorageBridge.CATEGORY_COUNT),
                perCategorySavedBytes = LongArray(VortexStorageBridge.CATEGORY_COUNT),
            )
        }
    }

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var nativeReady: Boolean = false

    @Volatile
    private var cachedMode: Int = MODE_STANDARD

    @Volatile
    private var totalOptimizedCount: Long = 0L

    @Volatile
    private var workerRunning: Boolean = false

    @Volatile
    private var lowSpacePaused: Boolean = false

    private val pendingCounter = AtomicInteger(0)
    private val workerScheduled = AtomicBoolean(false)
    private val cancelGeneration = AtomicInteger(0)
    private val optimizedPaths = ConcurrentHashMap<String, Boolean>()

    private val workerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rg-vortex-worker").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @JvmStatic
    fun getVaultDir(): File {
        val base = ApplicationLoader.getFilesDirFixed()
        return File(base, "vortex")
    }

    @JvmStatic
    fun getMaterializedCacheDir(): File {
        val ctx = ApplicationLoader.applicationContext
        val cacheRoot = ctx?.cacheDir ?: ApplicationLoader.getFilesDirFixed()
        return File(cacheRoot, "vortex_cache")
    }

    @JvmStatic
    @Synchronized
    fun ensureInitialized(): Boolean {
        if (initialized) return nativeReady
        initialized = true
        cachedMode = try {
            CherrygramCoreConfig.vortexStorageMode
        } catch (_: Throwable) {
            MODE_STANDARD
        }
        if (!VortexStorageBridge.ensureLoaded()) {
            nativeReady = false
            return false
        }
        val vaultDir = getVaultDir()
        nativeReady = VortexStorageBridge.nativeInit(vaultDir.absolutePath)
        if (!nativeReady) {
            return false
        }
        // Keep Rust metadata aligned with user preference (STANDARD by default on upgrade).
        VortexStorageBridge.nativeSetMode(cachedMode)
        refreshIndexCacheLocked()
        return true
    }

    private fun refreshIndexCacheLocked() {
        val rawStats = VortexStorageBridge.nativeGetStats()
        if (rawStats != null && rawStats.size >= 5) {
            totalOptimizedCount = rawStats[4].coerceAtLeast(0L)
        }
        optimizedPaths.clear()
        if (totalOptimizedCount > 0L) {
            val paths = VortexStorageBridge.nativeListOptimizedPaths(PRELOAD_LIMIT)
            if (paths != null) {
                for (p in paths) {
                    if (!p.isNullOrEmpty()) {
                        optimizedPaths[p] = java.lang.Boolean.TRUE
                    }
                }
            }
        }
    }

    @JvmStatic
    fun getMode(): Int {
        if (!initialized) {
            return try {
                CherrygramCoreConfig.vortexStorageMode
            } catch (_: Throwable) {
                MODE_STANDARD
            }
        }
        return cachedMode
    }

    @JvmStatic
    fun isOptimizedMode(): Boolean = getMode() == MODE_OPTIMIZED

    @JvmStatic
    fun setMode(newMode: Int) {
        val clamped = if (newMode == MODE_OPTIMIZED) MODE_OPTIMIZED else MODE_STANDARD
        cachedMode = clamped
        lowSpacePaused = false
        try {
            CherrygramCoreConfig.vortexStorageMode = clamped
        } catch (_: Throwable) {
        }
        cancelGeneration.incrementAndGet()
        workerExecutor.execute {
            if (!ensureInitialized()) return@execute
            VortexStorageBridge.nativeSetMode(clamped)
            scheduleConversionIfNeeded()
        }
    }

    @JvmStatic
    fun isManagedOptimized(file: File?): Boolean {
        if (file == null || !nativeReady || totalOptimizedCount <= 0L) return false
        val path = file.absolutePath
        if (path.isEmpty()) return false
        if (optimizedPaths.containsKey(path)) return true
        // Only fall back to SQLite when there are more optimized entries than preloaded in memory.
        if (totalOptimizedCount > optimizedPaths.size) {
            val found = VortexStorageBridge.nativeIsOptimized(path)
            if (found) {
                optimizedPaths[path] = java.lang.Boolean.TRUE
            }
            return found
        }
        return false
    }

    @JvmStatic
    fun isKnownLocalFile(file: File?): Boolean {
        if (file == null) return false
        if (file.isFile) return true
        return isManagedOptimized(file)
    }

    /**
     * Resolves an ordinary readable File containing original bytes.
     * Fast-path returns `file` immediately in O(1) when not managed by Vortex.
     */
    private val materializeStripes = Array(32) { Any() }
    private val sha256Local = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    @JvmStatic
    fun resolveForRead(file: File?): File? {
        if (file == null || !nativeReady || totalOptimizedCount <= 0L) return file
        if (file.isFile) return file
        if (!isManagedOptimized(file)) return file
        return materializeForRead(file) ?: file
    }

    /**
     * Guarantees a verified original-bytes file for external viewers, sharing, or exports.
     */
    @JvmStatic
    fun resolveForExport(file: File?): File? = resolveForRead(file)

    private fun materializeForRead(logicalFile: File): File? {
        if (!ensureInitialized()) return null
        val path = logicalFile.absolutePath
        val lock = materializeStripes[(path.hashCode() and Int.MAX_VALUE) % materializeStripes.size]
        synchronized(lock) {
            if (logicalFile.isFile) return logicalFile
            val dest = materializedDestFor(logicalFile)
            if (dest.isFile && dest.length() > 0L) {
                dest.setLastModified(System.currentTimeMillis())
                return dest
            }
            val bytes = VortexStorageBridge.nativeMaterializeTo(path, dest.absolutePath)
            if (bytes < 0L || !dest.isFile) {
                FileLog.w("RustGram Compact materialize failed for " + logicalFile.name)
                return null
            }
            dest.setLastModified(System.currentTimeMillis())
            trimMaterializedCacheAsync()
            return dest
        }
    }

    private fun materializedDestFor(logicalFile: File): File {
        val hashPrefix = shortSha256(logicalFile.absolutePath)
        val dir = File(getMaterializedCacheDir(), hashPrefix)
        dir.mkdirs()
        return File(dir, logicalFile.name.ifEmpty { "file" })
    }

    private fun shortSha256(input: String): String {
        return try {
            val md = sha256Local.get() ?: MessageDigest.getInstance("SHA-256")
            md.reset()
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            val out = CharArray(16)
            val hex = "0123456789abcdef"
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xff
                out[i * 2] = hex[b ushr 4]
                out[i * 2 + 1] = hex[b and 0x0f]
            }
            String(out)
        } catch (_: Throwable) {
            input.hashCode().toUInt().toString(16)
        }
    }

    /**
     * Enqueues a newly downloaded file for background optimization when Optimized mode is active.
     */
    @JvmStatic
    fun onFileDownloaded(file: File?, mediaDirType: Int) {
        if (file == null || !isOptimizedMode()) return
        val category = mapMediaDirToCategory(mediaDirType)
        val path = file.absolutePath
        workerExecutor.execute {
            if (!isOptimizedMode() || !ensureInitialized()) return@execute
            if (isPowerSaveActive() || !hasEnoughFreeSpace(file.length())) return@execute
            val target = File(path)
            if (!target.isFile) return@execute
            // Guard internal secrets & active temp files.
            if (!isSafeToOptimize(target)) return@execute
            optimizeSingleFile(target, category)
        }
    }

    @JvmStatic
    fun scheduleConversionIfNeeded() {
        if (!workerScheduled.compareAndSet(false, true)) return
        val gen = cancelGeneration.get()
        workerExecutor.execute {
            workerRunning = true
            try {
                if (!ensureInitialized()) return@execute
                if (cachedMode == MODE_OPTIMIZED) {
                    runOptimizeScan(gen)
                } else {
                    runRestoreAll(gen)
                }
            } catch (t: Throwable) {
                FileLog.e("RustGram Compact worker error", t)
            } finally {
                workerRunning = false
                pendingCounter.set(0)
                workerScheduled.set(false)
                // Re-run immediately if user flipped mode again while worker was shutting down.
                if (gen != cancelGeneration.get()) {
                    scheduleConversionIfNeeded()
                }
            }
        }
    }

    private fun runOptimizeScan(gen: Int) {
        val candidates = ArrayList<Pair<File, Int>>()
        val targets = listOf(
            FileLoader.MEDIA_DIR_DOCUMENT to CAT_DOCUMENT,
            FileLoader.MEDIA_DIR_FILES to CAT_DOCUMENT,
            FileLoader.MEDIA_DIR_STORIES to CAT_STORIES,
            FileLoader.MEDIA_DIR_CACHE to CAT_PROFILE_CACHE,
            FileLoader.MEDIA_DIR_IMAGE to CAT_PHOTO,
            FileLoader.MEDIA_DIR_AUDIO to CAT_AUDIO,
            FileLoader.MEDIA_DIR_VIDEO to CAT_VIDEO,
        )
        val now = System.currentTimeMillis()
        for ((dirType, category) in targets) {
            if (gen != cancelGeneration.get()) return
            val dir = try {
                FileLoader.checkDirectory(dirType)
            } catch (_: Throwable) {
                null
            } ?: continue
            collectCandidates(dir, category, now, candidates, MAX_SCAN_FILES_PER_PASS)
        }
        pendingCounter.set(candidates.size)
        for ((file, cat) in candidates) {
            if (gen != cancelGeneration.get() || cachedMode != MODE_OPTIMIZED) return
            if (isPowerSaveActive()) return
            if (!hasEnoughFreeSpace(file.length())) {
                lowSpacePaused = true
                return
            }
            optimizeSingleFile(file, cat)
            pendingCounter.decrementAndGet().coerceAtLeast(0).let { pendingCounter.set(it) }
            try {
                Thread.sleep(15L)
            } catch (_: InterruptedException) {
                return
            }
        }
        lowSpacePaused = false
    }

    private fun runRestoreAll(gen: Int) {
        while (gen == cancelGeneration.get() && cachedMode == MODE_STANDARD) {
            val batch = VortexStorageBridge.nativeListOptimizedPaths(200) ?: return
            if (batch.isEmpty()) {
                totalOptimizedCount = 0L
                optimizedPaths.clear()
                lowSpacePaused = false
                return
            }
            pendingCounter.set(batch.size)
            for (path in batch) {
                if (gen != cancelGeneration.get() || cachedMode != MODE_STANDARD) return
                if (path.isNullOrEmpty()) continue
                if (!hasEnoughFreeSpace(16L * 1024L * 1024L)) {
                    lowSpacePaused = true
                    return
                }
                val restored = VortexStorageBridge.nativeRestoreFile(path)
                if (restored >= 0L) {
                    optimizedPaths.remove(path)
                    totalOptimizedCount = (totalOptimizedCount - 1L).coerceAtLeast(0L)
                }
                pendingCounter.decrementAndGet().coerceAtLeast(0).let { pendingCounter.set(it) }
                try {
                    Thread.sleep(10L)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun optimizeSingleFile(file: File, category: Int) {
        val path = file.absolutePath
        val res = VortexStorageBridge.nativeOptimizeFile(path, category)
        if (res == VortexStorageBridge.OPT_RES_OPTIMIZED || res == VortexStorageBridge.OPT_RES_DEDUPED) {
            optimizedPaths[path] = java.lang.Boolean.TRUE
            totalOptimizedCount++
        }
    }

    private fun collectCandidates(
        dir: File,
        category: Int,
        nowMs: Long,
        out: MutableList<Pair<File, Int>>,
        maxTotal: Int,
    ) {
        if (out.size >= maxTotal || !dir.isDirectory) return
        val vaultPath = getVaultDir().absolutePath
        if (dir.absolutePath.startsWith(vaultPath)) return
        val name = dir.name
        if (name == "drafts" || name == "vortex_cache") return
        val list = dir.listFiles() ?: return
        for (entry in list) {
            if (out.size >= maxTotal) return
            if (entry.isDirectory) {
                val subCat = if (entry.name == "acache") CAT_STICKERS else category
                collectCandidates(entry, subCat, nowMs, out, maxTotal)
            } else if (entry.isFile && entry.length() >= 4096L && (nowMs - entry.lastModified()) > MIN_FILE_AGE_MS) {
                if (isSafeToOptimize(entry) && !optimizedPaths.containsKey(entry.absolutePath)) {
                    out.add(entry to category)
                }
            }
        }
    }

    private fun isSafeToOptimize(file: File): Boolean {
        val path = file.absolutePath
        if (path.startsWith(getVaultDir().absolutePath)) return false
        if (path.startsWith(getMaterializedCacheDir().absolutePath)) return false
        val name = file.name
        if (name.startsWith(".") || name.endsWith(".temp") || name.endsWith(".part") || name.endsWith(".preload")) {
            return false
        }
        return true
    }

    @JvmStatic
    fun purgeDirectory(dir: File?) {
        if (dir == null || !nativeReady || totalOptimizedCount <= 0L) return
        val prefix = dir.absolutePath
        val prefixSlash = if (prefix.endsWith('/')) prefix else "$prefix/"
        val removed = VortexStorageBridge.nativePurgePrefix(prefix)
        if (removed > 0L) {
            val it = optimizedPaths.keys.iterator()
            while (it.hasNext()) {
                val key = it.next()
                if (key == prefix || key.startsWith(prefixSlash)) {
                    it.remove()
                }
            }
            totalOptimizedCount = (totalOptimizedCount - removed).coerceAtLeast(0L)
        }
    }

    @JvmStatic
    fun clearMaterializedCache(): Long {
        val dir = getMaterializedCacheDir()
        if (!dir.exists()) return 0L
        val cleared = measureDirBytes(dir)
        deleteRecursive(dir)
        dir.mkdirs()
        return cleared
    }

    private fun trimMaterializedCacheAsync() {
        workerExecutor.execute {
            val dir = getMaterializedCacheDir()
            if (!dir.isDirectory) return@execute
            val files = ArrayList<File>()
            collectFiles(dir, files)
            var total = 0L
            for (f in files) total += f.length()
            if (total <= MAX_MATERIALIZED_CACHE_BYTES) return@execute
            files.sortBy { it.lastModified() }
            for (f in files) {
                if (total <= MAX_MATERIALIZED_CACHE_BYTES * 3 / 4) break
                val len = f.length()
                if (f.delete()) {
                    total -= len
                    val p = f.parentFile
                    if (p != null && p != dir && (p.list()?.isEmpty() == true)) {
                        p.delete()
                    }
                }
            }
        }
    }

    @JvmStatic
    fun getStatsSnapshot(): VortexStatsSnapshot {
        val mode = getMode()
        if (!ensureInitialized()) {
            return VortexStatsSnapshot.empty(mode)
        }
        val raw = VortexStorageBridge.nativeGetStats()
        if (raw == null || raw.size < VortexStorageBridge.STATS_ARRAY_LEN) {
            return VortexStatsSnapshot.empty(mode)
        }
        val stored = LongArray(VortexStorageBridge.CATEGORY_COUNT) { raw[9 + it] }
        val saved = LongArray(VortexStorageBridge.CATEGORY_COUNT) { raw[9 + VortexStorageBridge.CATEGORY_COUNT + it] }
        totalOptimizedCount = raw[4].coerceAtLeast(0L)
        return VortexStatsSnapshot(
            mode = raw[0].toInt(),
            available = true,
            actualVaultBytes = raw[1].coerceAtLeast(0L),
            logicalOptimizedBytes = raw[2].coerceAtLeast(0L),
            savedBytes = raw[3].coerceAtLeast(0L),
            optimizedCount = raw[4].coerceAtLeast(0L),
            distinctBlobCount = raw[5].coerceAtLeast(0L),
            dedupCount = raw[6].coerceAtLeast(0L),
            skippedCount = raw[7].coerceAtLeast(0L),
            errorCount = raw[8].coerceAtLeast(0L),
            tempCacheBytes = measureDirBytes(getMaterializedCacheDir()),
            pendingCount = pendingCounter.get().coerceAtLeast(0),
            workerActive = workerRunning,
            lowSpacePaused = lowSpacePaused,
            perCategoryStoredBytes = stored,
            perCategorySavedBytes = saved,
        )
    }

    @JvmStatic
    fun mapMediaDirToCategory(mediaDirType: Int): Int = when (mediaDirType) {
        FileLoader.MEDIA_DIR_IMAGE, FileLoader.MEDIA_DIR_IMAGE_PUBLIC -> CAT_PHOTO
        FileLoader.MEDIA_DIR_VIDEO, FileLoader.MEDIA_DIR_VIDEO_PUBLIC -> CAT_VIDEO
        FileLoader.MEDIA_DIR_DOCUMENT, FileLoader.MEDIA_DIR_FILES -> CAT_DOCUMENT
        FileLoader.MEDIA_DIR_AUDIO -> CAT_AUDIO
        FileLoader.MEDIA_DIR_STORIES -> CAT_STORIES
        FileLoader.MEDIA_DIR_CACHE -> CAT_PROFILE_CACHE
        else -> CAT_OTHER
    }

    private fun hasEnoughFreeSpace(extraBytes: Long): Boolean {
        return try {
            val base = ApplicationLoader.getFilesDirFixed()
            val stat = StatFs(base.absolutePath)
            val avail = if (Build.VERSION.SDK_INT >= 18) stat.availableBytes else stat.availableBlocks.toLong() * stat.blockSize.toLong()
            avail >= MIN_FREE_SPACE_BYTES + extraBytes.coerceAtLeast(0L)
        } catch (_: Throwable) {
            true
        }
    }

    private fun isPowerSaveActive(): Boolean {
        return try {
            val ctx = ApplicationLoader.applicationContext ?: return false
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
            pm.isPowerSaveMode
        } catch (_: Throwable) {
            false
        }
    }

    private fun measureDirBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        val list = dir.listFiles() ?: return 0L
        for (f in list) {
            total += if (f.isDirectory) measureDirBytes(f) else f.length()
        }
        return total
    }

    private fun collectFiles(dir: File, out: MutableList<File>) {
        val list = dir.listFiles() ?: return
        for (f in list) {
            if (f.isDirectory) collectFiles(f, out) else if (f.isFile) out.add(f)
        }
    }

    private fun deleteRecursive(file: File) {
        if (file.isDirectory) {
            val list = file.listFiles()
            if (list != null) {
                for (child in list) deleteRecursive(child)
            }
        }
        file.delete()
    }
}
