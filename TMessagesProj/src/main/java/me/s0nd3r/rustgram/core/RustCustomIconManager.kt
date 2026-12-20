package me.s0nd3r.rustgram.core

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.ui.LaunchActivity
import java.io.File
import java.io.FileOutputStream

/**
 * Manages a user-imported custom PNG app icon stored in internal app storage.
 *
 * Note on Android OS behavior: apps cannot dynamically declare new launcher
 * <activity-alias> entries at runtime, so a custom PNG icon is used for:
 * 1. Pinned home-screen shortcut via ShortcutManagerCompat
 * 2. In-app branding (Settings header card, Crash Report sheet, Icon picker preview)
 */
object RustCustomIconManager {

    private const val PREFS_NAME = "rustgram_custom_icon"
    private const val KEY_ENABLED = "custom_icon_enabled"
    private const val ICON_FILE_NAME = "custom_app_icon.png"
    private const val MAX_ICON_PX = 512

    @JvmStatic
    fun iconFile(context: Context = ApplicationLoader.applicationContext): File {
        return File(File(context.filesDir, "custom_assets"), ICON_FILE_NAME)
    }

    @JvmStatic
    fun isCustomIconActive(): Boolean {
        val ctx = ApplicationLoader.applicationContext ?: return false
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLED, false) && iconFile(ctx).isFile
    }

    @JvmStatic
    fun hasCustomIconFile(): Boolean {
        val ctx = ApplicationLoader.applicationContext ?: return false
        return iconFile(ctx).isFile
    }

    @JvmStatic
    fun setCustomIconActive(enabled: Boolean) {
        val ctx = ApplicationLoader.applicationContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    @JvmStatic
    fun clearCustomIcon() {
        val ctx = ApplicationLoader.applicationContext ?: return
        runCatching { iconFile(ctx).delete() }
        setCustomIconActive(false)
    }

    @JvmStatic
    fun importFromUri(context: Context, uri: Uri): Boolean {
        return try {
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
            if (raw.isEmpty()) return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sample = 1
            while (bounds.outWidth / sample > MAX_ICON_PX * 2 || bounds.outHeight / sample > MAX_ICON_PX * 2) {
                sample *= 2
            }
            val decoded = BitmapFactory.decodeByteArray(
                raw, 0, raw.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return false

            val size = minOf(decoded.width, decoded.height)
            val cropX = (decoded.width - size) / 2
            val cropY = (decoded.height - size) / 2
            val square = if (decoded.width == decoded.height) decoded
            else Bitmap.createBitmap(decoded, cropX, cropY, size, size)
            val scaled = if (square.width > MAX_ICON_PX) {
                Bitmap.createScaledBitmap(square, MAX_ICON_PX, MAX_ICON_PX, true)
            } else square

            val dest = iconFile(context)
            dest.parentFile?.mkdirs()
            FileOutputStream(dest).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
            if (scaled !== square && !scaled.isRecycled) scaled.recycle()
            if (square !== decoded && !square.isRecycled) square.recycle()
            if (!decoded.isRecycled) decoded.recycle()

            setCustomIconActive(true)
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    @JvmStatic
    fun loadBitmap(maxPx: Int = 256): Bitmap? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        val file = iconFile(ctx)
        if (!file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxPx * 2 || bounds.outHeight / sample > maxPx * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun requestPinShortcut(context: Context, label: String = "RustGram"): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
        val bmp = loadBitmap(192) ?: return false
        return try {
            val launchIntent = Intent(context, LaunchActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val shortcut = ShortcutInfoCompat.Builder(context, "rustgram_custom_launcher_icon")
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(IconCompat.createWithBitmap(bmp))
                .setIntent(launchIntent)
                .build()
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }
}
