package uz.unnarsx.cherrygram.chats.ui;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.LayoutHelper;

import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig;

public class MessageMenuCompactView extends LinearLayout {

    public static boolean allowCompactStyle() {
        return CherrygramMessagesConfig.INSTANCE.getMsgMenuItemsCompactView();
    }

    public MessageMenuCompactView(
            ChatActivity chatActivity,
            MessageObject selectedObject,
            int optionsCount,
            boolean allowReply,
            boolean allowEdit,
            boolean allowForward,
            boolean allowCopy,
            boolean allowCopyPhoto,
            boolean allowCopyLink,
            boolean allowDelete
    ) {
        super(chatActivity.getParentActivity());
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4));

        Theme.ResourcesProvider resourcesProvider = chatActivity.getResourceProvider();
        int iconColor = Theme.getColor(Theme.key_actionBarDefaultSubmenuItemIcon, resourcesProvider);

        if (allowReply) {
            addCompactButton(getContext(), chatActivity, R.drawable.menu_reply, ChatActivity.OPTION_REPLY, iconColor);
        }
        if (allowCopy) {
            addCompactButton(getContext(), chatActivity, R.drawable.msg_copy, ChatActivity.OPTION_COPY, iconColor);
        }
        if (allowCopyLink) {
            addCompactButton(getContext(), chatActivity, R.drawable.msg_link, ChatActivity.OPTION_COPY_LINK, iconColor);
        }
        if (allowForward) {
            addCompactButton(getContext(), chatActivity, R.drawable.msg_forward, ChatActivity.OPTION_FORWARD, iconColor);
        }
        if (allowEdit) {
            addCompactButton(getContext(), chatActivity, R.drawable.msg_edit, ChatActivity.OPTION_EDIT, iconColor);
        }
        if (allowDelete) {
            addCompactButton(getContext(), chatActivity, R.drawable.msg_delete, ChatActivity.OPTION_DELETE, iconColor);
        }
    }

    private void addCompactButton(Context context, ChatActivity chatActivity, int iconRes, int option, int iconColor) {
        ImageView btn = new ImageView(context);
        btn.setImageResource(iconRes);
        btn.setScaleType(ImageView.ScaleType.CENTER);
        btn.setColorFilter(new PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY));
        btn.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, chatActivity.getResourceProvider()), Theme.RIPPLE_MASK_CIRCLE_20DP));
        btn.setOnClickListener(v -> chatActivity.processSelectedOption(option));
        addView(btn, LayoutHelper.createLinear(40, 40, Gravity.CENTER, 2, 0, 2, 0));
    }
}
