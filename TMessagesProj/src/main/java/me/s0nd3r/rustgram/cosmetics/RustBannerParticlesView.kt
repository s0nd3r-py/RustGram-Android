package me.s0nd3r.rustgram.cosmetics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.Theme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Zero-allocation falling particle overlay for profile, settings & effect preview banners.
 * Pre-renders crisp ARGB sprite bitmaps matching chat SnowflakesEffect fidelity.
 * Automatically pauses when detached, invisible, window unfocused, or in battery saver.
 */
class RustBannerParticlesView(context: Context) : View(context) {

    companion object {
        private const val MAX_PARTICLES = 28
        const val EFFECT_NONE = "none"
        const val EFFECT_SNOW = "snow"
        const val EFFECT_SPARKS = "sparks"
        const val EFFECT_STARS = "stars"
        const val EFFECT_ASH = "ash"
        const val EFFECT_PETALS = "petals"
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRect = RectF()
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val rng = Random(42L)

    // Parallel primitive arrays: zero allocations inside onDraw.
    private val px = FloatArray(MAX_PARTICLES)
    private val py = FloatArray(MAX_PARTICLES)
    private val vx = FloatArray(MAX_PARTICLES)
    private val vy = FloatArray(MAX_PARTICLES)
    private val sz = FloatArray(MAX_PARTICLES)
    private val rot = FloatArray(MAX_PARTICLES)
    private val vrot = FloatArray(MAX_PARTICLES)
    private val alpha = FloatArray(MAX_PARTICLES)
    private val phase = FloatArray(MAX_PARTICLES)
    private val variant = IntArray(MAX_PARTICLES)

    private var spriteEffect: String = EFFECT_NONE
    private var spriteDark: Boolean = false
    private var spriteA: Bitmap? = null
    private var spriteB: Bitmap? = null

    private var effectId: String = EFFECT_NONE
    private var lastFrameMs: Long = 0L
    private var elapsedMs = 0L
    private val updateVisibility = Runnable { refreshAnimation() }
    private var initialized = false
    private var visibleToUser = false
    private var externallyPaused = false
    private var bannerHeight = Int.MAX_VALUE
    private var observingPower = false
    private var powerSave = false
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshAnimation()
        }
    }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setEffect(id: String?) {
        val next = when (val value = id?.trim().orEmpty()) {
            EFFECT_SNOW, EFFECT_SPARKS, EFFECT_STARS, EFFECT_ASH, EFFECT_PETALS -> value
            else -> EFFECT_NONE
        }
        if (next == effectId) return
        effectId = next
        elapsedMs = 0L
        initialized = false
        lastFrameMs = 0L
        visibility = if (next == EFFECT_NONE) GONE else VISIBLE
        refreshAnimation()
        invalidate()
    }

    fun getEffect(): String = effectId

    /** The header collapses independently of the full-screen host. No layout or binder calls here. */
    fun setBannerHeight(value: Int) {
        val next = value.coerceAtLeast(0)
        if (next == bannerHeight) return
        val wasVisible = bannerHeight > 0
        val previous = minOf(bannerHeight, height)
        bannerHeight = next
        if (effectId == EFFECT_NONE) return
        if (wasVisible != (next > 0) && isAttachedToWindow) {
            removeCallbacks(updateVisibility)
            postOnAnimation(updateVisibility)
        }
        if (minOf(next, height) == previous && wasVisible == (next > 0)) return
        if (previous <= 0 || next == 0) {
            initialized = false
            lastFrameMs = 0L
        } else if (initialized) {
            val scale = minOf(next, height).toFloat() / previous
            for (i in 0 until activeCount()) py[i] *= scale
        }
        invalidate()
    }

    fun setPaused(paused: Boolean) {
        if (externallyPaused == paused) return
        externallyPaused = paused
        refreshAnimation()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        refreshAnimation()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        refreshAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(updateVisibility)
        visibleToUser = false
        refreshAnimation()
        super.onDetachedFromWindow()
    }

    private fun isActive() = effectId != EFFECT_NONE && bannerHeight > 0 && !externallyPaused &&
        visibleToUser && isAttachedToWindow && hasWindowFocus() && visibility == VISIBLE

    private fun refreshAnimation() {
        lastFrameMs = 0L
        val active = isActive()
        if (active != observingPower) {
            if (active) {
                context.registerReceiver(powerReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
            } else {
                context.unregisterReceiver(powerReceiver)
            }
            observingPower = active
        }
        if (active) {
            powerSave = powerManager?.isPowerSaveMode == true
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && bannerHeight > 0 && effectId != EFFECT_NONE) {
            seedParticles(w.toFloat(), minOf(h, bannerHeight).toFloat(), true)
        }
    }

    private fun shouldAnimate() = isActive() && !powerSave && SharedConfig.animationsEnabled()

    private fun activeCount(): Int = when (effectId) {
        EFFECT_SNOW -> 26
        EFFECT_SPARKS -> 22
        EFFECT_STARS -> 20
        EFFECT_ASH -> 22
        EFFECT_PETALS -> 16
        else -> 0
    }

    private fun ensureSprites(effect: String, dark: Boolean) {
        if (spriteEffect == effect && spriteDark == dark && spriteA != null && spriteB != null) return
        spriteEffect = effect
        spriteDark = dark
        spriteA?.recycle()
        spriteB?.recycle()
        val s = 64
        spriteA = createSprite(effect, dark, false, s)
        spriteB = createSprite(effect, dark, true, s)
    }

    private fun createSprite(effect: String, dark: Boolean, alt: Boolean, size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val r = size * 0.42f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        when (effect) {
            EFFECT_SNOW -> {
                val color = if (dark) 0xFFFFFFFF.toInt() else 0xFFE2E8F0.toInt()
                if (alt) {
                    p.shader = RadialGradient(cx, cy, r * 0.65f, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
                    c.drawCircle(cx, cy, r * 0.65f, p)
                } else {
                    p.color = color
                    p.style = Paint.Style.STROKE
                    p.strokeCap = Paint.Cap.ROUND
                    p.strokeWidth = size * 0.055f
                    for (k in 0 until 6) {
                        val a = Math.toRadians((k * 60).toDouble())
                        val dx = cos(a).toFloat()
                        val dy = sin(a).toFloat()
                        c.drawLine(cx, cy, cx + dx * r, cy + dy * r, p)
                        val bx = cx + dx * r * 0.60f
                        val by = cy + dy * r * 0.60f
                        val bLen = r * 0.28f
                        val a1 = a + Math.toRadians(45.0)
                        val a2 = a - Math.toRadians(45.0)
                        c.drawLine(bx, by, bx + cos(a1).toFloat() * bLen, by + sin(a1).toFloat() * bLen, p)
                        c.drawLine(bx, by, bx + cos(a2).toFloat() * bLen, by + sin(a2).toFloat() * bLen, p)
                    }
                    p.style = Paint.Style.FILL
                    c.drawCircle(cx, cy, size * 0.07f, p)
                }
            }
            EFFECT_STARS -> {
                val core = if (dark) 0xFFFFFFFF.toInt() else 0xFFFFF3C4.toInt()
                val glow = if (alt) 0xFFFFD54F.toInt() else 0xFFE0F2FE.toInt()
                p.shader = RadialGradient(cx, cy, r * 0.9f, (glow and 0x00FFFFFF) or 0xAA000000.toInt(), glow and 0x00FFFFFF, Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, r * 0.9f, p)
                p.shader = null
                p.color = core
                p.style = Paint.Style.FILL
                val path = Path().apply {
                    val inner = r * 0.22f
                    moveTo(cx, cy - r)
                    quadTo(cx + inner * 0.45f, cy - inner * 0.45f, cx + r, cy)
                    quadTo(cx + inner * 0.45f, cy + inner * 0.45f, cx, cy + r)
                    quadTo(cx - inner * 0.45f, cy + inner * 0.45f, cx - r, cy)
                    quadTo(cx - inner * 0.45f, cy - inner * 0.45f, cx, cy - r)
                    close()
                }
                c.drawPath(path, p)
            }
            EFFECT_PETALS -> {
                val cTop = if (alt) 0xFFFFCDD2.toInt() else 0xFFFFB7C5.toInt()
                val cBot = if (alt) 0xFFF48FB1.toInt() else 0xFFE57399.toInt()
                p.shader = LinearGradient(cx, cy - r, cx, cy + r, cTop, cBot, Shader.TileMode.CLAMP)
                val path = Path().apply {
                    moveTo(cx, cy + r * 0.85f)
                    cubicTo(cx - r * 0.95f, cy + r * 0.2f, cx - r * 0.72f, cy - r * 0.75f, cx - r * 0.14f, cy - r * 0.88f)
                    lineTo(cx, cy - r * 0.62f)
                    lineTo(cx + r * 0.14f, cy - r * 0.88f)
                    cubicTo(cx + r * 0.72f, cy - r * 0.75f, cx + r * 0.95f, cy + r * 0.2f, cx, cy + r * 0.85f)
                    close()
                }
                c.drawPath(path, p)
                p.shader = null
                p.color = 0x55FFFFFF
                p.style = Paint.Style.STROKE
                p.strokeWidth = size * 0.03f
                p.strokeCap = Paint.Cap.ROUND
                c.drawLine(cx, cy + r * 0.62f, cx, cy - r * 0.28f, p)
            }
            EFFECT_SPARKS -> {
                val outer = if (alt) 0xFFFF7043.toInt() else 0xFFFFB347.toInt()
                p.shader = RadialGradient(cx, cy, r * 0.95f,
                    intArrayOf(0xFFFFFFFF.toInt(), outer, outer and 0x00FFFFFF),
                    floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, r * 0.95f, p)
            }
            else -> { // ash
                val col = if (dark) { if (alt) 0xFFD1D5DB.toInt() else 0xFF9CA3AF.toInt() }
                          else { if (alt) 0xFF6B7280.toInt() else 0xFF4B5563.toInt() }
                p.shader = RadialGradient(cx, cy, r * 0.75f, col, col and 0x00FFFFFF, Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, r * 0.75f, p)
            }
        }
        return bmp
    }

    private fun seedParticles(w: Float, h: Float, randomY: Boolean) {
        val count = activeCount()
        for (i in 0 until count) {
            respawn(i, w, h, randomY)
        }
        initialized = true
    }

    private fun respawn(i: Int, w: Float, h: Float, randomY: Boolean) {
        px[i] = rng.nextFloat() * w
        py[i] = if (randomY) rng.nextFloat() * h else -dp(14f).toFloat()
        phase[i] = rng.nextFloat() * 6.283185f
        rot[i] = rng.nextFloat() * 360f
        variant[i] = if (rng.nextFloat() < 0.5f) 0 else 1
        when (effectId) {
            EFFECT_SPARKS -> {
                if (!randomY) py[i] = h + dp(8f)
                vy[i] = -dp(24f + rng.nextFloat() * 38f).toFloat()
                vx[i] = dp(-8f + rng.nextFloat() * 16f).toFloat()
                sz[i] = dp(6f + rng.nextFloat() * 7f).toFloat()
                vrot[i] = 0f
                alpha[i] = 0.65f + rng.nextFloat() * 0.35f
            }
            EFFECT_STARS -> {
                vy[i] = dp(6f + rng.nextFloat() * 11f).toFloat()
                vx[i] = dp(-3f + rng.nextFloat() * 6f).toFloat()
                sz[i] = dp(8f + rng.nextFloat() * 9f).toFloat()
                vrot[i] = -14f + rng.nextFloat() * 28f
                alpha[i] = 0.55f + rng.nextFloat() * 0.45f
            }
            EFFECT_ASH -> {
                vy[i] = dp(11f + rng.nextFloat() * 17f).toFloat()
                vx[i] = dp(4f + rng.nextFloat() * 10f).toFloat()
                sz[i] = dp(5f + rng.nextFloat() * 6f).toFloat()
                vrot[i] = -20f + rng.nextFloat() * 40f
                alpha[i] = 0.40f + rng.nextFloat() * 0.45f
            }
            EFFECT_PETALS -> {
                vy[i] = dp(18f + rng.nextFloat() * 24f).toFloat()
                vx[i] = dp(-9f + rng.nextFloat() * 18f).toFloat()
                sz[i] = dp(9f + rng.nextFloat() * 7f).toFloat()
                vrot[i] = -55f + rng.nextFloat() * 110f
                alpha[i] = 0.65f + rng.nextFloat() * 0.35f
            }
            else -> { // snow
                vy[i] = dp(15f + rng.nextFloat() * 24f).toFloat()
                vx[i] = dp(-5f + rng.nextFloat() * 10f).toFloat()
                sz[i] = dp(if (variant[i] == 0) 9f + rng.nextFloat() * 7f else 6f + rng.nextFloat() * 5f).toFloat()
                vrot[i] = -32f + rng.nextFloat() * 64f
                alpha[i] = 0.48f + rng.nextFloat() * 0.50f
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (effectId == EFFECT_NONE) return
        val w = width.toFloat()
        val h = minOf(height, bannerHeight).toFloat()
        if (w <= 0f || h <= 0f) return
        val checkpoint = canvas.save()
        if (!canvas.clipRect(0f, 0f, w, h)) {
            canvas.restoreToCount(checkpoint)
            lastFrameMs = 0L
            return
        }
        ensureSprites(effectId, Theme.isCurrentThemeDark())
        if (!initialized) seedParticles(w, h, true)

        val now = SystemClock.uptimeMillis()
        val animate = shouldAnimate()
        val elapsed = if (lastFrameMs == 0L || !animate) 0L else (now - lastFrameMs).coerceIn(0L, 64L)
        lastFrameMs = if (animate) now else 0L
        elapsedMs += elapsed
        val dt = elapsed / 1000f
        val count = activeCount()
        val tSec = (elapsedMs % 314159L) / 1000f
        val drift = dp(11f)
        val edge = dp(16f)
        val wrap = dp(10f)
        val fadeBottom = minOf(h * 0.28f, dp(36f).toFloat()).coerceAtLeast(1f)
        val fadeTop = minOf(h * 0.16f, dp(18f).toFloat()).coerceAtLeast(1f)

        for (i in 0 until count) {
            if (animate) {
                px[i] += (vx[i] + sin(tSec * 1.35f + phase[i]) * drift) * dt
                py[i] += vy[i] * dt
                rot[i] += vrot[i] * dt
                if (px[i] < -edge) px[i] = w + wrap
                if (px[i] > w + edge) px[i] = -wrap.toFloat()
                if (effectId == EFFECT_SPARKS) {
                    if (py[i] < -edge) respawn(i, w, h, false)
                } else {
                    if (py[i] > h + edge) respawn(i, w, h, false)
                }
            }

            val r = sz[i] * 0.5f
            val cy = py[i]
            if (cy - r >= h || cy + r <= 0f) continue
            val bmp = (if (variant[i] == 0) spriteA else spriteB) ?: continue

            var a = alpha[i] * ((h - cy) / fadeBottom).coerceIn(0f, 1f)
            if (effectId == EFFECT_SPARKS) {
                a *= (cy / fadeTop).coerceIn(0.15f, 1f) * (0.72f + 0.28f * sin(tSec * 4.5f + phase[i]))
            } else if (effectId == EFFECT_STARS) {
                a *= 0.45f + 0.55f * sin(tSec * 3.0f + phase[i])
            }
            paint.alpha = (a * 255f).toInt().coerceIn(0, 255)
            val cx = px[i]
            dstRect.set(cx - r, cy - r, cx + r, cy + r)
            if (vrot[i] != 0f) {
                val sc = canvas.save()
                canvas.rotate(rot[i], cx, cy)
                canvas.drawBitmap(bmp, null, dstRect, paint)
                canvas.restoreToCount(sc)
            } else {
                canvas.drawBitmap(bmp, null, dstRect, paint)
            }
        }

        canvas.restoreToCount(checkpoint)
        if (animate) {
            postInvalidateOnAnimation()
        }
    }
}
