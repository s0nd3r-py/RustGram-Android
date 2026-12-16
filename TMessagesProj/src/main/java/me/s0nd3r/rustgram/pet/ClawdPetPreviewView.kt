package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.widget.FrameLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.INavigationLayout
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ThemePreviewMessagesCell
import org.telegram.ui.Components.LayoutHelper
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/**
 * Native Telegram message preview using ThemePreviewMessagesCell with
 * "Знаешь который час? 👋" and "Время релиза RustGram! 😎" animated emojis
 * beneath the live interactive Clawd pet overlay.
 */
class ClawdPetPreviewView(
    context: Context,
    parentLayout: INavigationLayout?,
    private val resourcesProvider: Theme.ResourcesProvider?
) : FrameLayout(context) {

    private val messagesPreview = ThemePreviewMessagesCell(
        context,
        parentLayout,
        ThemePreviewMessagesCell.TYPE_CLAWD_PREVIEW,
        0L,
        resourcesProvider
    ).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    val overlayView = ChatPetOverlayView(context, previewMode = true)
    private val dividerPaint = Paint()

    init {
        setWillNotDraw(false)
        setPadding(0, 0, 0, 0)

        addView(
            messagesPreview,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat())
        )

        overlayView.bindPreview(
            messagesContainer = messagesPreview,
            previewCells = messagesPreview.cells,
            topInset = { AndroidUtilities.dp(4f).toFloat() },
            bottomInset = { AndroidUtilities.dp(4f).toFloat() },
            isActiveFilter = { true }
        )
        overlayView.setAccentProvider { getThemedColor(Theme.key_chats_actionBackground) }
        addView(
            overlayView,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat())
        )
        updateState()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.onInterceptTouchEvent(ev)
    }

    /** Forward the owning fragment's resume/pause state, including after late creation. */
    fun setHostActive(active: Boolean) {
        overlayView.setHostActive(active)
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
        messagesPreview.invalidate()
        invalidate()
    }

    private fun getThemedColor(key: Int): Int {
        return Theme.getColor(key, resourcesProvider)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        dividerPaint.color = getThemedColor(Theme.key_divider)
        canvas.drawRect(0f, height - 1f, width.toFloat(), height.toFloat(), dividerPaint)
    }
}
