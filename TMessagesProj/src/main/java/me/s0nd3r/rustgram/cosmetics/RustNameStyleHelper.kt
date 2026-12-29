package me.s0nd3r.rustgram.cosmetics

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

    fun parseHexOrNull(raw: String?): Int? = raw?.let { parseNameColor(it.trim()) }?.takeIf { it != 0 }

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

    @JvmStatic fun nameTypeface(style: UserCosmetics?): Typeface? =
        if (style == null || style.font == "default") null else typefaces[style.font]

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
        private val face: Typeface?, private var gradient: Shader?,
        private var original: UserCosmetics, private val textSize: Float, private val baseFace: Typeface?
    ) : MetricAffectingSpan() {
        private fun sameMetrics(style: UserCosmetics, paint: TextPaint): Boolean =
            original.font == style.font && textSize == paint.textSize &&
                baseFace === paint.typeface && face === nameTypeface(style)

        fun matches(style: UserCosmetics, paint: TextPaint): Boolean =
            original.color == style.color && original.color2 == style.color2 && sameMetrics(style, paint)

        fun recolorPreview(style: UserCosmetics, layout: Layout): Boolean {
            if (style.uid != original.uid || !sameMetrics(style, layout.paint)) return false
            if (original.nameColor != style.nameColor || original.nameColor2 != style.nameColor2) {
                gradient = nameGradient(style) { layout.getLineWidth(0) }
                original = style
            }
            return true
        }

        override fun updateMeasureState(paint: TextPaint) {
            if (face != null) paint.typeface = face
        }

        override fun updateDrawState(paint: TextPaint) {
            updateMeasureState(paint)
            val color = original.nameColor
            if (color != 0) {
                val alpha = paint.alpha
                paint.color = color
                paint.shader = gradient
                paint.alpha = alpha
            }
        }
    }

    /** The draft's single-line layout belongs only to the picker. Never mutate a shared chat layout. */
    @JvmStatic fun recolorPreview(layout: Layout?, style: UserCosmetics): Boolean {
        if (layout == null || layout.lineCount != 1) return false
        val text = layout.text as? Spanned ?: return false
        val span = text.getSpans(0, text.length, NameSpan::class.java).singleOrNull() ?: return false
        return span.recolorPreview(style, layout)
    }

    private val scratchMetricsPaint = ThreadLocal.withInitial { TextPaint() }

    private inline fun nameGradient(style: UserCosmetics, width: () -> Float): Shader? {
        val end = style.nameColor2
        if (end == 0 || style.nameColor == end) return null
        return LinearGradient(0f, 0f, width().coerceAtLeast(1f), 0f, style.nameColor, end, Shader.TileMode.CLAMP)
    }

    /** A span isolates the sender's style from bot attribution, badges, other cells and shared Theme paints. */
    @JvmStatic @JvmOverloads
    fun styledName(text: CharSequence, cosmetics: UserCosmetics?, paint: TextPaint, maxWidth: Int,
                   face: Typeface? = nameTypeface(cosmetics)): CharSequence {
        if (cosmetics == null || text.isEmpty()) return text
        if (face == null && cosmetics.nameColor == 0) return text
        val gradient = nameGradient(cosmetics) {
            val metrics = scratchMetricsPaint.get()!!
            metrics.set(paint)
            if (face != null) metrics.typeface = face
            minOf(Layout.getDesiredWidth(text, metrics), maxWidth.toFloat())
        }
        return SpannableString(text).apply {
            setSpan(NameSpan(face, gradient, cosmetics, paint.textSize, paint.typeface), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    @JvmStatic
    fun applyToTextView(view: TextView, data: UserCosmetics, fallbackColor: Int, fallbackTypeface: Typeface) {
        val face = nameTypeface(data) ?: fallbackTypeface
        if (view.typeface !== face) view.typeface = face
        if (view.currentTextColor != fallbackColor) view.setTextColor(fallbackColor)
        val source = view.text
        val previous = (source as? Spanned)?.getSpans(0, source.length, NameSpan::class.java)
        val name = if (previous.isNullOrEmpty()) source else SpannableString(source).apply {
            for (span in previous) removeSpan(span)
        }
        val plain = name?.toString().orEmpty()
        val hasGradient = data.nameColor != 0 && data.nameColor2 != 0 && data.nameColor != data.nameColor2 && plain.isNotEmpty()
        if (hasGradient) {
            // Paint directly on TextView.paint so SingleLine/BoringLayout/Gravity.CENTER always show the gradient.
            val width = Layout.getDesiredWidth(plain, view.paint).coerceAtLeast(1f)
            view.paint.shader = LinearGradient(0f, 0f, width, 0f, data.nameColor, data.nameColor2, Shader.TileMode.CLAMP)
            view.setTextColor(data.nameColor)
            if (source !== name) view.text = name
            view.invalidate()
        } else {
            if (view.paint.shader != null) view.paint.shader = null
            if (data.nameColor != 0) view.setTextColor(data.nameColor)
            val styled = styledName(name, data, view.paint, Int.MAX_VALUE)
            if (styled !== source) view.text = styled
            view.invalidate()
        }
    }
}
