package me.s0nd3r.rustgram.core

import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.Utilities
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ThemePreviewActivity
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** File conversion is synchronous for worker callers. UI entry points use the Telegram theme queue. */
object RustIosThemeBridge {
    private const val MAX_IOS_BYTES = 2 * 1024 * 1024
    private val extension = Regex("\\.(?:tgios-theme|attheme)$", RegexOption.IGNORE_CASE)
    private val invalidFileName = Regex("[\\p{Cc}\\p{Cf}\\\\/:*?\"<>|]")
    private var localPreview: RustThemeRequest? = null

    init {
        try {
            System.loadLibrary("rustgram_core")
        } catch (e: UnsatisfiedLinkError) {
            FileLog.e(e)
        }
    }

    @JvmStatic
    private external fun nativeIsIosTheme(raw: String): Boolean

    @JvmStatic
    private external fun nativeConvertToAtTheme(raw: String): String?

    @JvmStatic
    fun isIosThemeFileName(name: String?): Boolean =
        name?.endsWith(".tgios-theme", ignoreCase = true) == true || name.equals("tgios-theme", true)

    @JvmStatic
    fun isThemeFileName(name: String?): Boolean =
        isIosThemeFileName(name) || name?.endsWith(".attheme", ignoreCase = true) == true || name.equals("attheme", true)

    @JvmStatic
    fun isIosThemeContent(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.length > MAX_IOS_BYTES) return false
        return try {
            nativeIsIosTheme(raw)
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic
    fun normalizeThemeName(originalName: String?): String {
        val name = originalName.orEmpty().substringAfterLast('/').substringAfterLast('\\').trim()
        val base = name.replace(extension, "").replace(invalidFileName, "_").take(64).trim(' ', '.')
        return base.ifBlank { "theme" } + ".attheme"
    }

    @JvmStatic
    fun convertIfIosTheme(file: File?, originalName: String?): File? {
        if (file == null || !file.isFile || !file.canRead()) return null
        val expectedIos = isIosThemeFileName(originalName) || isIosThemeFileName(file.name)
        val length = file.length()
        if (length <= 0L) return null
        if (length > MAX_IOS_BYTES) return if (expectedIos) null else file
        return try {
            // An Android theme may carry a large binary wallpaper after WPS. Never decode it as text.
            val raw = file.inputStream().buffered().use { stream ->
                if (!expectedIos) {
                    stream.mark(1024)
                    val header = ByteArray(1024)
                    val count = stream.read(header)
                    if (count <= 0) return null
                    val first = String(header, 0, count, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
                    val field = first.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("//") }.orEmpty()
                    if (field == "WPS" || '=' in field.substringBefore(':')) return file
                    stream.reset()
                }
                val data = ByteArray(length.toInt())
                var offset = 0
                while (offset < data.size) {
                    val count = stream.read(data, offset, data.size - offset)
                    if (count <= 0) return null
                    offset += count
                }
                if (stream.read() != -1) return null
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString()
            }
            if (!expectedIos && !isIosThemeContent(raw)) return file
            val output = nativeConvertToAtTheme(raw)?.takeIf { it.isNotBlank() } ?: return null
            val bytes = output.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_IOS_BYTES) return null
            val directory = File(ApplicationLoader.applicationContext.cacheDir, "ios_themes")
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
            val hash = Utilities.bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))
            val target = File(directory, hash + ".attheme")
            if (matchesCachedTheme(target, bytes)) return target
            val temporary = File.createTempFile("theme-", ".tmp", directory)
            try {
                FileOutputStream(temporary).use { stream ->
                    stream.write(bytes)
                    stream.flush()
                    stream.fd.sync()
                }
                if (!temporary.renameTo(target) && !matchesCachedTheme(target, bytes)) {
                    throw IOException("Cannot cache converted theme")
                }
                target
            } finally {
                temporary.delete()
            }
        } catch (e: Exception) {
            FileLog.e(e)
            null
        } catch (e: UnsatisfiedLinkError) {
            FileLog.e(e)
            if (expectedIos) null else file
        }
    }

    private fun matchesCachedTheme(file: File, expected: ByteArray): Boolean {
        if (!file.isFile || file.length() != expected.size.toLong()) return false
        return try {
            file.inputStream().buffered().use { stream ->
                val buffer = ByteArray(8192)
                var offset = 0
                while (offset < expected.size) {
                    val count = stream.read(buffer, 0, minOf(buffer.size, expected.size - offset))
                    if (count <= 0) return false
                    for (index in 0 until count) {
                        if (buffer[index] != expected[offset + index]) return false
                    }
                    offset += count
                }
                stream.read() == -1
            }
        } catch (_: IOException) {
            false
        }
    }

    internal fun parse(file: File?, name: String?, theme: TLRPC.TL_theme?, ios: Boolean): Theme.ThemeInfo? {
        val resolved = convertIfIosTheme(file, if (ios) "remote.tgios-theme" else name) ?: return null
        // Converted documents are local themes. Syncing an iOS source into remote{id}.attheme
        // would overwrite the converted palette with the original document on the next refresh.
        return Theme.fillThemeValues(resolved, normalizeThemeName(theme?.title ?: name), if (file == resolved) theme else null)
    }

    @JvmStatic
    fun openThemeFilePreview(fragment: BaseFragment, rawFile: File?, originalName: String?, onFail: Runnable?) {
        localPreview?.cancel()
        val account = fragment.currentAccount
        val request = RustThemeRequest(account)
        localPreview = request
        request.openFile(rawFile, originalName) { info ->
            if (localPreview !== request) return@openFile
            localPreview = null
            if (fragment.isFinished || fragment.parentActivity == null || fragment.currentAccount != account || fragment.isPaused()) {
                return@openFile
            }
            if (info == null) {
                onFail?.run()
                return@openFile
            }
            Theme.applyThemePreview(info)
            if (!fragment.presentFragment(ThemePreviewActivity(info))) {
                Theme.applyPreviousTheme()
                onFail?.run()
            }
        }
    }
}
