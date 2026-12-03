package uz.unnarsx.cherrygram.chats.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.ui.ActionBar.ActionBarPopupWindow;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.ChatScrimPopupContainerLayout;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ReactionsContainerLayout;

import java.util.WeakHashMap;

import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig;

public class MessageMenuHelper {

    public static final long LONG_PRESS_DURATION = 260L;

    private static final SparseArray<MessageMenuHelper> INSTANCES = new SparseArray<>();

    private final WeakHashMap<View, Float> pressScales = new WeakHashMap<>();
    private final Runnable pendingRunnablesLock = () -> {};
    private Runnable pendingAfterClose;
    private boolean cancelChatListNext;

    private MessageMenuHelper() {
    }

    public static MessageMenuHelper getInstance(int currentAccount) {
        synchronized (INSTANCES) {
            MessageMenuHelper instance = INSTANCES.get(currentAccount);
            if (instance == null) {
                instance = new MessageMenuHelper();
                INSTANCES.put(currentAccount, instance);
            }
            return instance;
        }
    }

    public boolean allowNewMessageMenu() {
        return CherrygramMessagesConfig.INSTANCE.getBlurMessageMenuBackground();
    }

    public boolean allowNewMessageMenu(MessageObject messageObject) {
        return allowNewMessageMenu() && messageObject != null;
    }

    public boolean openMenuByLongPress() {
        return CherrygramMessagesConfig.INSTANCE.getMsgMenuOpenByLongPress();
    }

    public int getLongPressDuration() {
        return openMenuByLongPress() ? (int) LONG_PRESS_DURATION : ViewConfiguration.getLongPressTimeout();
    }

    public boolean showGap() {
        return true;
    }

    public View createGap(Context context, Theme.ResourcesProvider resourcesProvider) {
        View gap = new View(context);
        gap.setBackgroundColor(getMessageMenuGapColor(resourcesProvider));
        return gap;
    }

    public void activatePress(View view) {
        setMessagePressed(view, true);
    }

    public void releasePress(View view) {
        setMessagePressed(view, false);
    }

    public void setMessagePressed(View view, boolean pressed) {
        if (view == null) {
            return;
        }
        if (pressed) {
            pressScales.put(view, 0.96f);
        } else {
            pressScales.remove(view);
        }
        view.invalidate();
    }

    public void applyPressScale(Canvas canvas, View child) {
        if (canvas == null || child == null) {
            return;
        }
        Float scale = pressScales.get(child);
        if (scale != null && scale < 1.0f) {
            float cx = child.getLeft() + child.getWidth() * 0.5f;
            float cy = child.getTop() + child.getHeight() * 0.5f;
            canvas.scale(scale, scale, cx, cy);
        }
    }

    public boolean onChatListTouchEvent(MotionEvent ev) {
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_UP && !pressScales.isEmpty()) {
            pressScales.clear();
        }
        return false;
    }

    public boolean takeChatListCancel() {
        boolean val = cancelChatListNext;
        cancelChatListNext = false;
        return val;
    }

    public void drawCopyInChat(Canvas canvas, View listView) {
    }

    public static int getMessageMenuBackgroundColor(Theme.ResourcesProvider resourcesProvider) {
        return Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground, resourcesProvider);
    }

    public static int getMessageMenuGapColor(Theme.ResourcesProvider resourcesProvider) {
        return Theme.multAlpha(Theme.getColor(Theme.key_actionBarDefaultSubmenuItem, resourcesProvider), 0.06f);
    }

    public static boolean isMenuOnRight(View v, MessageObject message) {
        return message != null && message.isOutOwner();
    }

    public int getCloseAnimationDuration() {
        return CherrygramMessagesConfig.INSTANCE.getFixMsgMenuAnimation() ? 180 : 220;
    }

    public void createMenu(
            ChatActivity chatActivity,
            View v,
            ChatScrimPopupContainerLayout container,
            ReactionsContainerLayout reactionsLayout,
            MessageObject message,
            ActionBarPopupWindow.ActionBarPopupWindowLayout popupLayout
    ) {
        if (container == null) {
            return;
        }
        int pad = 22;
        if (reactionsLayout != null) {
            LinearLayout.LayoutParams rParams = LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT,
                    (int) (52 + reactionsLayout.getTopOffset() / AndroidUtilities.density + pad),
                    Gravity.RIGHT,
                    0,
                    50,
                    0,
                    -20
            );
            container.addView(reactionsLayout, rParams);
            container.setReactionsLayout(reactionsLayout);
            container.setClipChildren(false);
        }
        if (popupLayout != null) {
            int horizontal = reactionsLayout != null ? 16 : 0;
            int rightMargin = reactionsLayout != null ? 36 : 0;
            container.addView(
                    popupLayout,
                    LayoutHelper.createLinearRelatively(
                            LayoutHelper.WRAP_CONTENT,
                            LayoutHelper.WRAP_CONTENT,
                            Gravity.LEFT,
                            horizontal,
                            0,
                            rightMargin,
                            0
                    )
            );
            container.setPopupWindowLayout(popupLayout);
        }
    }

    public void hideMessageView(
            View v,
            ChatActivity chatActivity,
            RecyclerView.Adapter<?> chatAdapter,
            MessageObject message,
            Activity activity,
            boolean hide
    ) {
        hideMessageView(v, chatActivity, chatAdapter, message, activity, hide, true);
    }

    public void hideMessageView(
            View v,
            ChatActivity chatActivity,
            RecyclerView.Adapter<?> chatAdapter,
            MessageObject message,
            Activity activity,
            boolean hide,
            boolean animated
    ) {
        if (v != null) {
            v.setAlpha(hide ? 0.0f : 1.0f);
        }
        if (!hide) {
            Runnable runnable;
            synchronized (pendingRunnablesLock) {
                runnable = pendingAfterClose;
                pendingAfterClose = null;
            }
            if (runnable != null) {
                AndroidUtilities.runOnUIThread(runnable);
            }
        }
    }

    public void runAfterMenuClosed(Runnable runnable) {
        if (runnable == null) {
            return;
        }
        synchronized (pendingRunnablesLock) {
            pendingAfterClose = runnable;
        }
        AndroidUtilities.runOnUIThread(() -> {
            Runnable pending;
            synchronized (pendingRunnablesLock) {
                pending = pendingAfterClose;
                pendingAfterClose = null;
            }
            if (pending != null) {
                pending.run();
            }
        }, getCloseAnimationDuration());
    }

    public static class MaxHeightLinearLayout extends LinearLayout {
        private int maxWidth = Integer.MAX_VALUE;
        private int maxHeight = Integer.MAX_VALUE;

        public MaxHeightLinearLayout(@NonNull Context context) {
            super(context);
        }

        public void setMaxWidth(int maxWidth) {
            if (maxWidth > 0 && this.maxWidth != maxWidth) {
                this.maxWidth = maxWidth;
                requestLayout();
            }
        }

        public void setMaxHeight(int maxHeight) {
            if (maxHeight > 0 && this.maxHeight != maxHeight) {
                this.maxHeight = maxHeight;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int wSpec = widthMeasureSpec;
            int hSpec = heightMeasureSpec;
            if (maxWidth < Integer.MAX_VALUE && MeasureSpec.getSize(widthMeasureSpec) > maxWidth) {
                wSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.getMode(widthMeasureSpec));
            }
            if (maxHeight < Integer.MAX_VALUE && MeasureSpec.getSize(heightMeasureSpec) > maxHeight) {
                hSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
            }
            super.onMeasure(wSpec, hSpec);
        }
    }
}
