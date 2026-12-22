package me.s0nd3r.rustgram.cosmetics

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.widget.TextView
import me.s0nd3r.rustgram.core.RustFontController
import org.telegram.messenger.ApplicationLoader
import org.telegram.ui.ActionBar.Theme
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-Unicode, Cyrillic-safe Discord-style nickname fonts & gradient/solid color helper.
 * Caches Typefaces and LinearGradients so draw/bind never allocate per frame.
 */
object RustNameStyleHelper {

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val HEX_RE = Regex("^#[0-9A-Fa-f]{6}$")

    @JvmStatic
    fun parseHexOrNull(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        val norm = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
        if (!HEX_RE.matches(norm)) return null
        return try {
            Color.parseColor(norm)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun normalizeHex(raw: String?): String {
        val color = parseHexOrNull(raw) ?: return ""
        return String.format("#%06X", 0xFFFFFF and color)
    }

    /**
     * Resolves a Cyrillic-supporting Typeface from bundled app assets.
     * Never uses Unicode math-alphanumeric replacements.
     */
    @JvmStatic
    fun resolveTypeface(fontId: String?): Typeface? {
        val key = fontId?.trim().orEmpty()
        if (key.isEmpty() || key == "default") return null
        typefaceCache[key]?.let { return it }

        val ctx = ApplicationLoader.applicationContext ?: return null
        val assetPath = when (key) {
            "geologica" -> "fonts/geologica.ttf"
            "comfortaa" -> "fonts/comfortaa.ttf"
            "console" -> "fonts/console.ttf"
            "google_sans" -> "fonts/google_sans.ttf"
            "unbounded" -> "fonts/unbounded.ttf"
            "minecraft" -> "fonts/minecraft_bold.ttf"
            "lora" -> "fonts/lora.ttf"
            "handwriting" -> "fonts/handwriting.ttf"
            // Close Cyrillic-safe bundled matches for Discord-style display fonts until hot-loaded.
            "gg_sans" -> "fonts/gilroy_extrabold.ttf"
            "syne" -> "fonts/rextrabold.ttf"
            else -> return null
        }

        val built = try {
            Typeface.createFromAsset(ctx.assets, assetPath)
        } catch (_: Throwable) {
            RustFontController.getBoldTypefaceOrNull()
        }
        if (built != null) {
            typefaceCache[key] = built
        }
        return built
    }

    @JvmStatic
    fun applyToTextView(
        tv: TextView?,
        fontId: String?,
        color1Hex: String?,
        color2Hex: String?,
        fallbackColor: Int,
        fallbackTypeface: Typeface? = null
    ) {
        if (tv == null) return
        val tf = resolveTypeface(fontId) ?: fallbackTypeface
        if (tf != null && tv.typeface !== tf) {
            tv.typeface = tf
        }
        val c1 = parseHexOrNull(color1Hex)
        val c2 = parseHexOrNull(color2Hex)
        val paint = tv.paint
        if (c1 != null && c2 != null && c1 != c2) {
            val width = maxOf(tv.width.toFloat(), paint.measureText(tv.text?.toString().orEmpty()), 1f)
            paint.shader = LinearGradient(
                0f, 0f, width, 0f,
                intArrayOf(c1, c2),
                null,
                Shader.TileMode.CLAMP
            )
            tv.setTextColor(c1)
        } else if (c1 != null) {
            paint.shader = null
            tv.setTextColor(c1)
        } else {
            paint.shader = null
            tv.setTextColor(fallbackColor)
        }
        tv.invalidate()
    }

    @JvmStatic
    fun applyToTextPaint(paint: TextPaint, cosmetics: UserCosmetics?, width: Float, fallbackColor: Int) {
        if (cosmetics == null) {
            paint.shader = null
            paint.color = fallbackColor
            return
        }
        resolveTypeface(cosmetics.font)?.let { paint.typeface = it }
        val c1 = parseHexOrNull(cosmetics.color)
        val c2 = parseHexOrNull(cosmetics.color2)
        if (c1 != null && c2 != null && c1 != c2) {
            paint.shader = LinearGradient(
                0f, 0f, maxOf(width, 1f), 0f,
                intArrayOf(c1, c2),
                null,
                Shader.TileMode.CLAMP
            )
            paint.color = c1
        } else if (c1 != null) {
            paint.shader = null
            paint.color = c1
        } else {
            paint.shader = null
            paint.color = fallbackColor
        }
    }

    @JvmStatic
    fun isDarkTheme(): Boolean = Theme.isCurrentThemeDark()
}
