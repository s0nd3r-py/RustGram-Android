package me.s0nd3r.rustgram.ui.styles

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.content.Context
import android.content.res.Configuration
import androidx.core.graphics.ColorUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader`r`nimport me.s0nd3r.rustgram.design.MiuixTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * View-layer architecture mirroring compose-miuix-ui/miuix (top.yukonga.miuix.kmp):
 * - ColorSchemeMode (System, Light, Dark, MonetSystem, MonetLight, MonetDark)
 * - MiuixColors (exact upstream Colors.kt tokens)
 * - MiuixSquircle (G2-continuous superellipse Path builder with thread-local cache)
 * - MiuixCardDrawable & MiuixTopBarSpec
 */
enum class ColorSchemeMode {
    System,
    Light,
    Dark,
    MonetSystem,
    MonetLight,
    MonetDark
}

data class MiuixColors(
    val primary: Int,
    val onPrimary: Int,
    val primaryVariant: Int,
    val onPrimaryVariant: Int,
    val error: Int,
    val onError: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val background: Int,
    val onBackground: Int,
    val surface: Int,
    val onSurface: Int,
    val onSurfaceSecondary: Int,
    val onSurfaceVariantSummary: Int,
    val onSurfaceVariantActions: Int,
    val disabledOnSurface: Int,
    val surfaceContainer: Int,
    val onSurfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val outline: Int,
    val dividerLine: Int,
    val sliderBackground: Int
)

object MiuixThemeController {

    const val DEFAULT_KEY_COLOR = 0xFF3482FF.toInt()
    const val DEFAULT_DARK_KEY_COLOR = 0xFF277AF7.toInt()

    // Spring parameters mirroring miuix Switch.kt folmeSpring(damping = 0.6f, response = 0.346f)
    const val THUMB_SPRING_DAMPING = 0.6f
    const val THUMB_SPRING_STIFFNESS = 330f
    const val CARD_CORNER_RADIUS_DP = MiuixTokens.CARD.toFloat()
    const val LARGE_CARD_CORNER_RADIUS_DP = MiuixTokens.CARD_LARGE.toFloat()
    const val TOP_APP_BAR_HEIGHT_DP = MiuixTokens.TOP_APP_BAR.toFloat()

    @JvmStatic
    fun lightColorScheme(keyColor: Int = DEFAULT_KEY_COLOR): MiuixColors {
        val tertiary = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), keyColor, 0.10f)
        return MiuixColors(
            primary = keyColor,
            onPrimary = 0xFFFFFFFF.toInt(),
            primaryVariant = keyColor,
            onPrimaryVariant = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), keyColor, 0.32f),
            error = 0xFFE94634.toInt(),
            onError = 0xFFFFFFFF.toInt(),
            secondary = 0xFFE6E6E6.toInt(),
            onSecondary = 0xFFFFFFFF.toInt(),
            secondaryContainer = 0xFFF0F0F0.toInt(),
            onSecondaryContainer = 0xFFA9A9A9.toInt(),
            tertiaryContainer = tertiary,
            onTertiaryContainer = keyColor,
            background = 0xFFFFFFFF.toInt(),
            onBackground = 0xFF000000.toInt(),
            surface = 0xFFF7F7F7.toInt(),
            onSurface = 0xFF000000.toInt(),
            onSurfaceSecondary = 0xCC000000.toInt(),
            onSurfaceVariantSummary = 0x99000000.toInt(),
            onSurfaceVariantActions = 0x66000000.toInt(),
            disabledOnSurface = 0xFFB2B2B2.toInt(),
            surfaceContainer = 0xFFFFFFFF.toInt(),
            onSurfaceContainer = 0xFF000000.toInt(),
            surfaceContainerHigh = 0xFFF0F0F0.toInt(),
            surfaceContainerHighest = 0xFFE8E8E8.toInt(),
            outline = 0xFFD9D9D9.toInt(),
            dividerLine = 0xFFE0E0E0.toInt(),
            sliderBackground = 0x0F000000
        )
    }

    @JvmStatic
    fun darkColorScheme(keyColor: Int = DEFAULT_DARK_KEY_COLOR): MiuixColors {
        val tertiary = ColorUtils.blendARGB(0xFF242424.toInt(), keyColor, 0.22f)
        return MiuixColors(
            primary = keyColor,
            onPrimary = 0xFFFFFFFF.toInt(),
            primaryVariant = ColorUtils.blendARGB(keyColor, 0xFF000000.toInt(), 0.12f),
            onPrimaryVariant = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), keyColor, 0.42f),
            error = 0xFFF12522.toInt(),
            onError = 0xFFFFFFFF.toInt(),
            secondary = 0xFF505050.toInt(),
            onSecondary = 0xFFFFFFFF.toInt(),
            secondaryContainer = 0xFF434343.toInt(),
            onSecondaryContainer = 0xFF7C7C7C.toInt(),
            tertiaryContainer = tertiary,
            onTertiaryContainer = keyColor,
            background = 0xFF242424.toInt(),
            onBackground = 0xE6FFFFFF.toInt(),
            surface = 0xFF000000.toInt(),
            onSurface = 0xFFF2F2F2.toInt(),
            onSurfaceSecondary = 0xCCFFFFFF.toInt(),
            onSurfaceVariantSummary = 0x80FFFFFF.toInt(),
            onSurfaceVariantActions = 0x66FFFFFF.toInt(),
            disabledOnSurface = 0xFF666666.toInt(),
            surfaceContainer = 0xFF242424.toInt(),
            onSurfaceContainer = 0xE6FFFFFF.toInt(),
            surfaceContainerHigh = 0xFF292929.toInt(),
            surfaceContainerHighest = 0xFF2D2D2D.toInt(),
            outline = 0xFF404040.toInt(),
            dividerLine = 0xFF393939.toInt(),
            sliderBackground = 0x26FFFFFF
        )
    }

    @JvmStatic
    fun resolve(mode: ColorSchemeMode, keyColor: Int = 0, context: Context? = ApplicationLoader.applicationContext): MiuixColors {
        val isDark = when (mode) {
            ColorSchemeMode.Dark, ColorSchemeMode.MonetDark -> true
            ColorSchemeMode.Light, ColorSchemeMode.MonetLight -> false
            ColorSchemeMode.System, ColorSchemeMode.MonetSystem -> {
                val cfg = context?.resources?.configuration
                ((cfg?.uiMode ?: 0) and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
        }
        val useMonet = mode == ColorSchemeMode.MonetSystem || mode == ColorSchemeMode.MonetLight || mode == ColorSchemeMode.MonetDark
        val accent = if (keyColor != 0) {
            keyColor
        } else if (useMonet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context != null) {
            try {
                context.getColor(
                    if (isDark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
                )
            } catch (_: Throwable) {
                if (isDark) DEFAULT_DARK_KEY_COLOR else DEFAULT_KEY_COLOR
            }
        } else {
            if (isDark) DEFAULT_DARK_KEY_COLOR else DEFAULT_KEY_COLOR
        }
        return if (isDark) darkColorScheme(accent) else lightColorScheme(accent)
    }
}

/**
 * Mathematically continuous G2-style superellipse (Squircle) path generator.
 * Zero per-frame heap allocations via thread-local scratch path.
 */
object MiuixSquircle {

    private const val SQUIRCLE_EXP = 0.42 // Smooth HyperOS/iOS continuous curvature feel
    private const val CORNER_STEPS = 12

    private val scratchPath = object : ThreadLocal<Path>() {
        override fun initialValue(): Path = Path()
    }

    @JvmStatic
    fun buildPath(out: Path, rect: RectF, topRadius: Float, bottomRadius: Float) {
        out.rewind()
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f) return
        val maxR = minOf(w, h) * 0.5f
        val tr = topRadius.coerceIn(0f, maxR)
        val br = bottomRadius.coerceIn(0f, maxR)
        if (tr <= 0.5f && br <= 0.5f) {
            out.addRect(rect, Path.Direction.CW)
            return
        }

        // Top-left corner
        val l = rect.left
        val t = rect.top
        val r = rect.right
        val b = rect.bottom

        out.moveTo(l + tr * 1.15f, t)
        out.lineTo(r - tr * 1.15f, t)
        // Top-right superellipse arc
        appendCorner(out, r - tr, t + tr, tr, -PI / 2.0, 0.0)
        out.lineTo(r, b - br * 1.15f)
        // Bottom-right superellipse arc
        appendCorner(out, r - br, b - br, br, 0.0, PI / 2.0)
        out.lineTo(l + br * 1.15f, b)
        // Bottom-left superellipse arc
        appendCorner(out, l + br, b - br, br, PI / 2.0, PI)
        out.lineTo(l, t + tr * 1.15f)
        // Top-left superellipse arc
        appendCorner(out, l + tr, t + tr, tr, PI, 1.5 * PI)
        out.close()
    }

    private fun appendCorner(out: Path, cx: Float, cy: Float, radius: Float, startRad: Double, endRad: Double) {
        if (radius <= 0.5f) {
            out.lineTo(cx, cy)
            return
        }
        val step = (endRad - startRad) / CORNER_STEPS
        for (i in 0..CORNER_STEPS) {
            val angle = startRad + step * i
            val ca = cos(angle)
            val sa = sin(angle)
            val x = cx + radius * signPow(ca, SQUIRCLE_EXP)
            val y = cy + radius * signPow(sa, SQUIRCLE_EXP)
            out.lineTo(x, y)
        }
    }

    private fun signPow(v: Double, exp: Double): Float {
        val s = if (v < 0.0) -1.0 else 1.0
        return (s * abs(v).pow(exp)).toFloat()
    }

    @JvmStatic
    fun drawSquircle(canvas: Canvas, rect: RectF, topRadius: Float, bottomRadius: Float, paint: Paint) {
        val path = scratchPath.get() ?: Path()
        buildPath(path, rect, topRadius, bottomRadius)
        canvas.drawPath(path, paint)
    }
}

class MiuixCardDrawable(
    var fillColor: Int,
    var cornerRadiusPx: Float = AndroidUtilities.dp(MiuixThemeController.CARD_CORNER_RADIUS_DP).toFloat()
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rectF = RectF()
    private val path = Path()
    private var pathDirty = true

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rectF.set(bounds)
        pathDirty = true
    }

    override fun draw(canvas: Canvas) {
        if (pathDirty) {
            MiuixSquircle.buildPath(path, rectF, cornerRadiusPx, cornerRadiusPx)
            pathDirty = false
        }
        paint.color = fillColor
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
