package me.s0nd3r.rustgram.core

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.LaunchActivity
import java.io.File

/** A private PNG for notifications and pinned shortcuts. Launcher aliases remain manifest resources. */
object RustCustomIconManager {
    private const val PREFS_NAME = "rustgram_custom_icon"
    private const val KEY_ENABLED = "custom_icon_enabled"
    private const val MAX_ICON_PX = 512
    private const val MAX_IMPORT_BYTES = 16L * 1024 * 1024
    private const val MAX_SOURCE_PIXELS = 64_000_000L

    // Swap the cache on replacement so an older in-flight decode cannot repopulate it.
    @Volatile private var thumbnails = LruCache<Int, Bitmap>(2)
    @Volatile private var cachedActive: Boolean? = null
    @Volatile private var cachedStamp: Long = Long.MIN_VALUE

    private fun iconFile(context: Context) = File(context.filesDir, "custom_assets/custom_app_icon.png")

    private fun invalidateCache() {
        cachedActive = null
        cachedStamp = Long.MIN_VALUE
    }

    @JvmStatic
    fun isCustomIconActive(): Boolean {
        cachedActive?.let { return it }
        val ctx = ApplicationLoader.applicationContext ?: return false
        val value = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
        cachedActive = value
        return value
    }

    @JvmStatic
    fun iconStamp(): Long {
        val current = cachedStamp
        if (current != Long.MIN_VALUE) return current
        val ctx = ApplicationLoader.applicationContext ?: return 0L
        val file = iconFile(ctx)
        val value = if (file.isFile) (file.lastModified() * 31L + file.length()) else 0L
        cachedStamp = value
        return value
    }

    @JvmStatic
    fun setCustomIconActive(enabled: Boolean) {
        val ctx = ApplicationLoader.applicationContext ?: return
        cachedActive = enabled
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper.invalidateNotificationIcons()
    }

    @JvmStatic
    fun clearCustomIcon(): Boolean {
        val ctx = ApplicationLoader.applicationContext ?: return false
        return try {
            val file = iconFile(ctx)
            if (file.exists() && !file.delete()) return false
            thumbnails = LruCache(2)
            invalidateCache()
            setCustomIconActive(false)
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun importFromUri(context: Context, uri: Uri): Boolean {
        var temporary: File? = null
        return try {
            if (uri.scheme != "content" || AndroidUtilities.isInternalUri(uri)) return false
            val dest = iconFile(context)
            val directory = dest.parentFile ?: return false
            if (!directory.isDirectory && !directory.mkdirs()) return false
            val work = File.createTempFile("icon_", ".tmp", directory)
            temporary = work
            if (!copySource(context, uri, work)) return false
            val decoded = decode(work, MAX_ICON_PX * 2, importing = true) ?: return false
            try {
                // Reuse the temporary file. The existing icon survives a failed encode or rename.
                if (!encodeSquare(decoded, work) || !work.renameTo(dest)) return false
            } finally {
                decoded.recycle()
            }
            thumbnails = LruCache(2)
            invalidateCache()
            setCustomIconActive(true)
            true
        } catch (_: Exception) {
            false
        } catch (_: OutOfMemoryError) {
            false
        } finally {
            temporary?.delete()
        }
    }

    private fun copySource(context: Context, uri: Uri, target: File): Boolean {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return false
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            if (AndroidUtilities.isInternalUri(descriptor.fd) || descriptor.statSize > MAX_IMPORT_BYTES) return false
            target.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (n == 0 || total > MAX_IMPORT_BYTES) return false
                    output.write(buffer, 0, n)
                }
                total > 0
            }
        }
    }

    private fun decode(file: File, maxEdge: Int, importing: Boolean): Bitmap? {
        val path = file.absolutePath
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val limit = if (importing) 16_384 else MAX_ICON_PX
        if (bounds.outWidth !in 1..limit || bounds.outHeight !in 1..limit ||
            bounds.outWidth.toLong() * bounds.outHeight > MAX_SOURCE_PIXELS) return null
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (edge > maxEdge * sample) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun encodeSquare(source: Bitmap, target: File): Boolean {
        val side = minOf(source.width, source.height)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2
        val size = minOf(side, MAX_ICON_PX)
        val orientation = AndroidUtilities.getImageOrientation(target.absolutePath)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val center = size * 0.5f
            val canvas = Canvas(bitmap)
            when (orientation.second) {
                1 -> canvas.scale(-1f, 1f, center, center)
                2 -> canvas.scale(1f, -1f, center, center)
            }
            canvas.rotate(orientation.first.toFloat(), center, center)
            canvas.drawBitmap(source, Rect(left, top, left + side, top + side),
                Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG))
            target.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return false
                output.fd.sync()
            }
            return true
        } finally {
            bitmap.recycle()
        }
    }

    /** Cached images are shared with the notification manager and must not be recycled by callers. */
    @JvmStatic
    fun loadBitmap(maxPx: Int = 256): Bitmap? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        val limit = Integer.highestOneBit(maxPx.coerceIn(1, MAX_ICON_PX / 2)) * 2
        val cache = thumbnails
        cache.get(limit)?.let { if (!it.isRecycled) return it }
        return try {
            val file = iconFile(ctx)
            if (!file.isFile) return null
            decode(file, limit, importing = false)?.also { cache.put(limit, it) }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    @JvmStatic
    fun requestPinShortcut(context: Context, label: String, bitmap: Bitmap): Boolean {
        return try {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
            val launchIntent = Intent(context, LaunchActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val shortcut = ShortcutInfoCompat.Builder(context, "rustgram_custom_launcher_icon")
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(IconCompat.createWithBitmap(bitmap))
                .setIntent(launchIntent)
                .build()
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        } catch (_: Exception) {
            false
        }
    }
}
