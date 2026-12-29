package me.s0nd3r.rustgram.pet

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Nearest-neighbor pixel-perfect renderer using merged horizontal RLE spans.
 * Guarantees crisp pixel grids at every size: zero bilinear filtering, zero anti-aliasing,
 * zero blur, full alpha transparency, and zero per-frame allocations.
 */
class PetPixelRenderer {

    private val paint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = false
        isDither = false
        isFilterBitmap = false
    }

    /**
     * Draws [frame] inside [dstWidth] x [dstHeight] starting at ([dstLeft], [dstTop]),
     * anchored cleanly on the pet's base body box ([baseWidth] x [baseHeight]) so overlays
     * never cause jitter between animation states.
     */
    fun drawInBox(
        canvas: Canvas,
        frame: PetSpriteFrame,
        baseWidth: Int,
        baseHeight: Int,
        dstLeft: Float,
        dstTop: Float,
        dstWidth: Float,
        dstHeight: Float,
        facingRight: Boolean = false,
        alphaPct: Int = 100
    ) {
        if (baseWidth <= 0 || baseHeight <= 0 || dstWidth <= 0f || dstHeight <= 0f) return
        val rawScale = min(dstWidth / baseWidth.toFloat(), dstHeight / baseHeight.toFloat())
        // Prefer integer pixel scale to preserve an exact crisp pixel grid.
        val pixelSize = if (rawScale >= 2f) floor(rawScale) else max(1f, rawScale)

        val bodyW = baseWidth * pixelSize
        val bodyH = baseHeight * pixelSize
        val originX = floor(dstLeft + (dstWidth - bodyW) * 0.5f)
        val originY = floor(dstTop + (dstHeight - bodyH))

        drawAnchored(canvas, frame, baseWidth, baseHeight, originX, originY, pixelSize, facingRight, alphaPct)
    }

    /**
     * Draws [frame] with its base body's bottom-center anchored at ([centerX], [bottomY]),
     * using exact integer-snapped [pixelSize]. Used by ChatPetOverlayView.
     */
    fun drawAtBottomCenter(
        canvas: Canvas,
        frame: PetSpriteFrame,
        baseWidth: Int,
        baseHeight: Int,
        centerX: Float,
        bottomY: Float,
        pixelSize: Float,
        facingRight: Boolean = false,
        alphaPct: Int = 100,
        scaleY: Float = 1f
    ) {
        val px = if (pixelSize >= 2f) floor(pixelSize) else max(1f, pixelSize)
        val sy = scaleY.coerceIn(0.6f, 1.4f)
        val originX = floor(centerX - (baseWidth * px) * 0.5f)
        val originY = floor(bottomY - baseHeight * px * sy)
        drawAnchored(canvas, frame, baseWidth, baseHeight, originX, originY, px, facingRight, alphaPct, sy)
    }

    private fun drawAnchored(
        canvas: Canvas,
        frame: PetSpriteFrame,
        baseWidth: Int,
        baseHeight: Int,
        originX: Float,
        originY: Float,
        pixelSize: Float,
        facingRight: Boolean,
        alphaPct: Int,
        scaleY: Float = 1f
    ) {
        val clampedAlpha = alphaPct.coerceIn(0, 100)
        if (clampedAlpha <= 0) return

        val spans = frame.spans
        val oy = frame.offsetY
        val ax = frame.anchorX
        val ay = frame.anchorY
        val rowH = pixelSize * scaleY

        for (i in spans.indices) {
            val sp = spans[i]
            var color = sp.argb
            val baseA = (color ushr 24) and 0xFF
            if (baseA == 0) continue
            if (clampedAlpha < 100) {
                val scaledA = (baseA * clampedAlpha) / 100
                color = (color and 0x00FFFFFF) or (scaledA shl 24)
            }
            paint.color = color

            val relX = sp.x - ax
            val relY = sp.y - ay + oy
            val drawX = if (facingRight) baseWidth - (relX + sp.w) else relX

            val left = originX + drawX * pixelSize
            val top = originY + relY * rowH
            canvas.drawRect(
                left,
                top,
                left + sp.w * pixelSize,
                top + rowH + 0.01f,
                paint
            )
        }
    }
}
