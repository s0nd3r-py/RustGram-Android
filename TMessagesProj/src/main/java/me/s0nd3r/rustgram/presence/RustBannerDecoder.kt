@file:Suppress("DEPRECATION")

package me.s0nd3r.rustgram.presence

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Movie
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.Utilities
import org.telegram.ui.Components.AnimatedFileDrawable
import java.io.File

/** Native decoder creation opens and probes the file. Only attach its parent on the UI thread. */
object RustBannerDecoder {
    class Media(
        @JvmField val drawable: AnimatedFileDrawable? = null,
        @JvmField val movie: Movie? = null,
        @JvmField val bitmap: Bitmap? = null
    ) {
        fun discard() {
            drawable?.recycle()
            bitmap?.recycle()
        }
    }

    fun interface Callback {
        fun ready(media: Media)
    }

    @JvmStatic
    fun open(file: File, account: Int, editor: Boolean, callback: Callback) {
        Utilities.themeQueue.postRunnable {
            val media = try {
                val gif = RustPresenceSync.isGifFile(file)
                val drawable = if (gif || RustPresenceSync.isVideoFile(file)) animation(file, account) else null
                when {
                    drawable != null -> Media(drawable = drawable)
                    editor -> Media(bitmap = RustPresenceSync.decodeScaledBitmap(file.absolutePath))
                    gif -> fallbackMovie(file)
                    else -> Media()
                }
            } catch (_: Exception) {
                Media()
            } catch (_: OutOfMemoryError) {
                Media()
            }
            AndroidUtilities.runOnUIThread { callback.ready(media) }
        }
    }

    private fun animation(file: File, account: Int): AnimatedFileDrawable? {
        val drawable = try {
            AnimatedFileDrawable(file, true, 0, 0, null, null, null, 0, account, true, 0, 0, null, 0, true)
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        }
        if (!drawable.decoderFailed() && drawable.intrinsicWidth in 1..3840 && drawable.intrinsicHeight in 1..3840) {
            return drawable
        }
        AndroidUtilities.runOnUIThread { drawable.recycle() }
        return null
    }

    private fun fallbackMovie(file: File): Media {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth !in 1..3840 || opts.outHeight !in 1..3840 || opts.outWidth * opts.outHeight > 4_194_304) {
            return Media()
        }
        val movie = Movie.decodeFile(file.absolutePath) ?: return Media()
        val width = movie.width()
        val height = movie.height()
        if (width <= 0 || height <= 0) return Media()
        val scale = minOf(1f, 1080f / maxOf(width, height))
        val bitmap = Bitmap.createBitmap(maxOf(1, Math.round(width * scale)), maxOf(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888)
        return Media(movie = movie, bitmap = bitmap)
    }
}
