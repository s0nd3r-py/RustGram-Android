package me.s0nd3r.rustgram.features;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.List;

import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;

/**
 * Per-chat RustGram Overrides UI, local private chat notes, and quick compose snippet picker.
 */
public final class RustChatOverrideDialog {

    private RustChatOverrideDialog() {}

    public static void showForDialog(BaseFragment fragment, long dialogId, Runnable onChanged) {
        if (fragment == null || fragment.getContext() == null || dialogId == 0L) return;
        Context ctx = fragment.getContext();
        Theme.ResourcesProvider rp = fragment.getResourceProvider();

        RustControlCenterConfig.ChatOverride current = RustControlCenterConfig.getChatOverride(dialogId);
        final boolean[] disablePet = {current.getDisablePet()};
        final boolean[] dontRead = {current.getDontRead()};
        final boolean[] dontTyping = {current.getDontSendTyping()};
        final boolean[] confirmSend = {current.getConfirmBeforeSend()};
        final boolean[] inputLock = {current.getInputLocked()};

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);

        addCheckRow(ctx, rp, container, getString(R.string.RG_Override_DisablePet), disablePet, true);
        addCheckRow(ctx, rp, container, getString(R.string.RG_Override_DontRead), dontRead, true);
        addCheckRow(ctx, rp, container, getString(R.string.RG_Override_DontTyping), dontTyping, true);
        addCheckRow(ctx, rp, container, getString(R.string.RG_Override_ConfirmSend), confirmSend, true);
        addCheckRow(ctx, rp, container, getString(R.string.RG_Override_InputLock), inputLock, false);

        EditTextBoldCursor noteEdit = new EditTextBoldCursor(ctx);
        noteEdit.setHint(getString(R.string.RG_Override_NoteHint));
        noteEdit.setText(current.getNote());
        noteEdit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, rp));
        noteEdit.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText, rp));
        FrameLayout noteWrap = new FrameLayout(ctx);
        noteWrap.addView(noteEdit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL, 20, 8, 20, 4));
        container.addView(noteWrap, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(container);

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx, rp);
        builder.setTitle(getString(R.string.RG_PerChat_DialogTitle));
        builder.setView(scroll);
        builder.setPositiveButton(getString(R.string.OK), (d, w) -> {
            String note = noteEdit.getText() != null ? noteEdit.getText().toString().trim() : "";
            RustControlCenterConfig.ChatOverride next = new RustControlCenterConfig.ChatOverride(
                    disablePet[0], dontRead[0], dontTyping[0], confirmSend[0], inputLock[0],
                    current.getCompactMode(), current.getNoAutoDownload(), note
            );
            RustControlCenterConfig.setChatOverride(dialogId, next);
            if (onChanged != null) onChanged.run();
        });
        builder.setNeutralButton(getString(R.string.Clear), (d, w) -> {
            RustControlCenterConfig.setChatOverride(dialogId, new RustControlCenterConfig.ChatOverride());
            if (onChanged != null) onChanged.run();
        });
        builder.setNegativeButton(getString(R.string.Cancel), null);
        fragment.showDialog(builder.create());
    }

    private static void addCheckRow(Context ctx, Theme.ResourcesProvider rp, LinearLayout parent, String title, boolean[] state, boolean divider) {
        CheckBoxCell cell = new CheckBoxCell(ctx, CheckBoxCell.TYPE_CHECK_BOX_DEFAULT, 21, rp);
        cell.setBackground(Theme.getSelectorDrawable(false));
        cell.setText(title, "", state[0], divider);
        cell.setOnClickListener(v -> {
            state[0] = !state[0];
            cell.setText(title, "", state[0], divider, true);
        });
        parent.addView(cell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
    }

    public static void showSnippetsPicker(BaseFragment fragment, ChatActivityEnterView enterView) {
        if (fragment == null || fragment.getContext() == null || enterView == null) return;
        List<String> snippets = RustControlCenterConfig.getSnippetsList();
        if (snippets.isEmpty()) {
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.info, getString(R.string.NoResult)).show();
            return;
        }
        PopupHelper.show(new java.util.ArrayList<>(snippets), getString(R.string.RG_Snippets_Title), 0, fragment.getContext(), idx -> {
            if (idx >= 0 && idx < snippets.size()) {
                enterView.insertRustGramSnippet(snippets.get(idx));
            }
        });
    }

    public static boolean needsLargeChatConfirmation(TLRPC.Chat chat, TLRPC.ChatFull chatFull) {
        if (!RustControlCenterConfig.getConfirmSendLargeChat() || RustControlCenterConfig.isVanillaMode()) return false;
        if (chat == null) return false;
        int threshold = RustControlCenterConfig.getLargeChatThreshold();
        int count = chat.participants_count;
        if (count <= 0 && chatFull != null) count = chatFull.participants_count;
        return count >= threshold;
    }
}
