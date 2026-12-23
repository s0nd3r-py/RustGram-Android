package me.s0nd3r.rustgram.cosmetics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
 * Lightweight zero-allocation falling particle overlay for profile & settings banners.
 * Automatically pauses when detached, invisible, window unfocused, or in battery saver.
 */
class RustBannerParticlesView(context: Context) : View(context) {

    companion object {
        private const val MAX_PARTICLES = 24
        const val EFFECT_NONE = "none"
        const val EFFECT_SNOW = "snow"
        const val EFFECT_SPARKS = "sparks"
        const val EFFECT_STARS = "stars"
        const val EFFECT_ASH = "ash"
        const val EFFECT_PETALS = "petals"
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val petalPath = Path()
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val rng = Random(42L)

    // Parallel primitive arrays: zero allocations inside onDraw.
    private val px = FloatArray(MAX_PARTICLES)
    private val py = FloatArray(MAX_PARTICLES)
    private val vx = FloatArray(MAX_PARTICLES)
    private val vy = FloatArray(MAX_PARTICLES)
    private val sz = FloatArray(MAX_PARTICLES)
    private val alpha = FloatArray(MAX_PARTICLES)
    private val phase = FloatArray(MAX_PARTICLES)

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
            // Called by the host's onDraw. Register the power receiver outside that frame.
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

    // Keep binder calls off the per-frame path, including when the banner is covered.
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

    private fun seedParticles(w: Float, h: Float, randomY: Boolean) {
        val count = activeCount()
        for (i in 0 until count) {
            respawn(i, w, h, randomY)
        }
        initialized = true
    }

    private fun activeCount(): Int = when (effectId) {
        EFFECT_SNOW -> 22
        EFFECT_SPARKS -> 18
        EFFECT_STARS -> 20
        EFFECT_ASH -> 20
        EFFECT_PETALS -> 14
        else -> 0
    }

    private fun respawn(i: Int, w: Float, h: Float, randomY: Boolean) {
        px[i] = rng.nextFloat() * w
        py[i] = if (randomY) rng.nextFloat() * h else -dp(6f).toFloat()
        phase[i] = rng.nextFloat() * 6.283185f
        when (effectId) {
            EFFECT_SPARKS -> {
                if (!randomY) py[i] = h + dp(4f)
                vy[i] = -dp(26f + rng.nextFloat() * 34f).toFloat()
                vx[i] = dp(-8f + rng.nextFloat() * 16f).toFloat()
                sz[i] = dp(1.5f + rng.nextFloat() * 2.0f).toFloat()
                alpha[i] = 0.55f + rng.nextFloat() * 0.45f
            }
            EFFECT_STARS -> {
                vy[i] = dp(6f + rng.nextFloat() * 10f).toFloat()
                vx[i] = dp(-3f + rng.nextFloat() * 6f).toFloat()
                sz[i] = dp(2.0f + rng.nextFloat() * 2.6f).toFloat()
                alpha[i] = 0.45f + rng.nextFloat() * 0.55f
            }
            EFFECT_ASH -> {
                vy[i] = dp(12f + rng.nextFloat() * 18f).toFloat()
                vx[i] = dp(4f + rng.nextFloat() * 10f).toFloat()
                sz[i] = dp(1.4f + rng.nextFloat() * 2.2f).toFloat()
                alpha[i] = 0.30f + rng.nextFloat() * 0.45f
            }
            EFFECT_PETALS -> {
                vy[i] = dp(18f + rng.nextFloat() * 22f).toFloat()
                vx[i] = dp(-10f + rng.nextFloat() * 20f).toFloat()
                sz[i] = dp(3.0f + rng.nextFloat() * 2.6f).toFloat()
                alpha[i] = 0.55f + rng.nextFloat() * 0.40f
            }
            else -> { // snow
                vy[i] = dp(16f + rng.nextFloat() * 22f).toFloat()
                vx[i] = dp(-5f + rng.nextFloat() * 10f).toFloat()
                sz[i] = dp(1.4f + rng.nextFloat() * 2.3f).toFloat()
                alpha[i] = 0.40f + rng.nextFloat() * 0.50f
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
        if (!initialized) seedParticles(w, h, true)

        val now = SystemClock.uptimeMillis()
        val animate = shouldAnimate()
        val elapsed = if (lastFrameMs == 0L || !animate) 0L else (now - lastFrameMs).coerceIn(0L, 64L)
        lastFrameMs = if (animate) now else 0L
        elapsedMs += elapsed
        val dt = elapsed / 1000f
        val count = activeCount()
        val isDark = Theme.isCurrentThemeDark()
        val baseRgb = when (effectId) {
            EFFECT_SPARKS -> 0xFFB347
            EFFECT_STARS -> if (isDark) 0xFFE082 else 0xD99018
            EFFECT_ASH -> if (isDark) 0xB8BDC6 else 0x6B7280
            EFFECT_PETALS -> if (isDark) 0xFF9EBB else 0xE06088
            else -> if (isDark) 0xFFFFFF else 0xCBD5E1
        }
        val tSec = (elapsedMs % 314159L) / 1000f
        val drift = dp(9f)
        val edge = dp(8f)
        val wrap = dp(6f)
        val fade = minOf(h * 0.25f, dp(32f).toFloat()).coerceAtLeast(1f)

        for (i in 0 until count) {
            if (animate) {
                px[i] += (vx[i] + sin(tSec * 1.4f + phase[i]) * drift) * dt
                py[i] += vy[i] * dt
                if (px[i] < -edge) px[i] = w + wrap
                if (px[i] > w + edge) px[i] = -wrap.toFloat()
                if (effectId == EFFECT_SPARKS) {
                    if (py[i] < -edge) respawn(i, w, h, false)
                } else {
                    if (py[i] > h + edge) respawn(i, w, h, false)
                }
            }

            // Disappear with the banner instead of floating over the account labels.
            if (py[i] >= h || py[i] + sz[i] < 0f) continue
            var a = alpha[i] * ((h - py[i]) / fade).coerceAtMost(1f)
            if (effectId == EFFECT_STARS) {
                a *= 0.55f + 0.45f * sin(tSec * 3.2f + phase[i])
            }
            paint.color = ((a * 255f).toInt().coerceIn(0, 255) shl 24) or baseRgb
            val cx = px[i]
            val cy = py[i]
            val r = sz[i]

            when (effectId) {
                EFFECT_STARS -> {
                    paint.strokeWidth = r * 0.55f
                    canvas.drawLine(cx - r, cy, cx + r, cy, paint)
                    canvas.drawLine(cx, cy - r, cx, cy + r, paint)
                }
                EFFECT_PETALS -> {
                    petalPath.rewind()
                    val ang = tSec * 1.8f + phase[i]
                    val dx = cos(ang) * r
                    val dy = sin(ang) * r
                    petalPath.moveTo(cx - dx, cy - dy)
                    petalPath.quadTo(cx - dy * 0.7f, cy + dx * 0.7f, cx + dx, cy + dy)
                    petalPath.quadTo(cx + dy * 0.7f, cy - dx * 0.7f, cx - dx, cy - dy)
                    petalPath.close()
                    canvas.drawPath(petalPath, paint)
                }
                else -> {
                    canvas.drawCircle(cx, cy, r, paint)
                }
            }
        }

        canvas.restoreToCount(checkpoint)
        if (animate) {
            postInvalidateOnAnimation()
        }
    }
}
