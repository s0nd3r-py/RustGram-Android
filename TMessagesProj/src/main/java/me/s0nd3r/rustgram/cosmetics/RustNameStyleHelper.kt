package me.s0nd3r.rustgram.cosmetics

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.Utilities
import java.util.concurrent.ConcurrentHashMap

/** Only assets bundled with this APK can affect a name. No downloadable code or Unicode lookalikes. */
object RustNameStyleHelper {
    private val typefaces = ConcurrentHashMap<String, Typeface>()
    private val hex = Regex("#[0-9a-fA-F]{6}")

    fun parseHexOrNull(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim().let { if (it.startsWith('#')) it else "#$it" }
        return if (hex.matches(value)) Color.parseColor(value) else null
    }

    fun normalizeHex(raw: String?) = parseHexOrNull(raw)?.let { "#%06X".format(0xFFFFFF and it) }.orEmpty()

    private fun asset(id: String): String? = when (id) {
        "geologica", "comfortaa", "console", "google_sans", "unbounded", "lora", "handwriting" -> "fonts/$id.ttf"
        "minecraft" -> "fonts/minecraft_bold.ttf"
        // Retain wire IDs for existing profiles.
        "gg_sans" -> "fonts/gilroy_extrabold.ttf"
        "syne" -> "fonts/rextrabold.ttf"
        else -> null
    }

    /** Called by the picker or a background preloader. Cell layout uses only existing entries. */
    fun resolveTypeface(id: String): Typeface? {
        val path = asset(id) ?: return null
        typefaces[id]?.let { return it }
        val value = try {
            Typeface.createFromAsset(ApplicationLoader.applicationContext.assets, path)
        } catch (_: RuntimeException) {
            Typeface.DEFAULT_BOLD
        }
        return typefaces.putIfAbsent(id, value) ?: value
    }

    internal fun cachedTypeface(id: String) = typefaces[id]

    internal fun preload(ids: Set<String>, ready: (Set<String>) -> Unit) {
        val needed = ids.filterTo(mutableSetOf()) { asset(it) != null && !typefaces.containsKey(it) }
        if (needed.isEmpty()) return
        // The serial queue deduplicates the actual asset reads via the cache. Every
        // consumer still gets its callback, even if another screen queued the same font.
        Utilities.globalQueue.postRunnable {
            for (id in needed) resolveTypeface(id)
            AndroidUtilities.runOnUIThread { ready(needed) }
        }
    }

    private class NameSpan(
        private val face: Typeface?, private val color: Int?, private val gradient: Shader?,
        private val original: UserCosmetics, private val textSize: Float, private val baseFace: Typeface?
    ) : MetricAffectingSpan() {
        fun matches(style: UserCosmetics, paint: TextPaint): Boolean =
            original.color == style.color && original.color2 == style.color2 && original.font == style.font &&
                textSize == paint.textSize && baseFace === paint.typeface && face === typefaces[style.font]

        override fun updateMeasureState(paint: TextPaint) {
            if (face != null) paint.typeface = face
        }

        override fun updateDrawState(paint: TextPaint) {
            updateMeasureState(paint)
            if (color != null) {
                val alpha = paint.alpha
                paint.color = color
                paint.shader = gradient
                paint.alpha = alpha
            }
        }
    }

    /** A span isolates the sender's style from bot attribution, badges, other cells and shared Theme paints. */
    @JvmStatic
    fun styledName(text: CharSequence, cosmetics: UserCosmetics?, paint: TextPaint, maxWidth: Int): CharSequence {
        if (cosmetics == null || text.isEmpty() || cosmetics.font == "default" && cosmetics.color.isEmpty()) return text
        val face = typefaces[cosmetics.font]
        val color = parseHexOrNull(cosmetics.color)
        val end = parseHexOrNull(cosmetics.color2)
        if (face == null && color == null) return text
        val gradient = if (color != null && end != null && color != end) {
            val metrics = TextPaint(paint).also { if (face != null) it.typeface = face }
            val width = minOf(Layout.getDesiredWidth(text, metrics), maxWidth.toFloat()).coerceAtLeast(1f)
            LinearGradient(0f, 0f, width, 0f, color, end, Shader.TileMode.CLAMP)
        } else null
        return SpannableString(text).apply {
            setSpan(NameSpan(face, color, gradient, cosmetics, paint.textSize, paint.typeface), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    @JvmStatic
    fun applyToTextView(view: TextView, data: UserCosmetics, fallbackColor: Int, fallbackTypeface: Typeface) {
        if (view.typeface !== fallbackTypeface) view.typeface = fallbackTypeface
        if (view.currentTextColor != fallbackColor) view.setTextColor(fallbackColor)
        val source = view.text
        val previous = (source as? Spanned)?.getSpans(0, source.length, NameSpan::class.java)
        if (previous?.singleOrNull()?.matches(data, view.paint) == true) return
        val name = if (previous.isNullOrEmpty()) source else SpannableString(source).apply {
            for (span in previous) removeSpan(span)
        }
        val styled = styledName(name, data, view.paint, Int.MAX_VALUE)
        if (styled !== source) view.text = styled
    }
}
