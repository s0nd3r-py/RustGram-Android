package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;
import android.widget.TextView;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.SelectAnimatedEmojiDialog;

import java.util.ArrayList;

import me.s0nd3r.rustgram.features.RustChatEffectsConfig;
import me.s0nd3r.rustgram.features.RustSendTextEffect;
import me.s0nd3r.rustgram.features.RustTextFrames;
import me.s0nd3r.rustgram.features.RustTypingEffect;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

/** Local presentation and explicitly enabled, recipient-visible text effects. */
public class RustChatEffectsEntry extends BaseCGPreferencesEntry {
    private Runnable previewTick;
    private RustTypingEffect previewTyping;
    private AlertDialog previewDialog;

    @Override protected CharSequence getTitle() { return getString(R.string.RG_ChatEffects); }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RG_LocalPremium)));
        items.add(SettingsHelper.asSwitchCG(1, getString(R.string.RG_LocalPremium), getString(R.string.RG_LocalPremiumInfo))
                .setChecked(RustChatEffectsConfig.localPremium()));
        if (RustChatEffectsConfig.localPremium()) {
            items.add(UItem.asButton(2, getString(R.string.RG_LocalStatus), getString(R.string.RG_LocalOnly)));
            items.add(UItem.asButton(3, getString(R.string.RG_ClearLocalStatus)));
        }
        items.add(UItem.asShadow(getString(R.string.RG_PremiumLimits)));
        items.add(UItem.asHeader(getString(R.string.RG_TypingAnimation)));
        items.add(UItem.asButton(4, getString(R.string.RG_TypingAnimation), typingNames()[RustChatEffectsConfig.typingStyle()]));
        items.add(UItem.asButton(5, getString(R.string.RG_TypingPreview)));
        items.add(UItem.asShadow(getString(R.string.RG_TypingInfo)));
        items.add(UItem.asHeader(getString(R.string.RG_SendAnimation)));
        items.add(UItem.asButton(6, getString(R.string.RG_SendAnimation), sendNames()[RustChatEffectsConfig.sendStyle()]));
        items.add(UItem.asButton(7, getString(R.string.RG_SendPreview)));
        items.add(UItem.asShadow(getString(R.string.RG_SendAnimationInfo)));
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) {
            RustChatEffectsConfig.setLocalPremium(!RustChatEffectsConfig.localPremium());
            refresh();
        } else if (item.id == 2) {
            SelectAnimatedEmojiDialog picker = new SelectAnimatedEmojiDialog(this, getContext(), true, null,
                    SelectAnimatedEmojiDialog.TYPE_EMOJI_STATUS, resourcesProvider) {
                @Override protected void onEmojiSelected(View v, Long id, org.telegram.tgnet.TLRPC.Document document,
                        org.telegram.tgnet.tl.TL_stars.TL_starGiftUnique gift, Integer until) {
                    if (gift != null) return;
                    RustChatEffectsConfig.setLocalStatus(RustChatEffectsEntry.this.currentAccount, id == null ? 0 : id);
                    dismissCurrentDialog();
                    refresh();
                }
            };
            picker.includeHint = false;
            picker.preload(SelectAnimatedEmojiDialog.TYPE_EMOJI_STATUS, currentAccount);
            showDialog(new AlertDialog.Builder(getParentActivity(), resourcesProvider)
                    .setTitle(getString(R.string.RG_LocalStatus)).setView(picker)
                    .setPositiveButton(getString(R.string.Close), null).create());
        } else if (item.id == 3) {
            RustChatEffectsConfig.setLocalStatus(currentAccount, 0);
            refresh();
        } else if (item.id == 4 || item.id == 6) {
            boolean typing = item.id == 4;
            showDialog(new AlertDialog.Builder(getParentActivity(), resourcesProvider)
                    .setTitle(getString(typing ? R.string.RG_TypingAnimation : R.string.RG_SendAnimation))
                    .setItems(typing ? typingNames() : sendNames(), (dialog, which) -> {
                        if (typing) RustChatEffectsConfig.setTypingStyle(which);
                        else {
                            RustChatEffectsConfig.setSendStyle(which);
                            if (which == 0) for (int i = 0; i < org.telegram.messenger.UserConfig.MAX_ACCOUNT_COUNT; i++) RustSendTextEffect.finish(i);
                        }
                        updateRows(true);
                    }).create());
        } else if (item.id == 5 || item.id == 7) {
            showPreview(item.id == 5);
        }
    }

    private void refresh() {
        getNotificationCenter().postNotificationName(NotificationCenter.updateInterfaces, org.telegram.messenger.MessagesController.UPDATE_MASK_EMOJI_STATUS);
        updateRows(true);
    }

    private void showPreview(boolean typing) {
        stopPreview();
        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = AndroidUtilities.dp(24);
        content.setPadding(pad, 0, pad, pad);
        TextView label = new TextView(getContext());
        label.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        label.setTextSize(18);
        label.setPadding(0, pad, 0, pad);
        content.addView(label);
        if (typing) {
            EditTextBoldCursor editor = new EditTextBoldCursor(getContext()) {
                @Override protected void onDraw(android.graphics.Canvas canvas) {
                    if (previewTyping != null) previewTyping.draw(canvas, () -> super.onDraw(canvas));
                    else super.onDraw(canvas);
                }
            };
            editor.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            editor.setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText));
            editor.setTextSize(18);
            editor.setHint(getString(R.string.RG_TypeHere));
            previewTyping = new RustTypingEffect(editor);
            editor.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (previewTyping != null) previewTyping.inserted(start, count);
                }
                public void afterTextChanged(android.text.Editable s) {}
            });
            content.addView(editor);
            label.setText(typingNames()[RustChatEffectsConfig.typingStyle()]);
        } else {
            final int style = RustChatEffectsConfig.sendStyle();
            previewTick = new Runnable() {
                int frame;
                public void run() {
                    label.setText(RustTextFrames.frame(getString(R.string.RG_EffectSample), style, frame++));
                    if (frame <= RustTextFrames.TRANSIENT_FRAMES && RustTypingEffect.motionAllowed(getContext())) {
                        AndroidUtilities.runOnUIThread(this, 2000);
                    }
                }
            };
            if (RustTypingEffect.motionAllowed(getContext())) previewTick.run();
            else label.setText(getString(R.string.RG_EffectSample));
        }
        previewDialog = new AlertDialog.Builder(getParentActivity(), resourcesProvider)
                .setTitle(getString(typing ? R.string.RG_TypingPreview : R.string.RG_SendPreview))
                .setView(content).setPositiveButton(getString(R.string.Close), null).create();
        if (showDialog(previewDialog, dialog -> stopPreview()) == null) stopPreview();
    }

    private void stopPreview() {
        if (previewTick != null) { AndroidUtilities.cancelRunOnUIThread(previewTick); previewTick = null; }
        if (previewTyping != null) { previewTyping.stop(); previewTyping = null; }
    }
    @Override public void onPause() { super.onPause(); stopPreview(); if (previewDialog != null) previewDialog.dismiss(); }
    @Override public void onFragmentDestroy() { stopPreview(); super.onFragmentDestroy(); }

    private String[] typingNames() {
        return new String[]{getString(R.string.RG_EffectOff), getString(R.string.RG_TypeRise), getString(R.string.RG_TypeFade),
                getString(R.string.RG_TypePop), getString(R.string.RG_TypeSlide), getString(R.string.RG_TypeBounce),
                getString(R.string.RG_TypeSpark), getString(R.string.RG_TypeWave), getString(R.string.RG_TypeStretch),
                getString(R.string.RG_TypeGlitch), getString(R.string.RG_TypeReveal)};
    }
    private String[] sendNames() {
        return new String[]{getString(R.string.RG_EffectOff), getString(R.string.RG_SendTypewriter), getString(R.string.RG_SendReveal),
                getString(R.string.RG_SendReverse), getString(R.string.RG_SendTerminal), getString(R.string.RG_SendHeartbeat),
                getString(R.string.RG_SendSparkle), getString(R.string.RG_SendOrbit), getString(R.string.RG_SendFocus),
                getString(R.string.RG_TypeGlitch), getString(R.string.RG_SendSpotlight)};
    }
}
