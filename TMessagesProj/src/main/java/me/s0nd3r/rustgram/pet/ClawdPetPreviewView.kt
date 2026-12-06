package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/**
 * Interactive settings preview card for Clawd Pet in Appearance Preferences.
 * Displays two stylized chat bubbles where Clawd walks, leaps, parachutes,
 * sleeps, and responds to taps with dance + pixel hearts in real time.
 */
class ClawdPetPreviewView(
    context: Context,
    private val resourcesProvider: Theme.ResourcesProvider?
) : FrameLayout(context) {

    val overlayView = ChatPetOverlayView(context, previewMode = true)
    private val hintLabel: TextView
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleInPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleOutPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val cardRect = RectF()
    private val bubble1Rect = RectF()
    private val bubble2Rect = RectF()

    init {
        setWillNotDraw(false)
        setPadding(0, 0, 0, 0)

        overlayView.bindSurface(
            topInset = { AndroidUtilities.dp(8f).toFloat() },
            bottomInset = { AndroidUtilities.dp(8f).toFloat() },
            isActiveFilter = { true }
        )
        overlayView.setAccentProvider { getThemedColor(Theme.key_chats_actionBackground) }
        addView(overlayView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))

        hintLabel = TextView(context).apply {
            textSize = 11f
            typeface = AndroidUtilities.bold()
            alpha = 0.72f
            setPadding(AndroidUtilities.dp(10f), AndroidUtilities.dp(5f), AndroidUtilities.dp(10f), 0)
        }
        addView(hintLabel, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        updateState()
    }

    fun updateState() {
        val enabled = CherrygramAppearanceConfig.clawdPetMode != CherrygramAppearanceConfig.CLAWD_MODE_OFF
        hintLabel.text = if (enabled) {
            LocaleController.getString(R.string.RG_ClawdPet_PreviewHint)
        } else {
            LocaleController.getString(R.string.RG_ClawdPet_Mode_Off)
        }
        hintLabel.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText))
        overlayView.alpha = if (enabled) 1.0f else 0.45f
        overlayView.refreshVisibility()
        invalidate()
    }

    private fun getThemedColor(key: Int): Int {
        return Theme.getColor(key, resourcesProvider)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padH = AndroidUtilities.dp(16f).toFloat()
        val padV = AndroidUtilities.dp(6f).toFloat()
        cardRect.set(padH, padV, w - padH, h - padV)

        bgPaint.color = Theme.multAlpha(getThemedColor(Theme.key_windowBackgroundWhiteBlueIcon), 0.10f)
        val radius = AndroidUtilities.dp(16f).toFloat()
        canvas.drawRoundRect(cardRect, radius, radius, bgPaint)

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Draw incoming & outgoing demo message bubbles aligned with ChatPetOverlayView preview coordinates
        bubbleInPaint.color = getThemedColor(Theme.key_chat_inBubble)
        bubbleOutPaint.color = getThemedColor(Theme.key_chat_outBubble)
        val rBubble = AndroidUtilities.dp(14f).toFloat()

        bubble1Rect.set(w * 0.10f, h * 0.66f, w * 0.56f, h * 0.88f)
        canvas.drawRoundRect(bubble1Rect, rBubble, rBubble, bubbleInPaint)

        bubble2Rect.set(w * 0.48f, h * 0.38f, w * 0.90f, h * 0.58f)
        canvas.drawRoundRect(bubble2Rect, rBubble, rBubble, bubbleOutPaint)

        // Subtle skeleton text bars inside bubbles for native Telegram aesthetic
        linePaint.color = Theme.multAlpha(getThemedColor(Theme.key_chat_messageTextIn), 0.25f)
        val barH = AndroidUtilities.dp(4f).toFloat()
        val barTop1 = bubble1Rect.top + (bubble1Rect.height() - barH) * 0.5f
        canvas.drawRoundRect(bubble1Rect.left + AndroidUtilities.dp(12f), barTop1, bubble1Rect.right - AndroidUtilities.dp(18f), barTop1 + barH, barH * 0.5f, barH * 0.5f, linePaint)

        linePaint.color = Theme.multAlpha(getThemedColor(Theme.key_chat_messageTextOut), 0.25f)
        val barTop2 = bubble2Rect.top + (bubble2Rect.height() - barH) * 0.5f
        canvas.drawRoundRect(bubble2Rect.left + AndroidUtilities.dp(12f), barTop2, bubble2Rect.right - AndroidUtilities.dp(16f), barTop2 + barH, barH * 0.5f, barH * 0.5f, linePaint)

        canvas.restore()
    }
}
