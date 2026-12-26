package me.s0nd3r.rustgram.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.Theme
import java.io.File
import java.util.IdentityHashMap

/** One preview pipeline for the appearance screen and the chat theme sheet. */
object RustThemePreview {
    // Accessed from the UI thread. Multiple views may bind the same remote theme.
    private val pending = IdentityHashMap<Theme.ThemeInfo, Job>()
    private class Parsed : Theme.ThemeInfo()

    @JvmStatic
    fun invalidate(info: Theme.ThemeInfo) {
        pending.remove(info)?.cancel()
        info.previewParsed = false
        info.themeLoaded = true
    }

    @JvmStatic
    fun load(info: Theme.ThemeInfo, done: Runnable) {
        val path = info.pathToFile
        if (info.previewParsed || path == null) {
            done.run()
            return
        }
        val current = pending[info]
        if (current != null && current.matches()) {
            current.callbacks.add(done)
            return
        }
        current?.cancel()
        val job = Job(info, path)
        pending[info] = job
        job.callbacks.add(done)
        info.themeLoaded = false
        job.read(File(path))
    }

    private class Job(private val info: Theme.ThemeInfo, private val path: String) {
        val callbacks = ArrayList<Runnable>()
        private val account = info.account
        private val theme = info.info
        private val document = theme?.document
        private var wallpaperRequest: RustThemeRequest? = null

        fun cancel() {
            wallpaperRequest?.cancel()
            callbacks.clear()
        }

        fun matches() = info.account == account && info.info === theme &&
            info.info?.document === document && info.pathToFile == path

        fun read(file: File) {
            Utilities.themeQueue.postRunnable {
                val parsed = try {
                    if (file.isFile && file.length() > 0L) {
                        RustFormatsStage8.parse(file)?.let { data ->
                            Parsed().also { it.account = account }
                                .takeIf { RustFormatsStage8.applyPreviewTheme(it, data) }
                        }
                    } else null
                } catch (e: Exception) {
                    FileLog.e(e)
                    null
                }
                AndroidUtilities.runOnUIThread {
                    if (pending[info] !== this) return@runOnUIThread
                    if (!matches() || info.previewParsed) {
                        finish(null)
                    } else if (parsed?.pathToWallpaper != null) {
                        val request = RustThemeRequest(account)
                        wallpaperRequest = request
                        request.prepareWallpaper(parsed) { finish(parsed) }
                    } else if (parsed == null && theme != null && document != null) {
                        // The shared installer validates the file, resolves WLS and publishes
                        // the preview before notifying us. Do not re-read or fetch it again.
                        info.fetchThemeDocument { finish(null) }
                    } else finish(parsed)
                }
            }
        }

        private fun finish(parsed: Parsed?) {
            if (pending[info] !== this) return
            pending.remove(info)
            if (!matches()) return
            if (parsed != null && !info.previewParsed) info.copyPreviewFrom(parsed)
            callbacks.forEach { it.run() }
        }
    }

    // Only the theme queue touches this cache. Do not recycle evicted bitmaps held by views.
    private val thumbnails = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    @JvmStatic
    fun thumbnail(info: Theme.ThemeInfo, done: Utilities.Callback<Bitmap?>) {
        val photo = info.pathToWallpaper
        val offset = if (photo == null) info.previewWallpaperOffset else 0
        val path = photo ?: info.pathToFile?.takeIf { offset > 0 }
        if (path == null) {
            done.run(null)
            return
        }
        val account = info.account
        Utilities.themeQueue.postRunnable {
            val bitmap = try {
                val file = File(path)
                val key = "$account:$path:$offset:" + file.lastModified() + ":" + file.length()
                thumbnails.get(key) ?: decode(file, offset)?.also { thumbnails.put(key, it) }
            } catch (e: OutOfMemoryError) {
                thumbnails.evictAll()
                FileLog.e(e)
                null
            } catch (e: Exception) {
                FileLog.e(e)
                null
            }
            AndroidUtilities.runOnUIThread { done.run(bitmap) }
        }
    }

    private fun decode(file: File, offset: Int): Bitmap? {
        if (offset < 0 || !file.isFile || file.length() <= offset) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return file.inputStream().use { stream ->
            stream.channel.position(offset.toLong())
            BitmapFactory.decodeStream(stream, null, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            val width = AndroidUtilities.dp(112f)
            val height = AndroidUtilities.dp(134f)
            var sample = 1
            // Cap both dimensions even for very narrow, untrusted embedded images.
            while ((options.outWidth - 1) / sample >= 1024 || (options.outHeight - 1) / sample >= 1024 ||
                (options.outWidth / sample >= 2 * width && options.outHeight / sample >= 2 * height)) {
                sample *= 2
            }
            options.inSampleSize = sample
            options.inJustDecodeBounds = false
            stream.channel.position(offset.toLong())
            BitmapFactory.decodeStream(stream, null, options)
        }
    }
}
