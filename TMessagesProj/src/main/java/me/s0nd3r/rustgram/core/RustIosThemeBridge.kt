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
}
