package me.s0nd3r.rustgram.web

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.IBinder
import dalvik.system.DexClassLoader
import me.s0nd3r.rustgram.web.contract.MiniAppBridgeCallbacks
import me.s0nd3r.rustgram.web.contract.MiniAppEngineInstance
import me.s0nd3r.rustgram.web.contract.MiniAppEngineProvider
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.BuildConfig
import org.telegram.messenger.FileLog
import org.telegram.messenger.Utilities
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * Manages the on-demand downloadable GeckoView Mini Apps runtime module (:feature_geckoview).
 * Handles GitHub release discovery, ABI selection, streaming download progress, host signing
 * certificate verification, native library extraction, and read-only DexClassLoader loading.
 */
object GeckoModuleManager {

    const val STATE_NOT_INSTALLED = 0
    const val STATE_DOWNLOADING = 1
    const val STATE_EXTRACTING = 2
    const val STATE_READY = 3
    const val STATE_UNSUPPORTED = 4

    private const val MIN_SDK_FOR_GECKO = Build.VERSION_CODES.O
    private const val PROVIDER_CLASS = "me.s0nd3r.rustgram.gecko.GeckoEngineProviderImpl"
    private const val EXTENSION_ASSET_URI = "resource://android/assets/rustgram_miniapp_ext/"
    private const val GITHUB_REPO = "s0nd3r-py/RustGram-Android"
    private const val APK_FILENAME = "geckoview-feature.apk"
    private const val META_FILENAME = "module.meta"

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
    private var cachedProvider: MiniAppEngineProvider? = null

    private val providerLock = Any()

    @JvmStatic
    fun isGeckoOrSandboxChildProcess(): Boolean {
        val processName = currentProcessName() ?: return false
        return processName.contains(":tab_disable_art_image_") ||
            processName.contains(":isolatedTab_disable_art_image_") ||
            processName.contains(":socket_disable_art_image_") ||
            processName.contains(":gpu_disable_art_image_") ||
            processName.contains(":utility_disable_art_image_") ||
            processName.contains(":rdd_disable_art_image_") ||
            processName.contains(":gmplugin_disable_art_image_") ||
            processName.contains(":media") ||
            processName.contains(":crashhelper_disable_art_image_") ||
            processName.contains(":webview_sandbox")
    }

    private fun currentProcessName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()?.let { return it }
        }
        return try {
            FileInputStream("/proc/self/cmdline").use { fis ->
                val buf = ByteArray(256)
                val read = fis.read(buf)
                if (read > 0) String(buf, 0, read, Charsets.UTF_8).trimEnd('\u0000') else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun isDeviceSupported(): Boolean {
        return Build.VERSION.SDK_INT >= MIN_SDK_FOR_GECKO && selectDeviceAbi() != null
    }

    @JvmStatic
    fun selectDeviceAbi(): String? {
        for (abi in Build.SUPPORTED_ABIS) {
            if (abi == "arm64-v8a" || abi == "armeabi-v7a") {
                return abi
            }
        }
        return null
    }

    private fun getModuleDir(context: Context): File {
        return File(context.applicationContext.filesDir, "modules/geckoview")
    }

    private fun getModuleApkFile(context: Context): File {
        return File(getModuleDir(context), APK_FILENAME)
    }

    private fun getMetaFile(context: Context): File {
        return File(getModuleDir(context), META_FILENAME)
    }

    private fun getNativeLibDir(context: Context, abi: String): File {
        return File(getModuleDir(context), "lib/$abi")
    }

    @JvmStatic
    fun getState(context: Context?): Int {
        if (!isDeviceSupported() || context == null) {
            return STATE_UNSUPPORTED
        }
        if (extracting.get()) {
            return STATE_EXTRACTING
        }
        if (downloading.get()) {
            return STATE_DOWNLOADING
        }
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
            if (f.isFile) {
                total += f.length()
            }
        }
        return (total / (1024L * 1024L)).coerceAtLeast(1L)
    }

    @JvmStatic
    fun isReady(context: Context?): Boolean {
        if (context == null || !isDeviceSupported()) return false
        val abi = selectDeviceAbi() ?: return false
        val apk = getModuleApkFile(context)
        val meta = getMetaFile(context)
        val libDir = getNativeLibDir(context, abi)
        if (!apk.exists() || !apk.isFile || apk.length() < 10_000_000L || !meta.exists()) {
            return false
        }
        val mozglue = File(libDir, "libmozglue.so")
        val libxul = File(libDir, "libxul.so")
        return mozglue.exists() && libxul.exists()
    }

    @JvmStatic
    fun addListener(listener: DownloadListener?) {
        if (listener != null) {
            listeners.add(listener)
        }
    }

    @JvmStatic
    fun removeListener(listener: DownloadListener?) {
        if (listener != null) {
            listeners.remove(listener)
        }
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
    fun uninstall(context: Context?) {
        val ctx = context?.applicationContext ?: ApplicationLoader.applicationContext ?: return
        cancelDownload()
        synchronized(providerLock) {
            cachedProvider = null
        }
        try {
            getModuleDir(ctx).deleteRecursively()
        } catch (t: Throwable) {
            FileLog.e(t)
        }
        currentProgress = 0
        downloadedBytes = 0L
        totalBytes = 0L
        notifyListeners(STATE_NOT_INSTALLED, 0, 0L, 0L, null)
    }

    @JvmStatic
    fun startDownload(context: Context?) {
        val ctx = context?.applicationContext ?: ApplicationLoader.applicationContext ?: return
        if (!isDeviceSupported()) {
            notifyListeners(STATE_UNSUPPORTED, 0, 0L, 0L, "Android 8.0+ (ARM/ARM64) required")
            return
        }
        val abi = selectDeviceAbi() ?: return
        if (!downloading.compareAndSet(false, true)) {
            return
        }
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
                val assetInfo = resolveGeckoAsset(abi)
                    ?: throw IllegalStateException("GeckoView module asset ($abi) not found in GitHub releases")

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
                    var lastReportedPct = -1

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { fos ->
                            val buffer = ByteArray(64 * 1024)
                            var written = 0L
                            while (!cancelled.get()) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                                sha.update(buffer, 0, read)
                                written += read
                                downloadedBytes = written
                                if (length > 0) {
                                    val pct = ((written * 100L) / length).toInt().coerceIn(0, 100)
                                    if (pct != lastReportedPct) {
                                        lastReportedPct = pct
                                        currentProgress = pct
                                        notifyListeners(STATE_DOWNLOADING, pct, written, length, null)
                                    }
                                }
                            }
                            fos.flush()
                        }
                    }

                    if (cancelled.get()) {
                        throw InterruptedException("Cancelled")
                    }

                    val actualSha256 = sha.digest().joinToString("") { "%02x".format(it) }
                    if (!assetInfo.expectedSha256.isNullOrEmpty() &&
                        !actualSha256.equals(assetInfo.expectedSha256, ignoreCase = true)
                    ) {
                        throw SecurityException("SHA-256 mismatch for GeckoView module")
                    }

                    extracting.set(true)
                    downloading.set(false)
                    notifyListeners(STATE_EXTRACTING, 100, downloadedBytes, totalBytes, null)

                    verifyApkSignatureAndContents(ctx, partFile, abi)
                    extractNativeLibs(partFile, getNativeLibDir(ctx, abi), abi)

                    synchronized(providerLock) {
                        cachedProvider = null
                    }
                    if (apkFile.exists()) {
                        apkFile.setWritable(true, false)
                        apkFile.delete()
                    }
                    if (!partFile.renameTo(apkFile)) {
                        throw IllegalStateException("Failed to commit verified module APK")
                    }
                    // Android 14+ rejects writable DEX files loaded via DexClassLoader
                    apkFile.setWritable(false, false)
                    apkFile.setReadOnly()

                    metaFile.writeText("$abi\n${assetInfo.tagName}\n$actualSha256\n")
                }

                extracting.set(false)
                currentProgress = 100
                lastError = null
                notifyListeners(STATE_READY, 100, downloadedBytes, totalBytes, null)
            } catch (t: Throwable) {
                FileLog.e(t)
                extracting.set(false)
                downloading.set(false)
                activeCall.set(null)
                if (partFile.exists()) {
                    partFile.delete()
                }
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

    private fun resolveGeckoAsset(abi: String): ReleaseAssetInfo? {
        val candidates = ArrayList<String>()
        candidates.add("https://api.github.com/repos/$GITHUB_REPO/releases/tags/geckoview-runtime")
        if (BuildConfig.RUSTGRAM_BUILD_NUMBER > 0) {
            candidates.add("https://api.github.com/repos/$GITHUB_REPO/releases/tags/build-${BuildConfig.RUSTGRAM_BUILD_NUMBER}")
        }
        candidates.add("https://api.github.com/repos/$GITHUB_REPO/releases/latest")
        candidates.add("https://api.github.com/repos/$GITHUB_REPO/releases?per_page=8")

        val preferredTargets = listOf(
            "rustgram-geckoview-$abi.rgm",
            "rustgram-geckoview-$abi.apk"
        )
        for (url in candidates) {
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
                            findAssetInRelease(arr.optJSONObject(i), preferredTargets)?.let { return it }
                        }
                    } else if (raw.startsWith("{")) {
                        findAssetInRelease(JSONObject(raw), preferredTargets)?.let { return it }
                    }
                }
            } catch (t: Throwable) {
                FileLog.e(t)
            }
        }
        val directUrls = listOf(
            "https://github.com/$GITHUB_REPO/releases/download/geckoview-runtime/rustgram-geckoview-$abi.rgm",
            "https://github.com/$GITHUB_REPO/releases/download/geckoview-runtime/rustgram-geckoview-$abi.apk",
            "https://github.com/$GITHUB_REPO/releases/download/geckoview-runtime/rustgram-geckoview-universal.rgm"
        )
        for (dlUrl in directUrls) {
            try {
                val headReq = Request.Builder()
                    .url(dlUrl)
                    .head()
                    .header("User-Agent", "RustGram-Android")
                    .build()
                httpClient.newCall(headReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                        return ReleaseAssetInfo("geckoview-runtime", dlUrl, len, null)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun findAssetInRelease(release: JSONObject?, preferredTargetsLower: List<String>): ReleaseAssetInfo? {
        if (release == null) return null
        val tag = release.optString("tag_name", "latest")
        val assets = release.optJSONArray("assets") ?: return null
        var universalFallback: ReleaseAssetInfo? = null
        var apkMatchFallback: ReleaseAssetInfo? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val lower = name.lowercase(Locale.US)
            val dl = asset.optString("browser_download_url", "")
            if (dl.isEmpty() || (!lower.endsWith(".rgm") && !lower.endsWith(".apk"))) continue
            val size = asset.optLong("size", 0L)
            val digestRaw = asset.optString("digest", "")
            val sha256 = if (digestRaw.startsWith("sha256:", ignoreCase = true)) {
                digestRaw.substring(7).trim()
            } else {
                null
            }
            val info = ReleaseAssetInfo(tag, dl, size, sha256)
            if (lower == preferredTargetsLower[0]) {
                return info
            }
            if (preferredTargetsLower.size > 1 && lower == preferredTargetsLower[1]) {
                apkMatchFallback = info
            }
            if (lower == "rustgram-geckoview-universal.rgm" || lower == "rustgram-geckoview-universal.apk") {
                universalFallback = info
            }
        }
        return apkMatchFallback ?: universalFallback
    }

    private fun verifyApkSignatureAndContents(context: Context, apkFile: File, abi: String) {
        if (!apkFile.exists() || apkFile.length() < 10_000_000L) {
            throw SecurityException("GeckoView APK size is too small or missing")
        }
        val hostCerts = getInstalledAppCertDigests(context)
        val moduleCerts = getArchiveCertDigests(context, apkFile.absolutePath)
        if (hostCerts.isEmpty() || moduleCerts.isEmpty() || hostCerts.intersect(moduleCerts).isEmpty()) {
            throw SecurityException("GeckoView module signing certificate does not match RustGram")
        }

        ZipFile(apkFile).use { zip ->
            val hasOmni = zip.getEntry("assets/omni.ja") != null
            val hasMozGlue = zip.getEntry("lib/$abi/libmozglue.so") != null
            val hasXul = zip.getEntry("lib/$abi/libxul.so") != null
            if (!hasOmni || !hasMozGlue || !hasXul) {
                throw IllegalStateException("GeckoView APK archive is incomplete for $abi")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledAppCertDigests(context: Context): Set<String> {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageInfo(context.packageName, flags)
        return extractCertDigests(info)
    }

    @Suppress("DEPRECATION")
    private fun getArchiveCertDigests(context: Context, apkPath: String): Set<String> {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageArchiveInfo(apkPath, flags) ?: return emptySet()
        return extractCertDigests(info)
    }

    @Suppress("DEPRECATION")
    private fun extractCertDigests(pkgInfo: PackageInfo): Set<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
        } else {
            pkgInfo.signatures
        }
        if (signatures.isNullOrEmpty()) return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        val out = HashSet<String>(signatures.size)
        for (sig in signatures) {
            val digest = md.digest(sig.toByteArray())
            out.add(digest.joinToString("") { "%02x".format(it) })
        }
        return out
    }

    private fun extractNativeLibs(apkFile: File, destLibDir: File, abi: String) {
        if (destLibDir.exists()) {
            destLibDir.deleteRecursively()
        }
        destLibDir.mkdirs()
        val canonicalRoot = destLibDir.canonicalPath + File.separator
        val prefix = "lib/$abi/"
        val buf = ByteArray(64 * 1024)

        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory || !entry.name.startsWith(prefix) || !entry.name.endsWith(".so")) {
                    continue
                }
                val fileName = entry.name.substring(prefix.length)
                if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
                    throw SecurityException("Blocked unsafe zip entry: ${entry.name}")
                }
                val targetFile = File(destLibDir, fileName)
                if (!targetFile.canonicalPath.startsWith(canonicalRoot)) {
                    throw SecurityException("Zip path traversal detected: ${entry.name}")
                }
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(targetFile).use { fos ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                        }
                        fos.flush()
                    }
                }
            }
        }
    }

    @JvmStatic
    fun getOrLoadProvider(context: Context?): MiniAppEngineProvider? {
        cachedProvider?.let { return it }
        val ctx = context?.applicationContext ?: ApplicationLoader.applicationContext ?: return null
        if (!isReady(ctx)) return null
        val abi = selectDeviceAbi() ?: return null
        val apkFile = getModuleApkFile(ctx)
        val libDir = getNativeLibDir(ctx, abi)
        val optDir = File(getModuleDir(ctx), "dexopt").apply { mkdirs() }

        synchronized(providerLock) {
            cachedProvider?.let { return it }
            return try {
                // Ensure read-only before DexClassLoader on Android 14+ (targetSdk 36)
                if (apkFile.canWrite()) {
                    apkFile.setWritable(false, false)
                    apkFile.setReadOnly()
                }
                val classLoader = DexClassLoader(
                    apkFile.absolutePath,
                    optDir.absolutePath,
                    libDir.absolutePath,
                    GeckoModuleManager::class.java.classLoader
                )
                val providerClass = classLoader.loadClass(PROVIDER_CLASS)
                val instance = providerClass.getDeclaredConstructor().newInstance() as MiniAppEngineProvider
                if (instance.isAvailable(ctx)) {
                    cachedProvider = instance
                    instance
                } else {
                    null
                }
            } catch (t: Throwable) {
                FileLog.e(t)
                null
            }
        }
    }

    @JvmStatic
    fun createEngine(
        activityContext: Context,
        userAgent: String,
        isDarkTheme: Boolean,
        callbacks: MiniAppBridgeCallbacks
    ): MiniAppEngineInstance? {
        val provider = getOrLoadProvider(activityContext) ?: return null
        val apkPath = getModuleApkFile(activityContext).absolutePath
        return try {
            provider.createEngine(
                activityContext,
                apkPath,
                EXTENSION_ASSET_URI,
                userAgent,
                isDarkTheme,
                callbacks
            )
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun handleChildServiceCreate(service: Service, simpleName: String): Boolean {
        val provider = getOrLoadProvider(service.applicationContext ?: service) ?: return false
        return try {
            provider.handleChildServiceCreate(service, simpleName)
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    @JvmStatic
    fun handleChildServiceBind(service: Service, intent: Intent?): IBinder? {
        val provider = getOrLoadProvider(service.applicationContext ?: service) ?: return null
        return try {
            provider.handleChildServiceBind(service, intent) as? IBinder
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun handleChildServiceUnbind(service: Service, intent: Intent?): Boolean {
        val provider = getOrLoadProvider(service.applicationContext ?: service) ?: return false
        return try {
            provider.handleChildServiceUnbind(service, intent)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun handleChildServiceDestroy(service: Service) {
        val provider = cachedProvider ?: return
        try {
            provider.handleChildServiceDestroy(service)
        } catch (_: Throwable) {
        }
    }
}
