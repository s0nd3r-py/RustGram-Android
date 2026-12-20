package me.s0nd3r.rustgram.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.Theme
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/**
 * Lightweight live preview banner for Appearance settings showing the active
 * avatar shape, bubble corner radius, and theme colors in real time.
 */
class RustAppearancePreviewView(
    context: Context,
    private val resourcesProvider: Theme.ResourcesProvider? = null
) : View(context) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inBubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outBubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val avatarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clipPath = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(dp(116f), MeasureSpec.EXACTLY)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padX = dp(16f).toFloat()
        val padY = dp(12f).toFloat()
        val accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider)
        val surface = Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider)
        val inBg = Theme.getColor(Theme.key_chat_inBubble, resourcesProvider)
        val outBg = Theme.getColor(Theme.key_chat_outBubble, resourcesProvider)
        val ink = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider)

        bgPaint.color = surface
        rect.set(padX, padY, w - padX, h - padY)
        canvas.drawRoundRect(rect, dp(18f).toFloat(), dp(18f).toFloat(), bgPaint)

        // Subtle tinted inner chat backdrop
        val innerPad = dp(6f).toFloat()
        rect.inset(innerPad, innerPad)
        bgPaint.color = Color.argb(if (Theme.isCurrentThemeDark()) 40 else 18, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawRoundRect(rect, dp(13f).toFloat(), dp(13f).toFloat(), bgPaint)

        val bubbleR = dp(SharedConfig.bubbleRadius.toFloat().coerceIn(4f, 24f)).toFloat()

        // Live avatar shape preview
        val avatarSize = dp(40f).toFloat()
        val avLeft = rect.left + dp(12f)
        val avTop = rect.centerY() - avatarSize * 0.5f
        rect.set(avLeft, avTop, avLeft + avatarSize, avTop + avatarSize)
        avatarPaint.color = accent
        clipPath.reset()
        RustAvatarShapeHelper.buildShapePath(clipPath, CherrygramAppearanceConfig.avatarShape, avLeft, avTop, avatarSize, avatarSize)
        canvas.drawPath(clipPath, avatarPaint)

        // Initials bar inside avatar
        linePaint.color = Color.WHITE
        val avCx = rect.centerX()
        val avCy = rect.centerY()
        linePaint.alpha = 235
        canvas.drawRoundRect(avCx - dp(8f), avCy - dp(3f), avCx + dp(8f), avCy + dp(3f), dp(3f).toFloat(), dp(3f).toFloat(), linePaint)

        // Incoming bubble
        val bubbleLeft = avLeft + avatarSize + dp(12f)
        val inW = (w * 0.44f).coerceAtLeast(dp(120f).toFloat())
        val inTop = padY + dp(18f)
        val inH = dp(32f).toFloat()
        inBubblePaint.color = inBg
        rect.set(bubbleLeft, inTop, bubbleLeft + inW, inTop + inH)
        canvas.drawRoundRect(rect, bubbleR, bubbleR, inBubblePaint)

        linePaint.color = ink
        linePaint.alpha = 110
        canvas.drawRoundRect(
            bubbleLeft + dp(12f), inTop + dp(13f),
            bubbleLeft + inW - dp(24f), inTop + dp(19f),
            dp(3f).toFloat(), dp(3f).toFloat(), linePaint
        )

        // Outgoing bubble
        val outW = (w * 0.36f).coerceAtLeast(dp(100f).toFloat())
        val outRight = w - padX - innerPad - dp(12f)
        val outTop = inTop + inH + dp(8f)
        val outH = dp(30f).toFloat()
        outBubblePaint.color = outBg
        rect.set(outRight - outW, outTop, outRight, outTop + outH)
        canvas.drawRoundRect(rect, bubbleR, bubbleR, outBubblePaint)

        linePaint.color = if (Theme.isCurrentThemeDark()) Color.WHITE else ink
        linePaint.alpha = 135
        canvas.drawRoundRect(
            outRight - outW + dp(12f), outTop + dp(12f),
            outRight - dp(18f), outTop + dp(18f),
            dp(3f).toFloat(), dp(3f).toFloat(), linePaint
        )
    }
}
