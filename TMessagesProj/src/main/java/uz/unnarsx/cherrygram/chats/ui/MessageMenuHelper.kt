package uz.unnarsx.cherrygram.chats.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.util.SparseArray
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessageObject
import org.telegram.ui.ActionBar.ActionBarPopupWindow
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ChatActivity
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
