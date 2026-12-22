package me.s0nd3r.rustgram.core

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object RustAvatarShapeHelper {

    const val SHAPE_CIRCLE = 0
    const val SHAPE_ROUNDED_SQUARE = 1
    const val SHAPE_SQUIRCLE = 2
    const val SHAPE_COOKIE = 3
    const val SHAPE_CLOVER = 4
    const val SHAPE_FLOWER = 5
    const val SHAPE_BURST = 6
    const val SHAPE_WAVE = 7
    const val SHAPE_DIAMOND = 8
    const val SHAPE_HEXAGON = 9
    const val SHAPE_HEART = 10
    const val SHAPE_ARCH = 11

    private const val CACHE_CAPACITY = 24
    private const val SHAPE_STACK_CAPACITY = 8
    private class PathCache {
        val keys = LongArray(CACHE_CAPACITY)
        val paths = Array(CACHE_CAPACITY) { Path() }
        var cursor = 0
        val scratch = Path()
        val shapeStack = IntArray(SHAPE_STACK_CAPACITY)
        var shapeStackDepth = 0
    }
    private val threadCache = object : ThreadLocal<PathCache>() {
        override fun initialValue(): PathCache = PathCache()
    }

    @JvmStatic
    fun shapeIdFromKey(key: String?): Int = when (key?.trim()?.lowercase()) {
        "rounded", "rounded_square" -> SHAPE_ROUNDED_SQUARE
        "squircle" -> SHAPE_SQUIRCLE
        "cookie" -> SHAPE_COOKIE
        "clover" -> SHAPE_CLOVER
        "flower" -> SHAPE_FLOWER
        "burst" -> SHAPE_BURST
        "wave" -> SHAPE_WAVE
        "diamond" -> SHAPE_DIAMOND
        "hexagon" -> SHAPE_HEXAGON
        "heart" -> SHAPE_HEART
        "arch" -> SHAPE_ARCH
        else -> SHAPE_CIRCLE
    }

    @JvmStatic
    fun shapeKeyFromId(shapeId: Int): String = when (shapeId) {
        SHAPE_ROUNDED_SQUARE -> "rounded"
        SHAPE_SQUIRCLE -> "squircle"
        SHAPE_COOKIE -> "cookie"
        SHAPE_CLOVER -> "clover"
        SHAPE_FLOWER -> "flower"
        SHAPE_BURST -> "burst"
        SHAPE_WAVE -> "wave"
        SHAPE_DIAMOND -> "diamond"
        SHAPE_HEXAGON -> "hexagon"
        SHAPE_HEART -> "heart"
        SHAPE_ARCH -> "arch"
        else -> "circle"
    }

    @JvmStatic
    fun pushShapeOverride(shapeId: Int) {
        val cache = threadCache.get()!!
        if (cache.shapeStackDepth < SHAPE_STACK_CAPACITY) {
            cache.shapeStack[cache.shapeStackDepth++] = shapeId
        }
    }

    @JvmStatic
    fun pushUserAvatarShape(userId: Long) {
        val synced = if (userId > 0L) {
            me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager.getCachedShapeId(userId)
        } else {
            -1
        }
        pushShapeOverride(synced)
    }

    @JvmStatic
    fun popUserAvatarShape() {
        val cache = threadCache.get()!!
        if (cache.shapeStackDepth > 0) {
            cache.shapeStackDepth--
        }
    }

    private fun currentOverrideOrNeg(cache: PathCache): Int {
        return if (cache.shapeStackDepth > 0) cache.shapeStack[cache.shapeStackDepth - 1] else -1
    }

    @JvmStatic
    fun getShapeTitle(shapeId: Int): String {
        return when (shapeId) {
            SHAPE_ROUNDED_SQUARE -> getString(R.string.RG_AvatarShape_RoundedSquare)
            SHAPE_SQUIRCLE -> getString(R.string.RG_AvatarShape_Squircle)
            SHAPE_COOKIE -> getString(R.string.RG_AvatarShape_Cookie)
            SHAPE_CLOVER -> getString(R.string.RG_AvatarShape_Clover)
            SHAPE_FLOWER -> getString(R.string.RG_AvatarShape_Flower)
            SHAPE_BURST -> getString(R.string.RG_AvatarShape_Burst)
            SHAPE_WAVE -> getString(R.string.RG_AvatarShape_Wave)
            SHAPE_DIAMOND -> getString(R.string.RG_AvatarShape_Diamond)
            SHAPE_HEXAGON -> getString(R.string.RG_AvatarShape_Hexagon)
            SHAPE_HEART -> getString(R.string.RG_AvatarShape_Heart)
            SHAPE_ARCH -> getString(R.string.RG_AvatarShape_Arch)
            else -> getString(R.string.RG_AvatarShape_Circle)
        }
    }

    @JvmStatic
    fun isCustomShapeActive(): Boolean {
        val override = currentOverrideOrNeg(threadCache.get()!!)
        if (override >= 0) return override != SHAPE_CIRCLE
        return CherrygramAppearanceConfig.avatarShape != SHAPE_CIRCLE
    }

    @JvmStatic
    fun drawShapedBitmapRect(canvas: Canvas, rect: RectF, radius: Float, paint: Paint, isAvatar: Boolean) {
        // Round geometry is shared by video notes, sticker icons and avatars.
        // Require semantic intent from the receiver before reading the global setting.
        if (!isAvatar) {
            canvas.drawRoundRect(rect, radius, radius, paint)
            return
        }
        val shape = CherrygramAppearanceConfig.avatarShape
        val cache = threadCache.get()!!
        val override = currentOverrideOrNeg(cache)
        val effectiveShape = if (override >= 0) override else shape
        if (effectiveShape == SHAPE_CIRCLE) {
            canvas.drawRoundRect(rect, radius, radius, paint)
            return
        }
        val minDim = minOf(rect.width(), rect.height())
        if (minDim <= 0f || radius < minDim * 0.40f) {
            canvas.drawRoundRect(rect, radius, radius, paint)
            return
        }
        // Offset the Path instead of calling canvas.translate(), because BitmapShader's
        // localMatrix already encodes view-space coordinates; translating canvas shifts the bitmap!
        val origin = obtainOriginPath(effectiveShape, rect.width(), rect.height(), cache)
        val path = cache.scratch
        path.set(origin)
        if (rect.left != 0f || rect.top != 0f) {
            path.offset(rect.left, rect.top)
        }
        canvas.drawPath(path, paint)
    }

    @JvmStatic
    fun drawShapedCircle(canvas: Canvas, cx: Float, cy: Float, radius: Float, paint: Paint) {
        val cache = threadCache.get()!!
        val override = currentOverrideOrNeg(cache)
        val shape = if (override >= 0) override else CherrygramAppearanceConfig.avatarShape
        if (shape == SHAPE_CIRCLE || radius <= 0f) {
            canvas.drawCircle(cx, cy, radius, paint)
            return
        }
        val size = radius * 2f
        val origin = obtainOriginPath(shape, size, size, cache)
        val path = cache.scratch
        path.set(origin)
        val dx = cx - radius
        val dy = cy - radius
        if (dx != 0f || dy != 0f) {
            path.offset(dx, dy)
        }
        canvas.drawPath(path, paint)
    }

    @JvmStatic
    fun obtainOriginPath(shape: Int, width: Float, height: Float): Path {
        return obtainOriginPath(shape, width, height, threadCache.get()!!)
    }

    private fun obtainOriginPath(shape: Int, width: Float, height: Float, cache: PathCache): Path {
        val wq = (width * 4f).toInt().coerceAtLeast(1).toLong() and 0xFFFFFL
        val hq = (height * 4f).toInt().coerceAtLeast(1).toLong() and 0xFFFFFL
        val key = ((shape.toLong() and 0xFL) shl 48) or (wq shl 24) or hq
        for (i in 0 until CACHE_CAPACITY) {
            if (cache.keys[i] == key) {
                return cache.paths[i]
            }
        }
        val idx = cache.cursor
        cache.cursor = (cache.cursor + 1) % CACHE_CAPACITY
        cache.keys[idx] = key
        val path = cache.paths[idx]
        buildShapePath(path, shape, 0f, 0f, width, height)
        return path
    }

    @JvmStatic
    fun obtainPath(shape: Int, left: Float, top: Float, width: Float, height: Float): Path {
        val out = Path(obtainOriginPath(shape, width, height))
        if (left != 0f || top != 0f) {
            out.offset(left, top)
        }
        return out
    }

    internal fun buildShapePath(path: Path, shape: Int, left: Float, top: Float, w: Float, h: Float) {
        path.rewind()
        val cx = left + w * 0.5f
        val cy = top + h * 0.5f
        val r = minOf(w, h) * 0.5f
        when (shape) {
            SHAPE_ROUNDED_SQUARE -> {
                val corner = minOf(w, h) * 0.24f
                path.addRoundRect(left, top, left + w, top + h, corner, corner, Path.Direction.CW)
            }
            SHAPE_SQUIRCLE -> {
                val rx = w * 0.5f
                val ry = h * 0.5f
                val steps = 36
                for (i in 0 until steps) {
                    val t = (2.0 * PI * i) / steps
                    val ct = cos(t)
                    val st = sin(t)
                    val x = cx + rx * signPow(ct, 0.58)
                    val y = cy + ry * signPow(st, 0.58)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            SHAPE_COOKIE -> buildPolarPetalPath(path, cx, cy, r, 9, 0.085f, 0.0f)
            SHAPE_CLOVER -> buildPolarPetalPath(path, cx, cy, r, 4, 0.16f, (PI / 4.0).toFloat())
            SHAPE_FLOWER -> buildPolarPetalPath(path, cx, cy, r, 8, 0.12f, 0.0f)
            SHAPE_BURST -> buildBurstPath(path, cx, cy, r, 12, 0.80f)
            SHAPE_WAVE -> buildPolarPetalPath(path, cx, cy, r, 6, 0.11f, (PI / 6.0).toFloat())
            SHAPE_DIAMOND -> {
                val steps = 40
                val rx = r * 0.96f
                for (i in 0 until steps) {
                    val t = (2.0 * PI * i) / steps
                    val ct = cos(t)
                    val st = sin(t)
                    val x = cx + rx * signPow(ct, 1.35)
                    val y = cy + rx * signPow(st, 1.35)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            SHAPE_HEXAGON -> buildPolygonRoundedPath(path, cx, cy, r * 0.96f, 6, -PI / 2.0)
            SHAPE_HEART -> {
                val steps = 56
                val sx = r * 0.056f
                val sy = r * 0.060f
                val yOffset = r * 0.09f
                for (i in 0 until steps) {
                    val t = (2.0 * PI * i) / steps
                    val sinT = sin(t)
                    val hx = 16.0 * sinT * sinT * sinT
                    val hy = -(13.0 * cos(t) - 5.0 * cos(2.0 * t) - 2.0 * cos(3.0 * t) - cos(4.0 * t))
                    val x = cx + (hx * sx).toFloat()
                    val y = cy + yOffset + (hy * sy).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            SHAPE_ARCH -> {
                val topRad = w * 0.5f
                val bottomRad = minOf(w, h) * 0.16f
                val radii = floatArrayOf(topRad, topRad, topRad, topRad, bottomRad, bottomRad, bottomRad, bottomRad)
                path.addRoundRect(left, top, left + w, top + h, radii, Path.Direction.CW)
            }
            else -> path.addCircle(cx, cy, r, Path.Direction.CW)
        }
    }

    private fun signPow(v: Double, exp: Double): Float {
        val sign = if (v < 0.0) -1.0 else 1.0
        return (sign * Math.pow(Math.abs(v), exp)).toFloat()
    }

    private fun buildPolarPetalPath(path: Path, cx: Float, cy: Float, r: Float, lobes: Int, amp: Float, phase: Float) {
        val steps = 72
        val base = r * (1.0f - amp)
        for (i in 0 until steps) {
            val theta = (2.0 * PI * i) / steps
            val rad = base * (1.0f + amp * cos(lobes * theta + phase).toFloat())
            val x = cx + rad * cos(theta).toFloat()
            val y = cy + rad * sin(theta).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    private fun buildBurstPath(path: Path, cx: Float, cy: Float, r: Float, points: Int, innerRatio: Float) {
        val total = points * 2
        val innerR = r * innerRatio
        for (i in 0 until total) {
            val theta = (2.0 * PI * i) / total - PI / 2.0
            val rad = if (i % 2 == 0) r else innerR
            val x = cx + rad * cos(theta).toFloat()
            val y = cy + rad * sin(theta).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    private fun buildPolygonRoundedPath(path: Path, cx: Float, cy: Float, r: Float, sides: Int, startAngle: Double) {
        val cornerPull = 0.18f
        for (i in 0 until sides) {
            val a0 = startAngle + (2.0 * PI * i) / sides
            val a1 = startAngle + (2.0 * PI * (i + 1)) / sides
            val vx0 = cx + r * cos(a0).toFloat()
            val vy0 = cy + r * sin(a0).toFloat()
            val vx1 = cx + r * cos(a1).toFloat()
            val vy1 = cy + r * sin(a1).toFloat()
            val p0x = vx0 + (vx1 - vx0) * cornerPull
            val p0y = vy0 + (vy1 - vy0) * cornerPull
            val p1x = vx1 - (vx1 - vx0) * cornerPull
            val p1y = vy1 - (vy1 - vy0) * cornerPull
            if (i == 0) {
                val prevA = startAngle + (2.0 * PI * (sides - 1)) / sides
                val pvx = cx + r * cos(prevA).toFloat()
                val pvy = cy + r * sin(prevA).toFloat()
                val preX = vx0 - (vx0 - pvx) * cornerPull
                val preY = vy0 - (vy0 - pvy) * cornerPull
                path.moveTo(preX, preY)
            }
            path.quadTo(vx0, vy0, p0x, p0y)
            path.lineTo(p1x, p1y)
        }
        path.close()
    }
}
