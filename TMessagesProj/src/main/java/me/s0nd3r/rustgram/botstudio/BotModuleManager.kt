package me.s0nd3r.rustgram.botstudio

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import dalvik.system.DexClassLoader
import me.s0nd3r.rustgram.botstudio.contract.BotRuntimeProvider
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.Utilities
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * Manages the on-demand downloadable Python 3.11 runtime (:feature_bot_python) from
 * GitHub release tag `bot-runtime`, keeping base APKs slim while delivering real CPython + pip.
 */
object BotModuleManager {

    const val STATE_NOT_INSTALLED = 0
    const val STATE_DOWNLOADING = 1
    const val STATE_EXTRACTING = 2
    const val STATE_READY = 3
    const val STATE_UNSUPPORTED = 4

    private const val MIN_SDK_FOR_PYTHON = Build.VERSION_CODES.O
    private const val PROVIDER_CLASS = "me.s0nd3r.rustgram.botpython.PythonBotRuntimeProviderImpl"
    private const val GITHUB_REPO = "s0nd3r-py/RustGram-Android"
    private const val APK_FILENAME = "bot-python-feature.apk"
    private const val META_FILENAME = "module.meta"
    private const val RUNTIME_API = "2"

    interface DownloadListener {
        fun onStateChanged(
            state: Int,
            progressPercent: Int,
            downloadedBytes: Long,
            totalBytes: Long,
            errorMessage: String?
        )
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val listeners = CopyOnWriteArraySet<DownloadListener>()
    private val activeCall = AtomicReference<Call?>(null)
    private val downloading = AtomicBoolean(false)
    private val extracting = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var currentProgress = 0

    @Volatile
    private var downloadedBytes = 0L

    @Volatile
    private var totalBytes = 0L

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var cachedProvider: BotRuntimeProvider? = null

    private val providerLock = Any()

    @JvmStatic
    fun isDeviceSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_SDK_FOR_PYTHON && selectDeviceAbi() != null

    @JvmStatic
    fun selectDeviceAbi(): String? {
        for (abi in Build.SUPPORTED_ABIS) {
            if (abi == "arm64-v8a" || abi == "armeabi-v7a") return abi
        }
        return null
    }

    private fun getModuleDir(context: Context): File = File(context.applicationContext.filesDir, "modules/bot_python")

    private fun getModuleApkFile(context: Context): File = File(getModuleDir(context), APK_FILENAME)

    private fun getMetaFile(context: Context): File = File(getModuleDir(context), META_FILENAME)

    private fun getNativeLibDir(context: Context, abi: String): File = File(getModuleDir(context), "lib/$abi")

    @JvmStatic
    fun getState(context: Context?): Int {
        if (!isDeviceSupported() || context == null) return STATE_UNSUPPORTED
        if (extracting.get()) return STATE_EXTRACTING
        if (downloading.get()) return STATE_DOWNLOADING
        return if (isReady(context)) STATE_READY else STATE_NOT_INSTALLED
    }

    @JvmStatic
    fun getDownloadProgress(): Int = currentProgress

    @JvmStatic
    fun getDownloadedBytes(): Long = downloadedBytes

    @JvmStatic
    fun getTotalBytes(): Long = totalBytes

    @JvmStatic
    fun getLastError(): String? = lastError

    @JvmStatic
    fun getInstalledSizeMb(context: Context?): Long {
        if (context == null) return 0L
        val dir = getModuleDir(context)
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) total += f.length()
        }
        return (total / (1024L * 1024L)).coerceAtLeast(1L)
    }

    @JvmStatic
    fun uninstall(context: Context?) {
        val ctx = context?.applicationContext ?: ApplicationLoader.applicationContext ?: return
        cancelDownload()
        synchronized(providerLock) { cachedProvider = null }
        try {
            val apk = getModuleApkFile(ctx)
            if (apk.exists()) apk.setWritable(true, false)
            getModuleDir(ctx).deleteRecursively()
        } catch (t: Throwable) {
            FileLog.e(t)
        }
        currentProgress = 0
        downloadedBytes = 0L
        totalBytes = 0L
        lastError = null
        notifyListeners(STATE_NOT_INSTALLED, 0, 0L, 0L, null)
    }

    @JvmStatic
    fun isReady(context: Context?): Boolean {
        if (context == null || !isDeviceSupported()) return false
        val abi = selectDeviceAbi() ?: return false
        val apk = getModuleApkFile(context)
        val meta = getMetaFile(context)
        val libDir = getNativeLibDir(context, abi)
        if (!apk.exists() || !apk.isFile || apk.length() < 1_000_000L || !meta.exists()) {
            return false
        }
        // Version 1 used a ContextWrapper which AndroidPlatform cannot accept.
        // Require a repaired payload even if the old download is intact.
        if (runCatching { meta.readLines().getOrNull(3) }.getOrNull() != RUNTIME_API) return false
        val chaquopySo = File(libDir, "libchaquopy_java.so")
        return chaquopySo.exists()
    }

    @JvmStatic
    fun addListener(listener: DownloadListener?) {
        if (listener != null) listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: DownloadListener?) {
        if (listener != null) listeners.remove(listener)
    }

    private fun notifyListeners(state: Int, progress: Int, done: Long, total: Long, error: String?) {
        AndroidUtilities.runOnUIThread {
            for (listener in listeners) {
                try {
                    listener.onStateChanged(state, progress, done, total, error)
                } catch (_: Throwable) {
                }
            }
        }
    }

    @JvmStatic
    fun cancelDownload() {
        cancelled.set(true)
        activeCall.getAndSet(null)?.cancel()
    }

    @JvmStatic
    fun getOrLoadProvider(context: Context?): BotRuntimeProvider? {
        val ctx = context?.applicationContext ?: ApplicationLoader.applicationContext ?: return null
        if (!isReady(ctx)) return null
        cachedProvider?.let { return it }
        synchronized(providerLock) {
            cachedProvider?.let { return it }
            val abi = selectDeviceAbi() ?: return null
            val apk = getModuleApkFile(ctx)
            val libDir = getNativeLibDir(ctx, abi)
            val optDir = File(getModuleDir(ctx), "oat/$abi").apply { mkdirs() }
            if (apk.canWrite()) {
                apk.setWritable(false, false)
                apk.setReadOnly()
            }
            return try {
                val loader = DexClassLoader(
                    apk.absolutePath,
                    optDir.absolutePath,
                    libDir.absolutePath,
                    ctx.classLoader
                )
                val clazz = loader.loadClass(PROVIDER_CLASS)
                val instance = clazz.getDeclaredConstructor().newInstance() as BotRuntimeProvider
                if (instance.initialize(ctx, apk.absolutePath, libDir)) {
                    lastError = null
                    cachedProvider = instance
                    instance
                } else {
                    lastError = instance.initializationError ?: "Python runtime initialization failed"
                    null
                }
            } catch (t: Throwable) {
                lastError = "${t.javaClass.simpleName}: ${t.message.orEmpty()}"
                FileLog.e(t)
                null
            }
        }
    }

    @JvmStatic
    fun startDownload(context: Context?) {
        val ctx = context?.applicationContext ?: ApplicationLoader.applicationContext ?: return
        if (!isDeviceSupported()) {
            notifyListeners(STATE_UNSUPPORTED, 0, 0L, 0L, "Android 8.0+ (ARM/ARM64) required")
            return
        }
        val abi = selectDeviceAbi() ?: return
        if (!downloading.compareAndSet(false, true)) return
        cancelled.set(false)
        currentProgress = 0
        downloadedBytes = 0L
        totalBytes = 0L
        lastError = null
        notifyListeners(STATE_DOWNLOADING, 0, 0L, 0L, null)

        Utilities.globalQueue.postRunnable {
            val moduleDir = getModuleDir(ctx)
            val partFile = File(moduleDir, "$APK_FILENAME.part")
            val apkFile = getModuleApkFile(ctx)
            val metaFile = getMetaFile(ctx)
            try {
                moduleDir.mkdirs()
                val assetInfo = resolveAsset(abi)
                    ?: throw IllegalStateException("Модуль Python ($abi) пока не найден в релизах GitHub (тег bot-runtime)")

                totalBytes = assetInfo.sizeBytes
                val request = Request.Builder()
                    .url(assetInfo.downloadUrl)
                    .header("User-Agent", "RustGram-Android")
                    .build()
                val call = httpClient.newCall(request)
                activeCall.set(call)

                call.execute().use { resp ->
                    if (!resp.isSuccessful || resp.body == null) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body!!
                    val length = if (body.contentLength() > 0) body.contentLength() else assetInfo.sizeBytes
                    totalBytes = length
                    val sha = MessageDigest.getInstance("SHA-256")
                    var lastPct = -1
                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { fos ->
                            val buf = ByteArray(64 * 1024)
                            var written = 0L
                            while (!cancelled.get()) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                sha.update(buf, 0, n)
                                written += n
                                downloadedBytes = written
                                if (length > 0) {
                                    val pct = ((written * 100L) / length).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        currentProgress = pct
                                        notifyListeners(STATE_DOWNLOADING, pct, written, length, null)
                                    }
                                }
                            }
                            fos.flush()
                        }
                    }

                    if (cancelled.get()) throw InterruptedException("Cancelled")

                    val actualSha = sha.digest().joinToString("") { "%02x".format(it) }
                    if (!assetInfo.expectedSha256.isNullOrEmpty() && !actualSha.equals(assetInfo.expectedSha256, true)) {
                        throw SecurityException("SHA-256 mismatch")
                    }

                    extracting.set(true)
                    downloading.set(false)
                    notifyListeners(STATE_EXTRACTING, 100, downloadedBytes, totalBytes, null)

                    verifyApkSignatureAndContents(ctx, partFile, abi)
                    extractNativeLibs(partFile, getNativeLibDir(ctx, abi), abi)

                    synchronized(providerLock) { cachedProvider = null }
                    if (apkFile.exists()) {
                        apkFile.setWritable(true, false)
                        apkFile.delete()
                    }
                    if (!partFile.renameTo(apkFile)) {
                        throw IllegalStateException("Failed to finalize Python module APK")
                    }
                    apkFile.setWritable(false, false)
                    apkFile.setReadOnly()
                    metaFile.writeText("$abi\n${assetInfo.tagName}\n$actualSha\n$RUNTIME_API\n")
                }

                extracting.set(false)
                currentProgress = 100
                lastError = null
                notifyListeners(STATE_READY, 100, downloadedBytes, totalBytes, null)
            } catch (t: Throwable) {
                FileLog.e(t)
                extracting.set(false)
                downloading.set(false)
                if (partFile.exists()) partFile.delete()
                val message = if (cancelled.get()) null else (t.message ?: "Ошибка загрузки")
                lastError = message
                notifyListeners(getState(ctx), 0, 0L, 0L, message)
            } finally {
                activeCall.set(null)
                downloading.set(false)
                extracting.set(false)
            }
        }
    }

    private data class ReleaseAssetInfo(
        val tagName: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val expectedSha256: String?
    )

    private fun resolveAsset(abi: String): ReleaseAssetInfo? {
        val urls = listOf(
            "https://api.github.com/repos/$GITHUB_REPO/releases/tags/bot-runtime",
            "https://api.github.com/repos/$GITHUB_REPO/releases?per_page=10"
        )
        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "RustGram-Android")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful || resp.body == null) return@use
                    val raw = resp.body!!.string().trim()
                    if (raw.startsWith("[")) {
                        val arr = JSONArray(raw)
                        for (i in 0 until arr.length()) {
                            findMatchingAsset(arr.getJSONObject(i), abi)?.let { return it }
                        }
                    } else if (raw.startsWith("{")) {
                        findMatchingAsset(JSONObject(raw), abi)?.let { return it }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        // Fallback directly to predictable GitHub Releases download URLs to avoid REST API rate limits (60 req/hr).
        val directCandidates = listOf(
            "https://github.com/$GITHUB_REPO/releases/download/bot-runtime/rustgram-python-$abi.rgm",
            "https://github.com/$GITHUB_REPO/releases/download/bot-runtime/rustgram-botpython-$abi.apk"
        )
        for (dlUrl in directCandidates) {
            try {
                val headReq = Request.Builder()
                    .url(dlUrl)
                    .head()
                    .header("User-Agent", "RustGram-Android")
                    .build()
                httpClient.newCall(headReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                        return ReleaseAssetInfo("bot-runtime", dlUrl, len, null)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun findMatchingAsset(releaseObj: JSONObject, abi: String): ReleaseAssetInfo? {
        val tagName = releaseObj.optString("tag_name", "")
        val assets = releaseObj.optJSONArray("assets") ?: return null
        val targetA = "rustgram-python-$abi.rgm".lowercase(Locale.US)
        val targetB = "rustgram-botpython-$abi.apk".lowercase(Locale.US)
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name", "")
            val lower = name.lowercase(Locale.US)
            if (lower == targetA || lower == targetB) {
                val dl = asset.optString("browser_download_url", "")
                if (dl.isEmpty()) continue
                val digest = asset.optString("digest", "").removePrefix("sha256:").takeIf { it.length == 64 }
                return ReleaseAssetInfo(tagName, dl, asset.optLong("size", 0L), digest)
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun verifyApkSignatureAndContents(context: Context, apkFile: File, abi: String) {
        ZipFile(apkFile).use { zip ->
            val hasDex = zip.getEntry("classes.dex") != null
            val hasChaquopy = zip.getEntry("lib/$abi/libchaquopy_java.so") != null
            if (!hasDex || !hasChaquopy) {
                throw SecurityException("Invalid Python runtime payload for $abi")
            }
        }
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val hostPkgInfo = pm.getPackageInfo(context.packageName, flags)
        val modulePkgInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: throw SecurityException("Unable to read Python module signing certificate")
        val moduleInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_META_DATA)
        check(moduleInfo?.applicationInfo?.metaData?.getInt("rustgram.bot.RUNTIME_API") == RUNTIME_API.toInt()) {
            "Python runtime update is not available yet. Please retry the download later."
        }
        val hostSigs = extractSignatures(hostPkgInfo)
        val moduleSigs = extractSignatures(modulePkgInfo)
        if (hostSigs.isEmpty() || moduleSigs.isEmpty()) {
            throw SecurityException("Missing signing certificate on Python module")
        }
        val md = MessageDigest.getInstance("SHA-256")
        val hostDigests = hostSigs.map { md.digest(it.toByteArray()).contentToString() }.toSet()
        val match = moduleSigs.any { md.digest(it.toByteArray()).contentToString() in hostDigests }
        if (!match) {
            throw SecurityException("Python runtime signature mismatch")
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSignatures(pkgInfo: PackageInfo): Array<Signature> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = pkgInfo.signingInfo ?: return emptyArray()
            if (si.hasMultipleSigners()) si.apkContentsSigners ?: emptyArray()
            else si.signingCertificateHistory ?: emptyArray()
        } else {
            pkgInfo.signatures ?: emptyArray()
        }
    }

    private fun extractNativeLibs(apkFile: File, libDir: File, abi: String) {
        if (libDir.exists()) libDir.deleteRecursively()
        libDir.mkdirs()
        val prefix = "lib/$abi/"
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name
                if (!name.startsWith(prefix) || !name.endsWith(".so")) continue
                val soName = name.substring(prefix.length)
                if (soName.contains("/")) continue
                val outFile = File(libDir, soName)
                zip.getInputStream(entry).use { ins ->
                    FileOutputStream(outFile).use { fos -> ins.copyTo(fos) }
                }
                outFile.setReadable(true, true)
                outFile.setExecutable(true, true)
            }
        }
    }
}
