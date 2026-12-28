package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.EditTextCaption;
import org.telegram.ui.Components.LayoutHelper;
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
    private SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow statusPicker;

    @Override protected CharSequence getTitle() { return getString(R.string.RG_ChatEffects); }

    @Override protected String getKey() { return "rg_chat_effects"; }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.TelegramPremium)));
        items.add(SettingsHelper.asSwitchCG(1, getString(R.string.RG_LocalPremium))
                .setChecked(RustChatEffectsConfig.localPremium())
                .slug("localPremium"));
        if (RustChatEffectsConfig.localPremium()) {
            items.add(SettingsHelper.asTextDetail(2, 0, getString(R.string.RG_LocalStatus), getString(R.string.RG_LocalOnly))
                    .slug("localStatus"));
            items.add(UItem.asButton(3, getString(R.string.RG_ClearLocalStatus))
                    .slug("clearLocalStatus"));
        }
        items.add(SettingsHelper.asSwitchCG(8, getString(R.string.RG_HideAdsChannels))
                .setChecked(RustChatEffectsConfig.hideAds())
                .slug("hideAds"));
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.RG_TypingAnimation)));
        items.add(SettingsHelper.asTextDetail(4, 0, getString(R.string.RG_TypingAnimation), typingNames()[RustChatEffectsConfig.typingStyle()])
                .slug("typingAnimation"));
        items.add(UItem.asButton(5, getString(R.string.RG_TypingPreview))
                .slug("typingPreview"));
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.RG_SendAnimation)));
        items.add(SettingsHelper.asTextDetail(6, 0, getString(R.string.RG_SendAnimation), sendNames()[RustChatEffectsConfig.sendStyle()])
                .slug("sendAnimation"));
        items.add(UItem.asButton(7, getString(R.string.RG_SendPreview))
                .slug("sendPreview"));
        items.add(UItem.asShadow(null));
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) {
            RustChatEffectsConfig.setLocalPremium(!RustChatEffectsConfig.localPremium());
            org.telegram.messenger.MessagesController.refreshLocalPremium();
            refresh();
        } else if (item.id == 8) {
            RustChatEffectsConfig.setHideAds(!RustChatEffectsConfig.hideAds());
            org.telegram.messenger.MessagesController.refreshLocalPremium();
            refresh();
        } else if (item.id == 2) {
            if (statusPicker != null) return;
            View anchor = getHeader();
            if (anchor == null || !anchor.isAttachedToWindow()) return;
            SelectAnimatedEmojiDialog picker = new SelectAnimatedEmojiDialog(this, getContext(), true, null,
                    SelectAnimatedEmojiDialog.TYPE_EMOJI_STATUS, resourcesProvider) {
                @Override protected void onEmojiSelected(View v, Long id, org.telegram.tgnet.TLRPC.Document document,
                        org.telegram.tgnet.tl.TL_stars.TL_starGiftUnique gift, Integer until) {
                    if (gift != null) return;
                    RustChatEffectsConfig.setLocalStatus(RustChatEffectsEntry.this.currentAccount, id == null ? 0 : id);
                    if (statusPicker != null) statusPicker.dismiss();
                    refresh();
                }
            };
            picker.includeHint = false;
            long selected = RustChatEffectsConfig.localStatus(currentAccount);
            picker.setSelected(selected == 0 ? null : selected);
            statusPicker = new SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow(picker,
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT);
            statusPicker.setOnDismissListener(() -> statusPicker = null);
            // The built-in window sizes the grid and calls onShow/onDismiss. Embedding
            // this animated picker in AlertDialog leaves its cells at zero scale.
            statusPicker.showAsDropDown(anchor, AndroidUtilities.dp(8), 0, Gravity.TOP);
            statusPicker.dimBehind();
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
        int pad = AndroidUtilities.dp(8);
        content.setPadding(pad, pad, pad, pad);
        final EditTextCaption editor;
        if (typing) {
            FrameLayout composer = new FrameLayout(getContext());
            composer.setBackground(Theme.createRoundRectDrawable(AndroidUtilities.dp(22),
                    getThemedColor(Theme.key_chat_messagePanelBackground)));
            ImageView emoji = new ImageView(getContext());
            emoji.setImageResource(R.drawable.input_smile);
            emoji.setColorFilter(getThemedColor(Theme.key_chat_messagePanelIcons));
            emoji.setScaleType(ImageView.ScaleType.CENTER);
            emoji.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            composer.addView(emoji, LayoutHelper.createFrame(48, 48, Gravity.LEFT | Gravity.BOTTOM));
            editor = new EditTextCaption(getContext(), resourcesProvider) {
                @Override protected void onDraw(android.graphics.Canvas canvas) {
                    if (previewTyping != null) previewTyping.draw(canvas, () -> super.onDraw(canvas));
                    else super.onDraw(canvas);
                }
            };
            editor.setTextColor(getThemedColor(Theme.key_chat_messagePanelText));
            editor.setHintTextColor(getThemedColor(Theme.key_chat_messagePanelHint));
            editor.setCursorColor(getThemedColor(Theme.key_chat_messagePanelCursor));
            editor.setTextSize(18);
            editor.setBackground(null);
            editor.setIncludeFontPadding(false);
            editor.setSingleLine(false);
            editor.setMaxLines(6);
            editor.setGravity(Gravity.BOTTOM);
            editor.setPadding(0, AndroidUtilities.dp(9), 0, AndroidUtilities.dp(10));
            editor.setInputType(editor.getInputType() | EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES | EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE);
            editor.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            editor.setHint(getString(R.string.RG_TypeHere));
            previewTyping = new RustTypingEffect(editor);
            editor.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                    if (previewTyping != null) previewTyping.beforeChanged(s, start, count, after);
                }
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (previewTyping != null) previewTyping.inserted(start, before, count);
                }
                public void afterTextChanged(android.text.Editable s) {}
            });
            composer.addView(editor, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.BOTTOM, 48, 0, 16, 0));
            content.addView(composer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        } else {
            editor = null;
            ChatMessageCell bubble = new ChatMessageCell(getContext(), currentAccount, false, null, resourcesProvider) {
                @Override public int getParentWidth() {
                    return getMeasuredWidth() > 0 ? getMeasuredWidth() : super.getParentWidth();
                }
            };
            content.addView(bubble, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            final int style = RustChatEffectsConfig.sendStyle();
            previewTick = new Runnable() {
                int frame;
                public void run() {
                    boolean animate = style != 0 && RustTypingEffect.motionAllowed(getContext());
                    TLRPC.TL_message sample = new TLRPC.TL_message();
                    sample.id = 1;
                    sample.out = true;
                    sample.flags = 257;
                    sample.date = (int) (System.currentTimeMillis() / 1000);
                    sample.from_id = new TLRPC.TL_peerUser();
                    sample.from_id.user_id = UserConfig.getInstance(currentAccount).getClientUserId();
                    sample.peer_id = sample.from_id;
                    sample.media = new TLRPC.TL_messageMediaEmpty();
                    sample.message = RustTextFrames.frame(getString(R.string.RG_EffectSample), style,
                            animate ? frame++ : RustTextFrames.TRANSIENT_FRAMES);
                    bubble.setMessageObject(new MessageObject(currentAccount, sample, true, false), null, false, false, false);
                    if (frame == 1) {
                        bubble.animate().cancel();
                        bubble.setAlpha(0f);
                        bubble.setTranslationY(AndroidUtilities.dp(20));
                        bubble.setScaleX(0.94f);
                        bubble.setScaleY(0.94f);
                        bubble.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                                .setDuration(260)
                                .setInterpolator(org.telegram.ui.Components.CubicBezierInterpolator.EASE_OUT_QUINT)
                                .start();
                    }
                    if (animate && frame <= RustTextFrames.TRANSIENT_FRAMES) {
                        AndroidUtilities.runOnUIThread(this, 420);
                    }
                }
            };
            previewTick.run();
        }
        previewDialog = new AlertDialog.Builder(getParentActivity(), resourcesProvider)
                .setTitle(getString(typing ? R.string.RG_TypingPreview : R.string.RG_SendPreview))
                .setView(content).setPositiveButton(getString(R.string.Close), null).create();
        previewDialog.setFocusable(typing);
        if (showDialog(previewDialog, dialog -> stopPreview()) == null) stopPreview();
        else if (editor != null) editor.setWindowView(previewDialog.getWindow().getDecorView());
    }

    private void stopPreview() {
        if (previewTick != null) { AndroidUtilities.cancelRunOnUIThread(previewTick); previewTick = null; }
        if (previewTyping != null) { previewTyping.stop(); previewTyping = null; }
    }
    @Override public void onPause() { super.onPause(); stopPreview(); if (previewDialog != null) previewDialog.dismiss(); if (statusPicker != null) statusPicker.dismiss(); }
    @Override public void onFragmentDestroy() { stopPreview(); if (statusPicker != null) statusPicker.dismiss(); super.onFragmentDestroy(); }

    private String[] typingNames() {
        return new String[]{getString(R.string.RG_EffectOff), getString(R.string.RG_TypeSoftFade),
                getString(R.string.RG_TypeGentle), getString(R.string.RG_TypeSubtle)};
    }
    private String[] sendNames() {
        return new String[]{getString(R.string.RG_EffectOff), getString(R.string.RG_SendTypewriter), getString(R.string.RG_SendReveal),
                getString(R.string.RG_SendReverse), getString(R.string.RG_SendTerminal), getString(R.string.RG_SendHeartbeat),
                getString(R.string.RG_SendSparkle), getString(R.string.RG_SendOrbit), getString(R.string.RG_SendFocus),
                getString(R.string.RG_SendSoftPulse), getString(R.string.RG_SendSpotlight)};
    }
}
