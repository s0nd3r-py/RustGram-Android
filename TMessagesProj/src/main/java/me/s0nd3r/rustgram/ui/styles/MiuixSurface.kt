// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0
// Adapted from MIUIX 7073c7f3 for Android Canvas and reusable native paths.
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
import org.telegram.messenger.ApplicationLoader
import me.s0nd3r.rustgram.design.MiuixTokens
import com.materialkolor.palettes.TonalPalette
import kotlin.math.abs
import kotlin.math.expm1
import kotlin.math.ln1p
import kotlin.math.pow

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
    val errorContainer: Int,
    val onErrorContainer: Int,
    val disabledPrimary: Int,
    val disabledOnPrimary: Int,
    val disabledPrimaryButton: Int,
    val disabledOnPrimaryButton: Int,
    val disabledPrimarySlider: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryVariant: Int,
    val onSecondaryVariant: Int,
    val disabledSecondary: Int,
    val disabledOnSecondary: Int,
    val disabledSecondaryVariant: Int,
    val disabledOnSecondaryVariant: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val secondaryContainerVariant: Int,
    val onSecondaryContainerVariant: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val tertiaryContainerVariant: Int,
    val background: Int,
    val onBackground: Int,
    val onBackgroundVariant: Int,
    val surface: Int,
    val onSurface: Int,
    val surfaceVariant: Int,
    val onSurfaceSecondary: Int,
    val onSurfaceVariantSummary: Int,
    val onSurfaceVariantActions: Int,
    val disabledOnSurface: Int,
    val surfaceContainer: Int,
    val onSurfaceContainer: Int,
    val onSurfaceContainerVariant: Int,
    val surfaceContainerHigh: Int,
    val onSurfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val onSurfaceContainerHighest: Int,
    val outline: Int,
    val dividerLine: Int,
    val windowDimming: Int,
    val sliderKeyPoint: Int,
    val sliderKeyPointForeground: Int,
    val sliderBackground: Int,
    val dynamic: Boolean = false,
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
    fun lightColorScheme(keyColor: Int = DEFAULT_KEY_COLOR): MiuixColors = MiuixColors(
        primary = if (keyColor == DEFAULT_KEY_COLOR) 0xFF1D6CE6.toInt() else keyColor,
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryVariant = if (keyColor == DEFAULT_KEY_COLOR) 0xFF1D6CE6.toInt() else keyColor,
        onPrimaryVariant = if (keyColor == DEFAULT_KEY_COLOR) 0xFFFFFFFF.toInt() else ColorUtils.blendARGB(0xFFFFFFFF.toInt(), keyColor, 0.25f),
        error = 0xFFC62828.toInt(),
        onError = 0xFFFFFFFF.toInt(),
        errorContainer = 0xFFFDF6F4.toInt(),
        onErrorContainer = 0xFF410002.toInt(),
        disabledPrimary = 0xFFC2D9FF.toInt(),
        disabledOnPrimary = 0xFF3E5A8A.toInt(),
        disabledPrimaryButton = 0xFFC2D9FF.toInt(),
        disabledOnPrimaryButton = 0xFF3E5A8A.toInt(),
        disabledPrimarySlider = 0xFFB8CFF5.toInt(),
        primaryContainer = 0xFF2874E8.toInt(),
        onPrimaryContainer = 0xFFFFFFFF.toInt(),
        secondary = 0xFFE6E6E6.toInt(),
        onSecondary = 0xFF1F1F1F.toInt(),
        secondaryVariant = 0xFFF0F0F0.toInt(),
        onSecondaryVariant = 0xFF303030.toInt(),
        disabledSecondary = 0xFFF0F0F0.toInt(),
        disabledOnSecondary = 0xFF6B6B6B.toInt(),
        disabledSecondaryVariant = 0xFFF2F2F2.toInt(),
        disabledOnSecondaryVariant = 0xFF6B6B6B.toInt(),
        secondaryContainer = 0xFFF0F0F0.toInt(),
        onSecondaryContainer = 0xFF474747.toInt(),
        secondaryContainerVariant = 0xFFF0F0F0.toInt(),
        onSecondaryContainerVariant = 0xFF474747.toInt(),
        tertiaryContainer = if (keyColor == DEFAULT_KEY_COLOR) 0xFFEAF2FF.toInt() else ColorUtils.blendARGB(0xFFFFFFFF.toInt(), keyColor, 0.10f),
        onTertiaryContainer = if (keyColor == DEFAULT_KEY_COLOR) 0xFF1D6CE6.toInt() else keyColor,
        tertiaryContainerVariant = 0xFFEAF2FF.toInt(),
        background = 0xFFFFFFFF.toInt(),
        onBackground = 0xFF000000.toInt(),
        onBackgroundVariant = 0xFF565E78.toInt(),
        surface = 0xFFF7F7F7.toInt(),
        onSurface = 0xFF000000.toInt(),
        surfaceVariant = 0xFFFFFFFF.toInt(),
        onSurfaceSecondary = 0xCC000000.toInt(),
        onSurfaceVariantSummary = 0xB3000000.toInt(),
        onSurfaceVariantActions = 0x8C000000.toInt(),
        disabledOnSurface = 0xFF767676.toInt(),
        surfaceContainer = 0xFFFFFFFF.toInt(),
        onSurfaceContainer = 0xFF000000.toInt(),
        onSurfaceContainerVariant = 0xFF5F5F5F.toInt(),
        surfaceContainerHigh = 0xFFF0F0F0.toInt(),
        onSurfaceContainerHigh = 0xFF4D4D4D.toInt(),
        surfaceContainerHighest = 0xFFE8E8E8.toInt(),
        onSurfaceContainerHighest = 0xFF000000.toInt(),
        outline = 0xFFD9D9D9.toInt(),
        dividerLine = 0xFFE0E0E0.toInt(),
        windowDimming = 0x4D000000,
        sliderKeyPoint = 0x4DA3B3CD.toInt(),
        sliderKeyPointForeground = 0xFF6EB5FF.toInt(),
        sliderBackground = 0x0F000000.toInt(),
    )

    @JvmStatic
    fun darkColorScheme(keyColor: Int = DEFAULT_DARK_KEY_COLOR): MiuixColors = MiuixColors(
        primary = if (keyColor == DEFAULT_DARK_KEY_COLOR) 0xFF1A6CE0.toInt() else keyColor,
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryVariant = if (keyColor == DEFAULT_DARK_KEY_COLOR) 0xFF1465CC.toInt() else keyColor,
        onPrimaryVariant = if (keyColor == DEFAULT_DARK_KEY_COLOR) 0xFFFFFFFF.toInt() else ColorUtils.blendARGB(0xFFFFFFFF.toInt(), keyColor, 0.25f),
        error = 0xFFD92623.toInt(),
        onError = 0xFFFFFFFF.toInt(),
        errorContainer = 0xFF2E0603.toInt(),
        onErrorContainer = 0xFFFFDAD6.toInt(),
        disabledPrimary = 0xFF253E64.toInt(),
        disabledOnPrimary = 0xFF9DB0CC.toInt(),
        disabledPrimaryButton = 0xFF253E64.toInt(),
        disabledOnPrimaryButton = 0xFF9DB0CC.toInt(),
        disabledPrimarySlider = 0xFF44587C.toInt(),
        primaryContainer = 0xFF1E6FB8.toInt(),
        onPrimaryContainer = 0xFFFFFFFF.toInt(),
        secondary = 0xFF505050.toInt(),
        onSecondary = 0xFFFFFFFF.toInt(),
        secondaryVariant = 0xFF434343.toInt(),
        onSecondaryVariant = 0xFFE6E6E6.toInt(),
        disabledSecondary = 0xFF3F3F3F.toInt(),
        disabledOnSecondary = 0xFFA3A3A3.toInt(),
        disabledSecondaryVariant = 0xFF404040.toInt(),
        disabledOnSecondaryVariant = 0xFFA3A3A3.toInt(),
        secondaryContainer = 0xFF434343.toInt(),
        onSecondaryContainer = 0xFFD1D1D1.toInt(),
        secondaryContainerVariant = 0xFF4F4F4F.toInt(),
        onSecondaryContainerVariant = 0xFFD4D4D4.toInt(),
        tertiaryContainer = if (keyColor == DEFAULT_DARK_KEY_COLOR) 0xFF2B3B54.toInt() else ColorUtils.blendARGB(0xFF242424.toInt(), keyColor, 0.22f),
        onTertiaryContainer = if (keyColor == DEFAULT_DARK_KEY_COLOR) 0xFF6AA6FF.toInt() else keyColor,
        tertiaryContainerVariant = 0xFF505050.toInt(),
        background = 0xFF242424.toInt(),
        onBackground = 0xE6FFFFFF.toInt(),
        onBackgroundVariant = 0xFF98A0BA.toInt(),
        surface = 0xFF000000.toInt(),
        onSurface = 0xFFF2F2F2.toInt(),
        surfaceVariant = 0xFF242424.toInt(),
        onSurfaceSecondary = 0xCCFFFFFF.toInt(),
        onSurfaceVariantSummary = 0x99FFFFFF.toInt(),
        onSurfaceVariantActions = 0x80FFFFFF.toInt(),
        disabledOnSurface = 0xFF8A8A8A.toInt(),
        surfaceContainer = 0xFF242424.toInt(),
        onSurfaceContainer = 0xE6FFFFFF.toInt(),
        onSurfaceContainerVariant = 0xFFA6A6A6.toInt(),
        surfaceContainerHigh = 0xFF292929.toInt(),
        onSurfaceContainerHigh = 0xFFA8A8A8.toInt(),
        surfaceContainerHighest = 0xFF2D2D2D.toInt(),
        onSurfaceContainerHighest = 0xFFE9E9E9.toInt(),
        outline = 0xFF404040.toInt(),
        dividerLine = 0xFF393939.toInt(),
        windowDimming = 0x99000000.toInt(),
        sliderKeyPoint = 0x4D7A8AA6.toInt(),
        sliderKeyPointForeground = 0xFF7CB9FF.toInt(),
        sliderBackground = 0x26FFFFFF.toInt(),
    )

    private fun Int.withAlpha(alpha: Float): Int =
        ColorUtils.setAlphaComponent(this, (alpha * 255f + 0.5f).toInt())

    private fun monetColors(
        primaryPalette: TonalPalette,
        secondaryPalette: TonalPalette,
        tertiaryPalette: TonalPalette,
        neutralPalette: TonalPalette,
        neutralVariantPalette: TonalPalette,
        errorPalette: TonalPalette,
        dark: Boolean,
    ): MiuixColors {
        fun TonalPalette.color(light: Int, darkTone: Int): Int = tone(if (dark) darkTone else light)

        val primary = primaryPalette.color(42, 78)
        val onPrimary = primaryPalette.color(100, 14)
        val disabledPrimary = neutralPalette.color(90, 24)
        val disabledForeground = neutralPalette.color(72, 43)
        val onSurface = neutralPalette.color(10, 94)
        val surfaceContainer = neutralPalette.color(94, 15)
        val surfaceContainerHigh = neutralPalette.color(92, 17)
        val surfaceContainerHighest = neutralPalette.color(87, 22)
        val onSurfaceVariant = neutralVariantPalette.color(42, 77)

        return MiuixColors(
            primary = primary,
            onPrimary = onPrimary,
            primaryVariant = primaryPalette.color(36, 85),
            onPrimaryVariant = onPrimary,
            error = errorPalette.color(40, 80),
            onError = errorPalette.color(100, 20),
            errorContainer = errorPalette.color(92, 28),
            onErrorContainer = errorPalette.color(15, 94),
            disabledPrimary = disabledPrimary,
            disabledOnPrimary = disabledForeground,
            disabledPrimaryButton = disabledPrimary,
            disabledOnPrimaryButton = disabledForeground,
            disabledPrimarySlider = neutralPalette.color(83, 32),
            primaryContainer = primaryPalette.color(90, 32),
            onPrimaryContainer = primaryPalette.color(15, 94),
            secondary = neutralVariantPalette.color(88, 32),
            onSecondary = neutralVariantPalette.color(47, 78),
            secondaryVariant = surfaceContainerHigh,
            onSecondaryVariant = onSurface,
            disabledSecondary = neutralPalette.color(91, 21),
            disabledOnSecondary = disabledForeground,
            disabledSecondaryVariant = neutralPalette.color(95, 14),
            disabledOnSecondaryVariant = disabledForeground,
            secondaryContainer = neutralPalette.color(90, 25),
            onSecondaryContainer = neutralPalette.color(68, 50),
            secondaryContainerVariant = secondaryPalette.color(86, 35),
            onSecondaryContainerVariant = secondaryPalette.color(25, 90),
            tertiaryContainer = tertiaryPalette.color(91, 29),
            onTertiaryContainer = tertiaryPalette.color(22, 91),
            tertiaryContainerVariant = tertiaryPalette.color(86, 35),
            background = neutralPalette.color(98, 6),
            onBackground = onSurface,
            onBackgroundVariant = primary,
            surface = neutralPalette.color(97, 7),
            onSurface = onSurface,
            surfaceVariant = neutralPalette.color(89, 9),
            onSurfaceSecondary = onSurface.withAlpha(0.8f),
            onSurfaceVariantSummary = onSurface.withAlpha(0.65f),
            onSurfaceVariantActions = onSurface.withAlpha(0.45f),
            disabledOnSurface = disabledForeground,
            surfaceContainer = surfaceContainer,
            onSurfaceContainer = onSurface,
            onSurfaceContainerVariant = onSurfaceVariant,
            surfaceContainerHigh = surfaceContainerHigh,
            onSurfaceContainerHigh = onSurfaceVariant,
            surfaceContainerHighest = surfaceContainerHighest,
            onSurfaceContainerHighest = onSurface,
            outline = neutralVariantPalette.color(54, 57),
            dividerLine = neutralPalette.color(83, 25),
            windowDimming = 0xFF000000.toInt().withAlpha(if (dark) 0.6f else 0.3f),
            sliderKeyPoint = neutralVariantPalette.color(65, 55).withAlpha(0.3f),
            sliderKeyPointForeground = primaryPalette.color(70, 62),
            sliderBackground = onSurface.withAlpha(if (dark) 0.15f else 0.06f),
            dynamic = true,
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
        if (useMonet && context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                fun palette(id: Int) = TonalPalette.fromInt(context.getColor(id))
                return monetColors(
                    if (keyColor != 0) TonalPalette.fromInt(keyColor) else palette(android.R.color.system_accent1_500),
                    palette(android.R.color.system_accent2_500),
                    palette(android.R.color.system_accent3_500),
                    palette(android.R.color.system_neutral1_500),
                    palette(android.R.color.system_neutral2_500),
                    TonalPalette.fromHueAndChroma(25.0, 84.0),
                    isDark,
                )
            } catch (_: android.content.res.Resources.NotFoundException) {
                // Some vendor builds omit one or more system color resources.
            }
        }
        val accent = if (keyColor != 0) keyColor else if (isDark) DEFAULT_DARK_KEY_COLOR else DEFAULT_KEY_COLOR
        return if (isDark) darkColorScheme(accent) else lightColorScheme(accent)
    }
}

/** Six cubic segments per corner, with independent smoothing on constrained axes. */
object MiuixSquircle {
    private val scratch = object : ThreadLocal<SquirclePathScratch>() {
        override fun initialValue() = SquirclePathScratch()
    }
    private val reusablePath = object : ThreadLocal<Path>() {
        override fun initialValue() = Path()
    }
    private val defaultSmoothing = smoothingForScale(MiuixTokens.SQUIRCLE_EXTENSION)

    private fun span(radius: Float, half: Float) =
        minOf(radius * MiuixTokens.SQUIRCLE_EXTENSION, radius + (half - radius) * 0.5f)

    @JvmStatic
    fun buildPath(out: Path, rect: RectF, topRadius: Float, bottomRadius: Float) {
        out.rewind()
        val hw = rect.width() * 0.5f
        val hh = rect.height() * 0.5f
        if (!(hw > 0f && hh > 0f && hw.isFinite() && hh.isFinite())) return
        val limit = minOf(hw, hh)
        val top = if (topRadius > 0f) minOf(topRadius, limit) else 0f
        val bottom = if (bottomRadius > 0f) minOf(bottomRadius, limit) else 0f
        if (top == 0f && bottom == 0f) {
            out.addRect(rect, Path.Direction.CW)
            return
        }
        val tmp = checkNotNull(scratch.get())
        val l = rect.left
        val t = rect.top
        val r = rect.right
        val b = rect.bottom
        out.moveTo(l + span(top, hw), t)
        out.lineTo(r - span(top, hw), t)
        out.addCorner(top, hw, hh, r, t, -1f, 1f, true, tmp)
        out.lineTo(r, b - span(bottom, hh))
        out.addCorner(bottom, hw, hh, r, b, -1f, -1f, false, tmp)
        out.lineTo(l + span(bottom, hw), b)
        out.addCorner(bottom, hw, hh, l, b, 1f, -1f, true, tmp)
        out.lineTo(l, t + span(top, hh))
        out.addCorner(top, hw, hh, l, t, 1f, 1f, false, tmp)
        out.close()
    }

    @JvmStatic
    fun drawSquircle(canvas: Canvas, rect: RectF, topRadius: Float, bottomRadius: Float, paint: Paint) {
        val path = checkNotNull(reusablePath.get())
        buildPath(path, rect, topRadius, bottomRadius)
        canvas.drawPath(path, paint)
    }

    private const val CIRCULAR_DIAGONAL_INSET = 0.29289323f

    private const val LN_HALF = -0.6931472f
    private const val HALF_CORNER_SEGMENTS = 3
    private const val HALF_CORNER_POINT_COUNT = HALF_CORNER_SEGMENTS * 3 + 1
    private const val CORNER_POINT_COUNT = HALF_CORNER_SEGMENTS * 2 * 3 + 1
    private const val ANCHOR_COUNT = HALF_CORNER_SEGMENTS * 2 + 1
    private const val FLOAT_ULP_SCALE = 1.1920929e-7f
    private const val FLOAT_MIN_NORMAL = 1.1754944e-38f

    /**
     * Reusable scratch buffers and last-used normalized `(unitX, unitY)` corner contour so repeated
     * main-thread `addSquircleRect` calls allocate 0 bytes and skip transcendental math across matching
     * corners and animation frames.
     */
    private class SquirclePathScratch {
        val px = FloatArray(CORNER_POINT_COUNT)
        val py = FloatArray(CORNER_POINT_COUNT)
        val hull = IntArray(CORNER_POINT_COUNT)
        val unitX = FloatArray(CORNER_POINT_COUNT)
        val unitY = FloatArray(CORNER_POINT_COUNT)
        var cachedSmoothingX = Float.NaN
        var cachedSmoothingY = Float.NaN

        fun ensureUnitCorner(smoothingX: Float, smoothingY: Float) {
            if (smoothingX == cachedSmoothingX && smoothingY == cachedSmoothingY) return
            val ex = 2f + smoothingX
            val ey = 2f + smoothingY
            val midInsetX = -expm1(LN_HALF / ex)
            val midInsetY = if (smoothingX == smoothingY) midInsetX else -expm1(LN_HALF / ey)

            writeUnitCornerHalf(
                smoothing = smoothingX,
                exponent = ex,
                otherExponent = ey,
                end = 1f - midInsetX,
                midInset = midInsetX,
                otherMidInset = midInsetY,
                forward = true,
                unitX = unitX,
                unitY = unitY,
            )
            if (smoothingX == smoothingY) {
                for (i in 0 until HALF_CORNER_POINT_COUNT - 1) {
                    val mirror = CORNER_POINT_COUNT - 1 - i
                    unitX[mirror] = unitY[i]
                    unitY[mirror] = unitX[i]
                }
            } else {
                writeUnitCornerHalf(
                    smoothing = smoothingY,
                    exponent = ey,
                    otherExponent = ex,
                    end = 1f - midInsetY,
                    midInset = midInsetY,
                    otherMidInset = midInsetX,
                    forward = false,
                    unitX = unitX,
                    unitY = unitY,
                )
            }
            cachedSmoothingX = smoothingX
            cachedSmoothingY = smoothingY
        }
    }

    private fun smoothingForScale(scale: Float): Float = if (scale > 1f) {
        (LN_HALF / ln1p(-CIRCULAR_DIAGONAL_INSET / scale) - 2f).coerceAtLeast(0f)
    } else {
        0f
    }

    /**
     * Maps the cached normalized 6-cubic G1 contour onto the outer rectangle vertex `(ox, oy)` so
     * straight-edge endpoints experience zero cancellation, then projects sub-ULP Float32 rounding
     * jitter onto the clockwise convex hull required by Skia's zero-tolerance `Path.isConvex`.
     */
    private fun Path.addCorner(
        radius: Float,
        halfWidth: Float,
        halfHeight: Float,
        ox: Float,
        oy: Float,
        xSign: Float,
        ySign: Float,
        horizontalFirst: Boolean,
        scratch: SquirclePathScratch,
    ) {
        if (radius == 0f) return
        val x = span(radius, halfWidth)
        val y = span(radius, halfHeight)
        val sx = xSign * x
        val sy = ySign * y
        val desired = radius * MiuixTokens.SQUIRCLE_EXTENSION
        val smoothingX = if (x == desired) defaultSmoothing else smoothingForScale(x / radius)
        val smoothingY = when (y) {
            x -> smoothingX
            desired -> defaultSmoothing
            else -> smoothingForScale(y / radius)
        }
        scratch.ensureUnitCorner(smoothingX, smoothingY)
        val unitX = scratch.unitX
        val unitY = scratch.unitY
        val px = scratch.px
        val py = scratch.py
        if (horizontalFirst) {
            for (i in 0 until CORNER_POINT_COUNT) {
                px[i] = ox + sx * unitX[i]
                py[i] = oy + sy * unitY[i]
            }
        } else {
            for (i in 0 until CORNER_POINT_COUNT) {
                val src = CORNER_POINT_COUNT - 1 - i
                px[i] = ox + sx * unitX[src]
                py[i] = oy + sy * unitY[src]
            }
        }
        enforceConvexCorner(px, py, scratch.hull)
        for (i in 1 until CORNER_POINT_COUNT step 3) {
            cubicTo(px[i], py[i], px[i + 1], py[i + 1], px[i + 2], py[i + 2])
        }
    }

    /**
     * Evaluates one 45° normalized half-corner from its straight edge (`u = 0`) to the shared diagonal
     * midpoint into `(unitX, unitY)` ordered from the horizontal tangent `(1, 0)` to `(0, 1)`.
     */
    private fun writeUnitCornerHalf(
        smoothing: Float,
        exponent: Float,
        otherExponent: Float,
        end: Float,
        midInset: Float,
        otherMidInset: Float,
        forward: Boolean,
        unitX: FloatArray,
        unitY: FloatArray,
    ) {
        fun setUnit(halfIndex: Int, alongInset: Float, edgeInset: Float) {
            if (forward) {
                unitX[halfIndex] = alongInset
                unitY[halfIndex] = edgeInset
            } else {
                val target = CORNER_POINT_COUNT - 1 - halfIndex
                unitX[target] = edgeInset
                unitY[target] = alongInset
            }
        }

        setUnit(0, alongInset = 1f, edgeInset = 0f)
        var q = 0f
        var inset = 0f
        var slope = 0f
        for (step in 1..HALF_CORNER_SEGMENTS) {
            val isMid = step == HALF_CORNER_SEGMENTS
            val nextQ = if (isMid) end else end * (step.toFloat() / HALF_CORNER_SEGMENTS)
            val nextInset = if (isMid) otherMidInset else cornerInset(nextQ, exponent, otherExponent)
            val nextSlope = cornerInsetSlope(nextQ, nextInset, exponent, otherExponent)
            val u1: Float
            val d1: Float
            val u2: Float
            val d2: Float
            if (step == 1 && smoothing > 0f) {
                val joinU = if (nextSlope > 0f) (nextQ - nextInset / nextSlope).coerceIn(0f, nextQ) else nextQ * (2f / 3f)
                val midD = nextInset * 0.125f
                val exactMidU = if (midD > 0f) (-expm1(otherExponent * ln1p(-midD))).pow(1f / exponent) else 0f
                u1 = ((8f * exactMidU - nextQ) / 3f - joinU).coerceIn(0f, joinU)
                d1 = 0f
                u2 = joinU
                d2 = 0f
            } else {
                val handle = (nextQ - q) / 3f
                val apexU = if (nextSlope > slope) {
                    ((nextInset - inset + slope * q - nextSlope * nextQ) / (slope - nextSlope)).coerceIn(q, nextQ)
                } else {
                    (q + nextQ) * 0.5f
                }
                val h1 = minOf(handle, apexU - q)
                val h2 = minOf(handle, nextQ - apexU)
                u1 = q + h1
                d1 = (inset + h1 * slope).coerceIn(inset, nextInset)
                u2 = nextQ - h2
                d2 = (nextInset - h2 * nextSlope).coerceIn(inset, nextInset)
            }
            val base = (step - 1) * 3
            setUnit(base + 1, 1f - u1, d1)
            setUnit(base + 2, 1f - u2, d2)
            if (!isMid) {
                setUnit(base + 3, 1f - nextQ, nextInset)
            } else if (forward) {
                setUnit(base + 3, midInset, nextInset)
            }
            q = nextQ
            inset = nextInset
            slope = nextSlope
        }
    }

    /**
     * Repairs Float32 rounding at collinear G1 joins so every distinct consecutive triple turns strictly
     * clockwise (or stays collinear on an axis-aligned rectangle edge), guaranteeing `Path.isConvex`
     * across FMA and non-FMA pipelines while preserving corner anchors by adjusting neighboring handles.
     */
    private fun enforceConvexCorner(
        px: FloatArray,
        py: FloatArray,
        hull: IntArray,
    ) {
        val last = CORNER_POINT_COUNT - 1
        val xAsc = px[last] >= px[0]
        val yAsc = py[last] >= py[0]
        for (i in 1 until last) {
            px[i] = if (xAsc) px[i].coerceIn(px[i - 1], px[last]) else px[i].coerceIn(px[last], px[i - 1])
            py[i] = if (yAsc) py[i].coerceIn(py[i - 1], py[last]) else py[i].coerceIn(py[last], py[i - 1])
        }

        enforceAnchorHull(px, py, hull)

        repeat(CORNER_POINT_COUNT) {
            var m = 0
            for (i in 0..last) {
                if (m > 0 && px[i] == px[hull[m - 1]] && py[i] == py[hull[m - 1]]) {
                    if (i % 3 == 0) hull[m - 1] = i
                    continue
                }
                hull[m++] = i
            }

            var collapsed = false
            var k = 0
            while (k <= m - 3) {
                val a = hull[k]
                val b = hull[k + 1]
                val c = hull[k + 2]
                if (isConvexTurn(px[a], py[a], px[b], py[b], px[c], py[c])) {
                    k++
                    continue
                }
                if (b % 3 == 0) {
                    val fixed = (a % 3 != 0 && pullHandleInward(px, py, hull, m, k, beforeAnchor = true)) ||
                        (c % 3 != 0 && pullHandleInward(px, py, hull, m, k + 2, beforeAnchor = false))
                    if (fixed) {
                        k++
                        continue
                    }
                    when {
                        a % 3 != 0 -> replaceHandle(px, py, a, px[b], py[b])

                        c % 3 != 0 -> replaceHandle(px, py, c, px[b], py[b])

                        else -> {
                            for (idx in (a + 1) until c) {
                                px[idx] = px[a]
                                py[idx] = py[a]
                            }
                        }
                    }
                } else {
                    val segStart = (b / 3) * 3
                    val anchorIdx = if (b - segStart == 1) segStart else segStart + 3
                    replaceHandle(px, py, b, px[anchorIdx], py[anchorIdx])
                }
                collapsed = true
                break
            }
            if (!collapsed) return
        }
    }

    /**
     * Projects the 7 anchors onto their clockwise convex hull while tracking duplicate-anchor spans in
     * `hull[0 until n]` (start) and `hull[ANCHOR_COUNT until ANCHOR_COUNT + n]` (end), so coinciding
     * neighbor anchors under Float32 quantization never flatten adjacent valid segments.
     */
    private fun enforceAnchorHull(px: FloatArray, py: FloatArray, hull: IntArray) {
        val last = CORNER_POINT_COUNT - 1
        var n = 0
        for (a in 0..last step 3) {
            val xi = px[a]
            val yi = py[a]
            if (n > 0 && xi == px[hull[n - 1]] && yi == py[hull[n - 1]]) {
                hull[ANCHOR_COUNT + n - 1] = a
                continue
            }
            while (n >= 2 && !isConvexTurn(px[hull[n - 2]], py[hull[n - 2]], px[hull[n - 1]], py[hull[n - 1]], xi, yi)) {
                n--
            }
            hull[n] = a
            hull[ANCHOR_COUNT + n] = a
            n++
        }
        for (i in 0 until n - 1) {
            val curEnd = hull[ANCHOR_COUNT + i]
            val nxtStart = hull[i + 1]
            if (nxtStart > curEnd + 3) {
                val cx = px[curEnd]
                val cy = py[curEnd]
                for (j in (curEnd + 1) until nxtStart) {
                    px[j] = cx
                    py[j] = cy
                }
            }
        }
    }

    /**
     * Slides handle at [hPos] minimally toward its in-segment neighbor using the closed-form root of
     * the linear turn cross-product `c0 + rate * t > 0` and local Float32 ULP step size, keeping
     * `hull[0 until m]` deduplicated so the caller can continue fixing subsequent anchors in one pass.
     */
    private fun pullHandleInward(
        px: FloatArray,
        py: FloatArray,
        hull: IntArray,
        m: Int,
        hPos: Int,
        beforeAnchor: Boolean,
    ): Boolean {
        val dir = if (beforeAnchor) -1 else 1
        val tPos = hPos + dir
        if (tPos !in 0 until m) return false
        val oPos = hPos + dir * 2
        val h = hull[hPos]
        val target = hull[tPos]
        val anchor = hull[hPos - dir]
        val other = hull[hPos - dir * 2]
        val outer = if (oPos in 0 until m) hull[oPos] else -1
        val hx = px[h]
        val hy = py[h]
        val tx = px[target]
        val ty = py[target]
        val ax = px[anchor]
        val ay = py[anchor]
        val ox = px[other]
        val oy = py[other]

        val vx = ox - ax
        val vy = oy - ay
        val sign = -dir.toFloat()
        val dx = tx - hx
        val dy = ty - hy
        val rate = sign * (-dx * vy + dy * vx)
        if (!(rate > 0f)) return false
        val c0 = sign * ((ax - hx) * vy - (ay - hy) * vx)
        val tCross = if (c0 < 0f) -c0 / rate else 0f
        if (!(tCross < 1f)) return false

        fun valid(qx: Float, qy: Float): Boolean {
            if ((qx == tx && qy == ty) || (qx == ax && qy == ay)) return false
            return if (beforeAnchor) {
                (outer < 0 || isConvexTurn(px[outer], py[outer], tx, ty, qx, qy)) &&
                    isConvexTurn(tx, ty, qx, qy, ax, ay) &&
                    isConvexTurn(qx, qy, ax, ay, ox, oy)
            } else {
                isConvexTurn(ox, oy, ax, ay, qx, qy) &&
                    isConvexTurn(ax, ay, qx, qy, tx, ty) &&
                    (outer < 0 || isConvexTurn(qx, qy, tx, ty, px[outer], py[outer]))
            }
        }

        fun lerpClamped(a: Float, b: Float, t: Float): Float {
            val v = a + (b - a) * t
            return if (a <= b) v.coerceIn(a, b) else v.coerceIn(b, a)
        }

        val absDx = abs(dx)
        val absDy = abs(dy)
        val ulpX = if (absDx > 0f) maxOf(abs(hx) * FLOAT_ULP_SCALE, FLOAT_MIN_NORMAL) / absDx else Float.POSITIVE_INFINITY
        val ulpY = if (absDy > 0f) maxOf(abs(hy) * FLOAT_ULP_SCALE, FLOAT_MIN_NORMAL) / absDy else Float.POSITIVE_INFINITY
        var lo = 0f
        var hi = 1f
        var bestX = Float.NaN
        var bestY = Float.NaN
        var t = maxOf(tCross * 0.5f, minOf(minOf(ulpX, ulpY) * 0.5f, 0.25f), 1e-7f)
        var found = false
        while (t < 1f) {
            val qx = lerpClamped(hx, tx, t)
            val qy = lerpClamped(hy, ty, t)
            if (valid(qx, qy)) {
                hi = t
                bestX = qx
                bestY = qy
                found = true
                break
            }
            if (qx == tx && qy == ty) break
            lo = t
            val nextT = if (t < 0.5f) t * 2f else (t + 1f) * 0.5f
            if (nextT <= t) break
            t = nextT
        }
        if (!found) return false

        repeat(3) {
            val mid = (lo + hi) * 0.5f
            if (mid <= lo || mid >= hi) return@repeat
            val qx = lerpClamped(hx, tx, mid)
            val qy = lerpClamped(hy, ty, mid)
            if (valid(qx, qy)) {
                hi = mid
                bestX = qx
                bestY = qy
            } else {
                lo = mid
            }
        }
        replaceHandle(px, py, h, bestX, bestY)
        return true
    }

    private fun replaceHandle(px: FloatArray, py: FloatArray, h: Int, newX: Float, newY: Float) {
        val hx = px[h]
        val hy = py[h]
        val segStart = (h / 3) * 3
        for (idx in (segStart + 1)..(segStart + 2)) {
            if (px[idx] == hx && py[idx] == hy) {
                px[idx] = newX
                py[idx] = newY
            }
        }
    }

    private fun isConvexTurn(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Boolean {
        if ((ay == by && by == cy) || (ax == bx && bx == cx)) return true
        val dx1 = bx - ax
        val dy1 = by - ay
        val dx2 = cx - bx
        val dy2 = cy - by
        return dx1 * dy2 - dy1 * dx2 > 0f
    }

    // The shared contour is qx^ex + qy^ey = 1. Evaluating inset = 1 - qy via expm1/ln1p preserves full
    // mantissa precision near q = 0 where 1f - q.pow(ex) would suffer catastrophic cancellation.
    private fun cornerInset(q: Float, exponent: Float, otherExponent: Float): Float = if (q <= 0f) 0f else -expm1(ln1p(-q.pow(exponent)) / otherExponent)

    private fun cornerInsetSlope(q: Float, inset: Float, exponent: Float, otherExponent: Float): Float = if (q <= 0f) 0f else exponent * q.pow(exponent - 1f) / (otherExponent * (1f - inset).pow(otherExponent - 1f))
}

class MiuixCardDrawable(
    fillColor: Int,
    cornerRadiusPx: Float = AndroidUtilities.dp(MiuixThemeController.CARD_CORNER_RADIUS_DP).toFloat()
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rectF = RectF()
    private val path = Path()
    private val inner = Path()
    private var pathDirty = true
    private var hasStroke = false
    private var opacityValue = 255
    var fillColor: Int = fillColor
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }
    var cornerRadiusPx: Float = cornerRadiusPx
        set(value) {
            if (field == value) return
            field = value
            pathDirty = true
            invalidateSelf()
        }

    fun setInnerStroke(color: Int, widthPx: Float) {
        val width = if (widthPx.isFinite() && widthPx > 0f) widthPx else 0f
        if (stroke.strokeWidth == width && stroke.color == color) return
        pathDirty = pathDirty || width != stroke.strokeWidth
        stroke.strokeWidth = width
        stroke.color = color
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        rectF.set(bounds)
        pathDirty = true
    }

    override fun draw(canvas: Canvas) {
        if (pathDirty) {
            MiuixSquircle.buildPath(path, rectF, cornerRadiusPx, cornerRadiusPx)
            inner.rewind()
            hasStroke = stroke.strokeWidth > 0f && stroke.getFillPath(path, inner) &&
                inner.op(path, Path.Op.INTERSECT)
            pathDirty = false
        }
        paint.color = fillColor
        paint.alpha = (paint.alpha * opacityValue + 127) / 255
        canvas.drawPath(path, paint)
        if (hasStroke) {
            paint.color = stroke.color
            paint.alpha = (paint.alpha * opacityValue + 127) / 255
            canvas.drawPath(inner, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        opacityValue = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun getAlpha() = opacityValue

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
