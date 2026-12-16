package uz.unnarsx.cherrygram.chats.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.util.SparseArray
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessageObject
import org.telegram.ui.ActionBar.ActionBarPopupWindow
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ChatActivity
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Cells.TextSelectionHelper
import org.telegram.ui.Components.ChatScrimPopupContainerLayout
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.ReactionsContainerLayout
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig
import java.util.WeakHashMap

class MessageMenuHelper private constructor() {

    private val pressScales = WeakHashMap<View, Float>()
    private val pendingRunnablesLock = Any()
    private var pendingAfterClose: Runnable? = null
    private var cancelChatListNext = false
    private var menuCell: ChatMessageCell? = null
    private var menuSelection: TextSelectionHelper.ChatListTextSelectionHelper? = null
    private var selectionParent: ViewGroup? = null
    private var selectionOverlay: View? = null
    private var selectingText = false
    private val selectionLocation = IntArray(2)

    /** Used by the message cell delegate so Telegram draws selection in the real bubble. */
    fun getMenuTextSelectionHelper(): TextSelectionHelper.ChatListTextSelectionHelper? = menuSelection

    private fun clearMenuSelection() {
        menuSelection?.cancelTextSelectionRunnable()
        menuSelection?.cancelAllAnimators()
        menuSelection?.clear(true)
        selectionOverlay?.let { selectionParent?.removeView(it) }
        menuCell?.invalidate()
        menuSelection = null
        menuCell = null
        selectionOverlay = null
        selectionParent = null
        selectingText = false
    }

    /** Popup events use their own window coordinates; selection operates in the activity decor. */
    fun checkMenuTextSelectionTap(event: MotionEvent): Boolean {
        val cell = menuCell ?: return false
        val helper = menuSelection ?: return false
        val parent = selectionParent ?: return false
        val overlay = helper.getOverlayView(cell.context)
        val mapped = MotionEvent.obtain(event)
        try {
            parent.getLocationOnScreen(selectionLocation)
            mapped.setLocation(event.rawX - selectionLocation[0], event.rawY - selectionLocation[1])
            if (helper.isInSelectionMode && overlay.onTouchEvent(mapped)) return true
            if (event.actionMasked != MotionEvent.ACTION_DOWN) {
                val consumed = selectingText
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    selectingText = false
                }
                return consumed
            }

            cell.getLocationOnScreen(selectionLocation)
            val textX = if (cell.hasCaptionLayout()) cell.captionX else cell.textX.toFloat()
            val textY = if (cell.hasCaptionLayout()) cell.captionY else cell.textY.toFloat()
            val x = event.rawX - selectionLocation[0] - textX
            val y = event.rawY - selectionLocation[1] - textY
            val message = cell.messageObject ?: return false
            val blocks = if (cell.hasCaptionLayout()) cell.captionLayout.textLayoutBlocks else message.textLayoutBlocks
            val text = if (cell.hasCaptionLayout()) cell.captionLayout.text else message.messageText
            if (blocks == null || text.isNullOrEmpty()) return false
            for (block in blocks) {
                val layout = block.textLayout ?: continue
                val blockY = block.textYOffset(blocks, cell.transitionParams) + block.padTop
                val localY = y - blockY
                if (localY < 0 || localY >= layout.height) continue
                val line = layout.getLineForVertical(localY.toInt())
                val rtlOffset = if (cell.hasCaptionLayout()) cell.captionLayout.textXOffset else message.textXOffset
                var blockX = if (block.isRtl) -kotlin.math.ceil(rtlOffset.toDouble()).toFloat() else 0f
                if (block.quote) blockX += AndroidUtilities.dp(10f)
                if (block.code && !block.quote) blockX += AndroidUtilities.dp(if (block.compactCode) MessageObject.TextLayoutBlock.COMPACT_CODE_HPAD.toFloat() else 8f)
                val localX = x - blockX
                if (localX < layout.getLineLeft(line) || localX > layout.getLineRight(line)) continue
                val offset = (block.charactersOffset + layout.getOffsetForHorizontal(line, localX)).coerceIn(0, text.length - 1)
                if (text[offset].isWhitespace()) return false
                var start = if (Character.isLowSurrogate(text[offset]) && offset > 0 && Character.isHighSurrogate(text[offset - 1])) offset - 1 else offset
                var end = start + Character.charCount(Character.codePointAt(text, start))
                if (TextSelectionHelper.isInterruptedCharacter(text[offset])) {
                    while (start > 0 && TextSelectionHelper.isInterruptedCharacter(text[start - 1])) start--
                    while (end < text.length && TextSelectionHelper.isInterruptedCharacter(text[end])) end++
                }
                helper.setIsDescription(false)
                helper.setIsFactCheck(false)
                helper.setIsRich(false)
                helper.setMaybeTextCord(textX.toInt(), textY.toInt())
                helper.setMessageObject(cell)
                helper.select(cell, start, end)
                helper.updateTextPosition(textX.toInt(), textY.toInt())
                helper.finishOneTouchSelection()
                selectingText = true
                cancelChatListNext = true
                cell.invalidate()
                return true
            }
            return false
        } finally {
            mapped.recycle()
        }
    }

    fun allowNewMessageMenu(): Boolean {
        return CherrygramMessagesConfig.blurMessageMenuBackground
    }

    fun allowNewMessageMenu(messageObject: MessageObject?): Boolean {
        return allowNewMessageMenu() && messageObject != null
    }

    fun openMenuByLongPress(): Boolean {
        return CherrygramMessagesConfig.msgMenuOpenByLongPress
    }

    fun getLongPressDuration(): Int {
        return if (openMenuByLongPress()) LONG_PRESS_DURATION.toInt() else ViewConfiguration.getLongPressTimeout()
    }

    fun showGap(): Boolean {
        return true
    }

    fun createGap(context: Context, resourcesProvider: Theme.ResourcesProvider?): View {
        return View(context).apply {
            setBackgroundColor(getMessageMenuGapColor(resourcesProvider))
        }
    }

    fun activatePress(view: View?) {
        setMessagePressed(view, true)
    }

    fun releasePress(view: View?) {
        setMessagePressed(view, false)
    }

    fun setMessagePressed(view: View?, pressed: Boolean) {
        if (view == null) {
            return
        }
        if (pressed) {
            pressScales[view] = 0.96f
        } else {
            pressScales.remove(view)
        }
        view.invalidate()
    }

    fun applyPressScale(canvas: Canvas?, child: View?) {
        if (canvas == null || child == null) {
            return
        }
        val scale = pressScales[child]
        if (scale != null && scale < 1.0f) {
            val cx = child.left + child.width * 0.5f
            val cy = child.top + child.height * 0.5f
            canvas.scale(scale, scale, cx, cy)
        }
    }

    fun onChatListTouchEvent(ev: MotionEvent?): Boolean {
        if (ev != null && ev.actionMasked == MotionEvent.ACTION_UP && pressScales.isNotEmpty()) {
            pressScales.clear()
        }
        return false
    }

    fun takeChatListCancel(): Boolean {
        val value = cancelChatListNext
        cancelChatListNext = false
        return value
    }

    fun drawCopyInChat(canvas: Canvas?, listView: View?) {
    }

    fun getCloseAnimationDuration(): Int {
        return if (CherrygramMessagesConfig.fixMsgMenuAnimation) 180 else 220
    }

    fun createMenu(
        chatActivity: ChatActivity?,
        v: View?,
        container: ChatScrimPopupContainerLayout?,
        reactionsLayout: ReactionsContainerLayout?,
        message: MessageObject?,
        popupLayout: ActionBarPopupWindow.ActionBarPopupWindowLayout?
    ) {
        if (container == null) {
            return
        }
        clearMenuSelection()
        val decor = chatActivity?.parentActivity?.window?.decorView as? ViewGroup
        if (v is ChatMessageCell && decor != null && message != null) {
            menuCell = v
            selectionParent = decor
            menuSelection = chatActivity.createMessageMenuTextSelectionHelper().also { helper ->
                helper.setParentView(decor)
                helper.setInvalidateParent()
                val overlay = helper.getOverlayView(v.context)
                selectionOverlay = overlay
                decor.addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) = Unit
                    override fun onViewDetachedFromWindow(view: View) {
                        if (menuSelection === helper) clearMenuSelection()
                        container.removeOnAttachStateChangeListener(this)
                    }
                })
            }
        }
        val pad = 22
        if (reactionsLayout != null) {
            val topDp = (reactionsLayout.topOffset / AndroidUtilities.density).toInt()
            val rParams = LayoutHelper.createLinear(
                LayoutHelper.MATCH_PARENT,
                52 + topDp + pad,
                Gravity.RIGHT,
                0,
                8,
                0,
                -10
            )
            container.addView(reactionsLayout, rParams)
            container.setReactionsLayout(reactionsLayout)
            container.clipChildren = false
        }
        if (popupLayout != null) {
            val horizontal = if (reactionsLayout != null) 16 else 0
            val rightMargin = if (reactionsLayout != null) 36 else 0
            container.addView(
                popupLayout,
                LayoutHelper.createLinearRelatively(
                    LayoutHelper.WRAP_CONTENT.toFloat(),
                    LayoutHelper.WRAP_CONTENT.toFloat(),
                    Gravity.LEFT,
                    horizontal.toFloat(),
                    0f,
                    rightMargin.toFloat(),
                    0f
                )
            )
            container.setPopupWindowLayout(popupLayout)
        }
    }

    fun hideMessageView(
        v: View?,
        chatActivity: ChatActivity?,
        chatAdapter: RecyclerView.Adapter<*>?,
        message: MessageObject?,
        activity: Activity?,
        hide: Boolean
    ) {
        hideMessageView(v, chatActivity, chatAdapter, message, activity, hide, true)
    }

    fun hideMessageView(
        v: View?,
        chatActivity: ChatActivity?,
        chatAdapter: RecyclerView.Adapter<*>?,
        message: MessageObject?,
        activity: Activity?,
        hide: Boolean,
        animated: Boolean
    ) {
        // ChatActivity draws scrimView directly above the dimmed/blurred backdrop;
        // hiding v with alpha = 0 made the highlighted selected message vanish completely.
        if (v != null && v.alpha != 1.0f) {
            v.alpha = 1.0f
        }
        if (!hide) {
            clearMenuSelection()
            val runnable: Runnable?
            synchronized(pendingRunnablesLock) {
                runnable = pendingAfterClose
                pendingAfterClose = null
            }
            if (runnable != null) {
                AndroidUtilities.runOnUIThread(runnable)
            }
        }
    }

    fun runAfterMenuClosed(runnable: Runnable?) {
        if (runnable == null) {
            return
        }
        synchronized(pendingRunnablesLock) {
            pendingAfterClose = runnable
        }
        AndroidUtilities.runOnUIThread({
            val pending: Runnable?
            synchronized(pendingRunnablesLock) {
                pending = pendingAfterClose
                pendingAfterClose = null
            }
            pending?.run()
        }, getCloseAnimationDuration().toLong())
    }

    class MaxHeightLinearLayout(context: Context) : LinearLayout(context) {
        private var maxWidth = Int.MAX_VALUE
        private var maxHeight = Int.MAX_VALUE

        fun setMaxWidth(maxWidth: Int) {
            if (maxWidth > 0 && this.maxWidth != maxWidth) {
                this.maxWidth = maxWidth
                requestLayout()
            }
        }

        fun setMaxHeight(maxHeight: Int) {
            if (maxHeight > 0 && this.maxHeight != maxHeight) {
                this.maxHeight = maxHeight
                requestLayout()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            var wSpec = widthMeasureSpec
            var hSpec = heightMeasureSpec
            if (maxWidth < Int.MAX_VALUE && MeasureSpec.getSize(widthMeasureSpec) > maxWidth) {
                wSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.getMode(widthMeasureSpec))
            }
            if (maxHeight < Int.MAX_VALUE && MeasureSpec.getSize(heightMeasureSpec) > maxHeight) {
                hSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
            }
            super.onMeasure(wSpec, hSpec)
        }
    }

    companion object {
        const val LONG_PRESS_DURATION: Long = 260L
        private val INSTANCES = SparseArray<MessageMenuHelper>()

        @JvmStatic
        fun getInstance(currentAccount: Int): MessageMenuHelper {
            synchronized(INSTANCES) {
                var instance = INSTANCES[currentAccount]
                if (instance == null) {
                    instance = MessageMenuHelper()
                    INSTANCES.put(currentAccount, instance)
                }
                return instance
            }
        }

        @JvmStatic
        fun getMessageMenuBackgroundColor(resourcesProvider: Theme.ResourcesProvider?): Int {
            return Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground, resourcesProvider)
        }

        @JvmStatic
        fun getMessageMenuGapColor(resourcesProvider: Theme.ResourcesProvider?): Int {
            return Theme.multAlpha(Theme.getColor(Theme.key_actionBarDefaultSubmenuItem, resourcesProvider), 0.06f)
        }

        @JvmStatic
        fun isMenuOnRight(v: View?, message: MessageObject?): Boolean {
            return message != null && message.isOutOwner
        }
    }
}
