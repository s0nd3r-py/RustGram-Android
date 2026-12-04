package uz.unnarsx.cherrygram.chats.ui

import android.content.Context
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessageObject
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ChatActivity
import org.telegram.ui.Components.LayoutHelper
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig

open class MessageMenuCompactView(
    chatActivity: ChatActivity,
    selectedObject: MessageObject?,
    optionsCount: Int,
    allowReply: Boolean,
    allowEdit: Boolean,
    allowForward: Boolean,
    allowCopy: Boolean,
    allowCopyPhoto: Boolean,
    allowCopyLink: Boolean,
    allowDelete: Boolean
) : LinearLayout(chatActivity.parentActivity) {

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(
            AndroidUtilities.dp(6f),
            AndroidUtilities.dp(4f),
            AndroidUtilities.dp(6f),
            AndroidUtilities.dp(4f)
        )

        val resourcesProvider = chatActivity.resourceProvider
        val iconColor = Theme.getColor(Theme.key_actionBarDefaultSubmenuItemIcon, resourcesProvider)

        if (allowReply) {
            addCompactButton(context, chatActivity, R.drawable.menu_reply, ChatActivity.OPTION_REPLY, iconColor)
        }
        if (allowCopy) {
            addCompactButton(context, chatActivity, R.drawable.msg_copy, ChatActivity.OPTION_COPY, iconColor)
        }
        if (allowCopyLink) {
            addCompactButton(context, chatActivity, R.drawable.msg_link, ChatActivity.OPTION_COPY_LINK, iconColor)
        }
        if (allowForward) {
            addCompactButton(context, chatActivity, R.drawable.msg_forward, ChatActivity.OPTION_FORWARD, iconColor)
        }
        if (allowEdit) {
            addCompactButton(context, chatActivity, R.drawable.msg_edit, ChatActivity.OPTION_EDIT, iconColor)
        }
        if (allowDelete) {
            addCompactButton(context, chatActivity, R.drawable.msg_delete, ChatActivity.OPTION_DELETE, iconColor)
        }
    }

    private fun addCompactButton(
        context: Context,
        chatActivity: ChatActivity,
        iconRes: Int,
        option: Int,
        iconColor: Int
    ) {
        val btn = ImageView(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.CENTER
            colorFilter = PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY)
            background = Theme.createSelectorDrawable(
                Theme.getColor(Theme.key_listSelector, chatActivity.resourceProvider),
                Theme.RIPPLE_MASK_CIRCLE_20DP
            )
            setOnClickListener { chatActivity.processSelectedOption(option) }
        }
        addView(btn, LayoutHelper.createLinear(40, 40, Gravity.CENTER, 2, 0, 2, 0))
    }

    companion object {
        @JvmStatic
        fun allowCompactStyle(): Boolean {
            return CherrygramMessagesConfig.msgMenuItemsCompactView
        }
    }
}
