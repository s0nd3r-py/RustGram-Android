package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.widget.FrameLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/**
 * Native Telegram-styled preview header matching ThemePreviewMessagesCell:
 * renders the active chat wallpaper gradient and authentic incoming/outgoing
 * message bubbles so Clawd can walk, jump, sip coffee, read with a magnifier,
 * or be grabbed and tossed directly inside Appearance Preferences.
 */
class ClawdPetPreviewView(
    context: Context,
    private val resourcesProvider: Theme.ResourcesProvider?
) : FrameLayout(context) {

    val overlayView = ChatPetOverlayView(context, previewMode = true)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dividerPaint = Paint()
    private val bubbleShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleInPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleOutPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = AndroidUtilities.dp(14f).toFloat()
        typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
    }
    private val textOutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = AndroidUtilities.dp(14f).toFloat()
        typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
    }
    private val timeInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = AndroidUtilities.dp(11f).toFloat()
        typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
    }
    private val timeOutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = AndroidUtilities.dp(11f).toFloat()
        typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = AndroidUtilities.dp(1.4f).toFloat()
    }

    private val bubble1Rect = RectF()
    private val bubble2Rect = RectF()
    private val checkPath = Path()
    private var lastW = -1
    private var lastH = -1
    private var lastWp1 = 0
    private var lastWp2 = 0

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
        updateState()
    }

    fun updateState() {
        val enabled = CherrygramAppearanceConfig.clawdPetMode != CherrygramAppearanceConfig.CLAWD_MODE_OFF
        val companionPreview = enabled && CherrygramAppearanceConfig.clawdCompanionMode != CherrygramAppearanceConfig.CLAWD_COMPANION_OFF
        overlayView.alpha = if (enabled) 1.0f else 0.40f
        overlayView.setCompanionSync(
            active = companionPreview,
            companionTyping = false,
            pairSeed = 0x5247_5052_4556L,
            isLowerId = true,
            serverTimeSec = System.currentTimeMillis() / 1000.0
        )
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

        val bg = Theme.getCachedWallpaperNonBlocking()
        if (bg != null) {
            bg.setBounds(0, 0, width, height)
            bg.draw(canvas)
        } else {
            val c1 = getThemedColor(Theme.key_chat_wallpaper_gradient_to1).let {
                if (it != 0) it else getThemedColor(Theme.key_chat_wallpaper)
            }
            val c2 = getThemedColor(Theme.key_chat_wallpaper_gradient_to2).let {
                if (it != 0) it else c1
            }
            if (lastW != width || lastH != height || lastWp1 != c1 || lastWp2 != c2) {
                lastW = width
                lastH = height
                lastWp1 = c1
                lastWp2 = c2
                bgPaint.shader = LinearGradient(0f, 0f, w, h, c1, c2, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, w, h, bgPaint)
        }

        val rad = AndroidUtilities.dp(SharedConfig.bubbleRadius.coerceIn(6, 20).toFloat()).toFloat()
        val b1Left = AndroidUtilities.dp(16f).toFloat()
        val b1Right = (w * 0.62f).coerceAtLeast(AndroidUtilities.dp(160f).toFloat())
        val b1Top = h * 0.56f
        val b1Bottom = h * 0.87f

        val b2Left = (w * 0.42f).coerceAtMost(w - AndroidUtilities.dp(160f).toFloat())
        val b2Right = w - AndroidUtilities.dp(16f).toFloat()
        val b2Top = h * 0.25f
        val b2Bottom = h * 0.50f

        bubbleShadowPaint.color = if (Theme.isCurrentThemeDark()) 0x24000000 else 0x16000000

        // Outgoing bubble (upper right) aligned 1:1 with ChatPetOverlayView preview coords
        bubble2Rect.set(b2Left, b2Top + AndroidUtilities.dp(1f), b2Right, b2Bottom + AndroidUtilities.dp(1f))
        canvas.drawRoundRect(bubble2Rect, rad, rad, bubbleShadowPaint)
        bubble2Rect.set(b2Left, b2Top, b2Right, b2Bottom)
        bubbleOutPaint.color = getThemedColor(Theme.key_chat_outBubble)
        canvas.drawRoundRect(bubble2Rect, rad, rad, bubbleOutPaint)

        textOutPaint.color = getThemedColor(Theme.key_chat_messageTextOut)
        timeOutPaint.color = getThemedColor(Theme.key_chat_outTimeText)
        checkPaint.color = getThemedColor(Theme.key_chat_outSentCheck)

        val outTextY = bubble2Rect.centerY() + AndroidUtilities.dp(4.5f)
        canvas.drawText("RustGram 144Hz", bubble2Rect.left + AndroidUtilities.dp(13f), outTextY, textOutPaint)
        val outTimeStr = "12:05"
        val outTimeW = timeOutPaint.measureText(outTimeStr)
        val checkX = bubble2Rect.right - AndroidUtilities.dp(24f)
        canvas.drawText(outTimeStr, checkX - outTimeW - AndroidUtilities.dp(4f), bubble2Rect.bottom - AndroidUtilities.dp(7f), timeOutPaint)

        val cy = bubble2Rect.bottom - AndroidUtilities.dp(10.5f)
        checkPath.reset()
        checkPath.moveTo(checkX, cy)
        checkPath.lineTo(checkX + AndroidUtilities.dp(2.5f), cy + AndroidUtilities.dp(2.5f))
        checkPath.lineTo(checkX + AndroidUtilities.dp(7.5f), cy - AndroidUtilities.dp(2.5f))
        checkPath.moveTo(checkX + AndroidUtilities.dp(4.5f), cy + AndroidUtilities.dp(1.2f))
        checkPath.lineTo(checkX + AndroidUtilities.dp(6.2f), cy + AndroidUtilities.dp(2.5f))
        checkPath.lineTo(checkX + AndroidUtilities.dp(11.2f), cy - AndroidUtilities.dp(2.5f))
        canvas.drawPath(checkPath, checkPaint)

        // Incoming bubble (lower left) aligned 1:1 with ChatPetOverlayView preview coords
        bubble1Rect.set(b1Left, b1Top + AndroidUtilities.dp(1f), b1Right, b1Bottom + AndroidUtilities.dp(1f))
        canvas.drawRoundRect(bubble1Rect, rad, rad, bubbleShadowPaint)
        bubble1Rect.set(b1Left, b1Top, b1Right, b1Bottom)
        bubbleInPaint.color = getThemedColor(Theme.key_chat_inBubble)
        canvas.drawRoundRect(bubble1Rect, rad, rad, bubbleInPaint)

        textInPaint.color = getThemedColor(Theme.key_chat_messageTextIn)
        timeInPaint.color = getThemedColor(Theme.key_chat_inTimeText)

        val inTextY = bubble1Rect.centerY() + AndroidUtilities.dp(4.5f)
        canvas.drawText("Catch & toss Clawd!", bubble1Rect.left + AndroidUtilities.dp(13f), inTextY, textInPaint)
        val inTimeStr = "12:04"
        val inTimeW = timeInPaint.measureText(inTimeStr)
        canvas.drawText(inTimeStr, bubble1Rect.right - AndroidUtilities.dp(12f) - inTimeW, bubble1Rect.bottom - AndroidUtilities.dp(7f), timeInPaint)

        dividerPaint.color = getThemedColor(Theme.key_divider)
        canvas.drawRect(0f, h - 1f, w, h, dividerPaint)
    }
}
