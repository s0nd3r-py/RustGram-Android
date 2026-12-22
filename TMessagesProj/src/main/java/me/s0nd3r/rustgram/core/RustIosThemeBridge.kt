package me.s0nd3r.rustgram.core

import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.io.File
import java.util.Locale

/**
 * Native bridge to `rustgram-core/src/ios_theme.rs`.
 * Detects Telegram iOS `.tgios-theme` files (by extension or content signature)
 * and converts them to cached `.attheme` files for Telegram's native
 * `Theme.applyThemeFile` / `ThemePreviewActivity` pipeline.
 */
object RustIosThemeBridge {

    init {
        try {
            System.loadLibrary("rustgram_core")
        } catch (t: Throwable) {
            FileLog.e("RustIosThemeBridge: failed to load librustgram_core", t)
        }
    }

    @JvmStatic
    private external fun nativeIsIosTheme(raw: String): Boolean

    @JvmStatic
    private external fun nativeConvertToAtTheme(raw: String): String?

    @JvmStatic
    fun isIosThemeFileName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase(Locale.US)
        return lower.endsWith(".tgios-theme") || lower.endsWith("tgios-theme")
    }

    @JvmStatic
    fun isThemeFileName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase(Locale.US)
        return lower.endsWith("attheme") || isIosThemeFileName(lower)
    }

    @JvmStatic
    fun isIosThemeContent(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        return try {
            nativeIsIosTheme(raw)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun convertIfIosTheme(file: File?, originalName: String?): File? {
        if (file == null || !file.isFile || !file.canRead()) return file
        val nameIsIos = isIosThemeFileName(originalName) || isIosThemeFileName(file.name)
        return try {
            val len = file.length()
            if (len <= 0L || len > 2L * 1024L * 1024L) return file
            val raw = file.readText(Charsets.UTF_8)
            if (!nameIsIos && !isIosThemeContent(raw)) {
                return file
            }
            val converted = nativeConvertToAtTheme(raw)
            if (converted.isNullOrBlank()) {
                FileLog.w("RustIosThemeBridge: conversion returned empty for $originalName")
                return if (nameIsIos) null else file
            }
            val cacheDir = File(ApplicationLoader.getFilesDirFixed(), "ios_themes")
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val safeBase = (originalName ?: file.name)
                .replace(Regex("\\.tgios-theme$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\.attheme$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .ifBlank { "ios_theme" }
            val outFile = File(cacheDir, "${safeBase}_${raw.hashCode().toUInt()}.attheme")
            outFile.writeText(converted, Charsets.UTF_8)
            outFile
        } catch (t: Throwable) {
            FileLog.e("RustIosThemeBridge: convertIfIosTheme failed", t)
            if (nameIsIos) null else file
        }
    }

    @JvmStatic
    fun normalizeThemeName(originalName: String?): String {
        val base = (originalName ?: "theme")
            .replace(Regex("\\.tgios-theme$", RegexOption.IGNORE_CASE), "")
        return if (base.lowercase(Locale.US).endsWith(".attheme")) base else "$base.attheme"
    }

    /**
     * Opens a local `.tgios-theme` or `.attheme` file inside Telegram's native
     * `ThemePreviewActivity`. When the converted `.attheme` carries a `WLS=` slug
     * wallpaper that isn't cached locally yet, fetches it first via `TL_account.getWallPaper`
     * so the preview shows the real wallpaper (matching `t.me/addtheme/...` behavior).
     */
    @JvmStatic
    fun openThemeFilePreview(
        fragment: org.telegram.ui.ActionBar.BaseFragment,
        rawFile: File?,
        originalName: String?,
        onFail: Runnable?
    ) {
        val resolvedFile = convertIfIosTheme(rawFile, originalName)
        if (resolvedFile == null) {
            onFail?.run()
            return
        }
        val resolvedName = normalizeThemeName(originalName)
        val metaInfo = org.telegram.ui.ActionBar.Theme.fillThemeValues(resolvedFile, resolvedName, null)
        val openNow = {
            if (fragment.parentActivity != null) {
                val themeInfo = org.telegram.ui.ActionBar.Theme.applyThemeFile(resolvedFile, resolvedName, null, true)
                if (themeInfo != null) {
                    fragment.presentFragment(org.telegram.ui.ThemePreviewActivity(themeInfo))
                } else {
                    onFail?.run()
                }
            }
        }
        val slug = metaInfo?.slug
        val wpPath = metaInfo?.pathToWallpaper
        if (metaInfo == null || slug.isNullOrEmpty() || wpPath.isNullOrEmpty() || File(wpPath).exists()) {
            openNow()
            return
        }

        val account = metaInfo.account
        val req = org.telegram.tgnet.tl.TL_account.getWallPaper().apply {
            wallpaper = org.telegram.tgnet.TLRPC.TL_inputWallPaperSlug().apply {
                this.slug = slug
            }
        }
        org.telegram.tgnet.ConnectionsManager.getInstance(account).sendRequest(req) { response, _ ->
            org.telegram.messenger.AndroidUtilities.runOnUIThread {
                if (response !is org.telegram.tgnet.TLRPC.TL_wallPaper || response.document == null) {
                    openNow()
                    return@runOnUIThread
                }
                val doc = response.document
                val attachName = org.telegram.messenger.FileLoader.getAttachFileName(doc)
                val cached = org.telegram.messenger.FileLoader.getInstance(account).getPathToAttach(doc, true)
                if (cached != null && cached.exists()) {
                    org.telegram.messenger.Utilities.globalQueue.postRunnable {
                        metaInfo.createBackground(cached, wpPath)
                        org.telegram.messenger.AndroidUtilities.runOnUIThread { openNow() }
                    }
                    return@runOnUIThread
                }
                val nc = org.telegram.messenger.NotificationCenter.getInstance(account)
                val finished = java.util.concurrent.atomic.AtomicBoolean(false)
                var observer: org.telegram.messenger.NotificationCenter.NotificationCenterDelegate? = null
                observer = org.telegram.messenger.NotificationCenter.NotificationCenterDelegate { id, _, args ->
                    val path = args.firstOrNull() as? String ?: return@NotificationCenterDelegate
                    if (path != attachName || !finished.compareAndSet(false, true)) return@NotificationCenterDelegate
                    observer?.let {
                        nc.removeObserver(it, org.telegram.messenger.NotificationCenter.fileLoaded)
                        nc.removeObserver(it, org.telegram.messenger.NotificationCenter.fileLoadFailed)
                    }
                    if (id == org.telegram.messenger.NotificationCenter.fileLoaded && args.size >= 2 && args[1] is File) {
                        val file = args[1] as File
                        org.telegram.messenger.Utilities.globalQueue.postRunnable {
                            metaInfo.createBackground(file, wpPath)
                            org.telegram.messenger.AndroidUtilities.runOnUIThread { openNow() }
                        }
                    } else {
                        openNow()
                    }
                }
                nc.addObserver(observer, org.telegram.messenger.NotificationCenter.fileLoaded)
                nc.addObserver(observer, org.telegram.messenger.NotificationCenter.fileLoadFailed)
                org.telegram.messenger.FileLoader.getInstance(account)
                    .loadFile(doc, response, org.telegram.messenger.FileLoader.PRIORITY_NORMAL, 1)
            }
        }
    }
}
