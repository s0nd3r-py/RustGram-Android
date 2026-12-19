package me.s0nd3r.rustgram.ui.styles

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.graphics.ColorUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import kotlin.math.PI
import kotlin.math.sin

/**
 * View-layer Material 3 Expressive design system:
 * - Complete tonal surface ladder (surfaceContainerLowest -> surfaceContainerHighest)
 * - Expressive spring constants (MediumBouncy / MediumLow)
 * - Shape-morphing drawable (28dp rounded card -> capsule on press)
 * - WavyProgressIndicator View (animated sinusoidal wave progress track)
 */
data class M3EColors(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val tertiary: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val error: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val outlineVariant: Int,
    val surfaceContainerLowest: Int,
    val surfaceContainerLow: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int
)

object M3EThemeController {

    const val SPRING_DAMPING_MEDIUM_BOUNCY = 0.5f
    const val SPRING_STIFFNESS_MEDIUM_LOW = 400f

    const val TOP_APP_BAR_HEIGHT_DP = 64f
    const val EXPRESSIVE_CARD_RADIUS_DP = 28f
    const val EXPRESSIVE_GROUP_OUTER_RADIUS_DP = 24f
    const val EXPRESSIVE_GROUP_INNER_RADIUS_DP = 6f

    @JvmStatic
    fun resolve(dark: Boolean, customAccent: Int = 0, context: Context? = ApplicationLoader.applicationContext): M3EColors {
        val dynamicPrimary = if (customAccent != 0) {
            customAccent
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context != null) {
            try {
                context.getColor(
                    if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
                )
            } catch (_: Throwable) {
                if (dark) 0xFFA8C7FA.toInt() else 0xFF0B57D0.toInt()
            }
        } else {
            if (dark) 0xFFA8C7FA.toInt() else 0xFF0B57D0.toInt()
        }

        val isNight = dark || ((context?.resources?.configuration?.uiMode ?: 0) and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return if (isNight) {
            val primaryContainer = ColorUtils.blendARGB(0xFF082E6F.toInt(), dynamicPrimary, 0.35f)
            val tertiary = ColorUtils.blendARGB(dynamicPrimary, 0xFF6DD58C.toInt(), 0.55f)
            M3EColors(
                primary = dynamicPrimary,
                onPrimary = 0xFF062E6F.toInt(),
                primaryContainer = primaryContainer,
                onPrimaryContainer = 0xFFD3E3FD.toInt(),
                tertiary = tertiary,
                tertiaryContainer = ColorUtils.blendARGB(0xFF0F3824.toInt(), tertiary, 0.25f),
                onTertiaryContainer = 0xFFC4EED0.toInt(),
                error = 0xFFF2B8B5.toInt(),
                onSurface = 0xFFE3E3E3.toInt(),
                onSurfaceVariant = 0xFFC4C7C5.toInt(),
                outline = 0xFF8E918F.toInt(),
                outlineVariant = 0xFF444746.toInt(),
                surfaceContainerLowest = 0xFF0E0E0F.toInt(),
                surfaceContainerLow = 0xFF171819.toInt(),
                surfaceContainer = 0xFF1E1F20.toInt(),
                surfaceContainerHigh = 0xFF282A2C.toInt(),
                surfaceContainerHighest = 0xFF333537.toInt()
            )
        } else {
            val primaryContainer = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), dynamicPrimary, 0.18f)
            val tertiary = ColorUtils.blendARGB(dynamicPrimary, 0xFF146C2E.toInt(), 0.55f)
            M3EColors(
                primary = dynamicPrimary,
                onPrimary = 0xFFFFFFFF.toInt(),
                primaryContainer = primaryContainer,
                onPrimaryContainer = ColorUtils.blendARGB(dynamicPrimary, 0xFF000000.toInt(), 0.62f),
                tertiary = tertiary,
                tertiaryContainer = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), tertiary, 0.16f),
                onTertiaryContainer = ColorUtils.blendARGB(tertiary, 0xFF000000.toInt(), 0.60f),
                error = 0xFFB3261E.toInt(),
                onSurface = 0xFF1F1F1F.toInt(),
                onSurfaceVariant = 0xFF444746.toInt(),
                outline = 0xFF747775.toInt(),
                outlineVariant = 0xFFE0E2E0.toInt(),
                surfaceContainerLowest = 0xFFFFFFFF.toInt(),
                surfaceContainerLow = 0xFFF6F8FC.toInt(),
                surfaceContainer = 0xFFF0F4F9.toInt(),
                surfaceContainerHigh = 0xFFE9EEF6.toInt(),
                surfaceContainerHighest = 0xFFDDE3EA.toInt()
            )
        }
    }
}

/**
 * Shape-morphing drawable: smoothly transitions corners from resting radius to full capsule on press.
 */
class M3EMorphShapeDrawable(
    var fillColor: Int,
    var restingRadiusPx: Float = AndroidUtilities.dp(16f).toFloat()
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rectF = RectF()
    private var morphProgress = 0f
    private var morphAnimator: ValueAnimator? = null

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val pressed = state.contains(android.R.attr.state_pressed) || state.contains(android.R.attr.state_focused)
        val target = if (pressed) 1f else 0f
        if (target == 1f && morphProgress < 1f || target == 0f && morphProgress > 0f) {
            morphAnimator?.cancel()
            morphAnimator = ValueAnimator.ofFloat(morphProgress, target).apply {
                duration = if (pressed) 140L else 240L
                addUpdateListener {
                    morphProgress = it.animatedValue as Float
                    invalidateSelf()
                }
                start()
            }
            return true
        }
        return false
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rectF.set(bounds)
    }

    override fun draw(canvas: Canvas) {
        val maxR = minOf(rectF.width(), rectF.height()) * 0.5f
        val r = restingRadiusPx + (maxR - restingRadiusPx) * morphProgress
        paint.color = fillColor
        canvas.drawRoundRect(rectF, r, r, paint)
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

/**
 * Material 3 Expressive WavyProgressIndicator View (zero allocations in onDraw).
 */
class M3EWavyProgressView(context: Context) : View(context) {

    var progress: Float = 0.62f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var activeColor: Int = 0xFF0B57D0.toInt()
        set(value) {
            field = value
            activePaint.color = value
            invalidate()
        }

    var trackColor: Int = 0xFFD3E3FD.toInt()
        set(value) {
            field = value
            trackPaint.color = value
            invalidate()
        }

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = AndroidUtilities.dpf2(4f)
        color = activeColor
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = AndroidUtilities.dpf2(4f)
        color = trackColor
    }
    private val wavePath = Path()
    private var phase = 0f
    private var phaseAnimator: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        phaseAnimator?.cancel()
        phaseAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (isShown) {
                    phase = it.animatedValue as Float
                    invalidate()
                }
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        phaseAnimator?.cancel()
        phaseAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(20f), MeasureSpec.EXACTLY)
        super.onMeasure(widthMeasureSpec, h)
    }

    override fun onDraw(canvas: Canvas) {
        val padX = AndroidUtilities.dpf2(8f)
        val w = width - padX * 2f
        if (w <= 0f) return
        val cy = height * 0.5f
        val splitX = padX + w * progress
        val gap = AndroidUtilities.dpf2(6f)

        // Inactive flat track
        if (splitX + gap < padX + w) {
            canvas.drawLine(splitX + gap, cy, padX + w, cy, trackPaint)
        }

        // Active sinusoidal wave path
        wavePath.rewind()
        val amp = AndroidUtilities.dpf2(3.2f)
        val wavelength = AndroidUtilities.dpf2(26f)
        val steps = maxOf(16, (w * progress / 4f).toInt())
        val activeW = (splitX - padX).coerceAtLeast(0f)
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val x = padX + activeW * t
            val y = cy + (sin((x / wavelength) * 2.0 * PI - phase) * amp).toFloat()
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        canvas.drawPath(wavePath, activePaint)
    }
}
