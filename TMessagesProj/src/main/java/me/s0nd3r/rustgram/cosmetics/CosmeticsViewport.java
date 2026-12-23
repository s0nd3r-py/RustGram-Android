package me.s0nd3r.rustgram.cosmetics;

import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.DialogCell;

import java.util.HashSet;
import java.util.Set;

import me.s0nd3r.rustgram.features.RustControlCenterConfig;

/** Collect visible senders after scrolling settles. Binders and drawing only read the RAM snapshot. */
public final class CosmeticsViewport extends RecyclerView.OnScrollListener implements NotificationCenter.NotificationCenterDelegate {
    private RecyclerView list;
    private int account;
    private boolean scheduled;
    private long visibleRevision = RustCosmeticsManager.currentRevision();
    private boolean refreshPosted;
    private final Runnable collect = this::collectVisible;

    public void start(int account, RecyclerView list, boolean allowNetwork) {
        stop();
        if (list == null || RustControlCenterConfig.isVanillaMode()) return;
        this.account = account;
        this.list = list;
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.rustGramCosmeticsUpdated);
        if (allowNetwork) RustCosmeticsManager.prepareAccount(account);
        networkEnabled = allowNetwork && RustCosmeticsManager.isEnabled();
        list.addOnScrollListener(this);
        schedule();
        scheduleRefresh();
    }

    public void stop() {
        if (list == null) return;
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.rustGramCosmeticsUpdated);
        list.removeOnScrollListener(this);
        AndroidUtilities.cancelRunOnUIThread(collect);
        list.removeCallbacks(refresh);
        list = null;
        scheduled = refreshPosted = networkEnabled = false;
    }

    @Override public void onScrollStateChanged(RecyclerView view, int state) {
        if (state == RecyclerView.SCROLL_STATE_IDLE) {
            schedule();
            scheduleRefresh();
        }
    }

    @Override public void onScrolled(RecyclerView view, int dx, int dy) {
        if (view.getScrollState() == RecyclerView.SCROLL_STATE_IDLE) schedule();
    }

    private boolean networkEnabled;

    private void schedule() {
        if (!networkEnabled || scheduled || list == null) return;
        scheduled = true;
        AndroidUtilities.runOnUIThread(collect, 100);
    }

    private void collectVisible() {
        scheduled = false;
        if (list == null || !list.isShown() || list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE
                || RustControlCenterConfig.isVanillaMode()) return;
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < list.getChildCount(); i++) {
            View cell = list.getChildAt(i);
            if (cell.getVisibility() != View.VISIBLE || cell.getBottom() <= 0 || cell.getTop() >= list.getHeight()) continue;
            TLRPC.User user;
            if (cell instanceof ChatMessageCell) {
                user = ((ChatMessageCell) cell).getCurrentUser();
            } else if (cell instanceof DialogCell) {
                long id = ((DialogCell) cell).getDialogId();
                if (!DialogObject.isUserDialog(id)) continue;
                user = MessagesController.getInstance(account).getUser(id);
            } else continue;
            if (user != null && !user.bot && !user.deleted && user.id > 0) ids.add(user.id);
        }
        if (!ids.isEmpty()) RustCosmeticsManager.requestUsersBatch(ids);
    }

    @Override public void didReceivedNotification(int id, int account, Object... args) {
        if (list == null || id != NotificationCenter.rustGramCosmeticsUpdated) return;
        scheduleRefresh();
    }

    private void scheduleRefresh() {
        if (list == null || refreshPosted || visibleRevision == RustCosmeticsManager.currentRevision()
                || list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
        refreshPosted = true;
        list.postOnAnimation(refresh);
    }

    private final Runnable refresh = () -> {
        refreshPosted = false;
        if (list == null || list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
        if (list.isComputingLayout()) {
            scheduleRefresh();
            return;
        }
        Set<Long> changed = RustCosmeticsManager.changesSince(visibleRevision);
        visibleRevision = RustCosmeticsManager.currentRevision();
        for (int i = 0; i < list.getChildCount(); i++) {
            View cell = list.getChildAt(i);
            if (cell instanceof ChatMessageCell) {
                ChatMessageCell message = (ChatMessageCell) cell;
                TLRPC.User user = message.getCurrentUser();
                if (user != null && (changed == null || changed.contains(user.id))) {
                    message.refreshSenderCosmetics();
                }
            } else if (cell instanceof DialogCell && (changed == null || changed.contains(((DialogCell) cell).getDialogId()))) {
                cell.invalidate();
            }
        }
    };
}
