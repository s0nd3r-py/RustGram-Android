/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.UserCell;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import uz.unnarsx.cherrygram.chats.helpers.ChatsHelper2;
import uz.unnarsx.cherrygram.core.VibrateUtil;
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.cells.ChatHeaderPreviewView;
import uz.unnarsx.cherrygram.preferences.cells.ChatInputPreviewView;
import uz.unnarsx.cherrygram.preferences.helpers.AlertDialogSwitchers;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class ChatsPreferencesEntry extends BaseCGPreferencesEntry {

    private final int headerSettingsRow = 1, centerTitleRow = 2, centerTitleAdaptiveWidthRow = 3, unreadBadgeRow = 4, iOSUnreadBadgeRow = 5, chatMenuShortcutsRow = 6;

    private final int bottomBarSettingsRow = 9, iOSMessageInputField = 10, sendAsChannelButtonRow = 11, oldChannelBottomBarRow = 12, hideBottomBarRow = 13, recentEmojisStickersRow = 14;

    private final int messagesPreferencesRow = 15;

    private final int customChatRow = 16;

    private final int autoQuoteRow = 17, disableSwipeToNextRow = 18, disableVibrationRow = 19, openLinksInIVRow = 20;

    private final int hideKbdSliderRow = 21;

    private final int voiceMessagesAutoPlayRow = 22, multiMicRow = 23, recordInStereoRow = 24, muteSystemSounds = 25, playVideoOnVolumeBtnRow = 26, autoPauseVideoRow = 27, maxVideoQualityRow = 28;

    private final int videoSeekSliderRow = 29;

    private final int notificationSoundRow = 30, vibrateInChatsRow = 31;
    private final int chatEffectsRow = 32, confirmSendStickersRow = 34, hideDateOnScrollRow = 35, copyMsgIdShortcutRow = 36, replaceEditedWithIconRow = 37, cameraRow = 38, voiceStudioRow = 39;

    private boolean expandedHeaderSettingsSection = false;
    private boolean expandedBottomBarSettingsSection = false;
    private ChatHeaderPreviewView cachedHeaderPreviewView;
    private ChatInputPreviewView cachedInputPreviewView;

    private static final Set<String> HEADER_SECTION_SLUGS = Set.of(
            "centerTitle", "adaptiveWidth", "unreadBadge", "unreadBadgeIOS"
    );

    private static final Set<String> BOTTOM_BAR_SECTION_SLUGS = Set.of(
            "iosInputField", "hideSendAs", "oldChannelBottomBar", "hideBottomBar", "recentsCounter"
    );

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        cachedHeaderPreviewView = null;
        cachedInputPreviewView = null;
    }

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.FilterChats);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Chats;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RG_Header_ChatAppearance)));
        items.add(
                SettingsHelper.asExpandableSwitch(
                        headerSettingsRow,
                        R.drawable.msg_photo_settings_solar,
                        getString(R.string.AP_Header),
                        getHeaderSummary()
                )
                .setCollapsed(!expandedHeaderSettingsSection)
                .setClickCallback(v -> {
                    expandedHeaderSettingsSection = !expandedHeaderSettingsSection;
                    updateRows(true);
                })
                .hideCheckbox(true)
                .slug("header")
        );
        if (expandedHeaderSettingsSection) {
            items.add(UItem.asShadow(null));
            if (cachedHeaderPreviewView == null && getContext() != null) {
                cachedHeaderPreviewView = new ChatHeaderPreviewView(getContext(), this, getResourceProvider());
            }
            if (cachedHeaderPreviewView != null) {
                cachedHeaderPreviewView.setTitleCentered(CherrygramChatsConfig.INSTANCE.getCenterChatTitle());
                cachedHeaderPreviewView.updateIOSUnreadBadge();
                items.add(SettingsHelper.asCustomWithBackground(cachedHeaderPreviewView, 70));
                items.add(UItem.asShadow(null));
            }

            items.add(SettingsHelper.asSwitchCG(centerTitleRow, getString(R.string.AP_CenterTitle))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getCenterChatTitle())
                    .slug("centerTitle")
            );
            if (CherrygramChatsConfig.INSTANCE.getCenterChatTitle()) {
                items.add(SettingsHelper.asSwitchCG(centerTitleAdaptiveWidthRow, getString(R.string.AP_CenterTitle_AdaptiveWidth))
                        .setChecked(CherrygramChatsConfig.INSTANCE.getCenterChatTitle_AdaptiveWidth())
                        .slug("adaptiveWidth")
                );
            }
            items.add(SettingsHelper.asSwitchCG(unreadBadgeRow, getString(R.string.CP_UnreadBadgeOnBackButton))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton())
                    .slug("unreadBadge")
            );
            if (CherrygramChatsConfig.INSTANCE.getCenterChatTitle() && CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton()) {
                items.add(SettingsHelper.asSwitchCG(iOSUnreadBadgeRow, getString(R.string.CP_UnreadBadgeOnBackButton_IOS))
                        .setChecked(CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton_iOS())
                        .slug("unreadBadgeIOS")
                );
            }
        }
        items.add(
                SettingsHelper.asExpandableSwitch(
                        bottomBarSettingsRow,
                        R.drawable.msg_photo_settings_solar,
                        getString(R.string.CP_BottomBar),
                        getBottomBarSummary()
                )
                .setCollapsed(!expandedBottomBarSettingsSection)
                .setClickCallback(v -> {
                    expandedBottomBarSettingsSection = !expandedBottomBarSettingsSection;
                    updateRows(true);
                })
                .hideCheckbox(true)
                .slug("bottomBar")
        );
        if (expandedBottomBarSettingsSection) {
            items.add(UItem.asShadow(null));
            if (cachedInputPreviewView == null && getContext() != null) {
                cachedInputPreviewView = new ChatInputPreviewView(getContext(), this, getResourceProvider());
            }
            if (cachedInputPreviewView != null) {
                items.add(SettingsHelper.asCustomWithBackground(cachedInputPreviewView, 62));
                items.add(UItem.asShadow(null));
            }
            items.add(SettingsHelper.asSwitchCG(iOSMessageInputField, getString(R.string.CP_iOSMessageInputField))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getIOSMessageInputField())
                    .slug("iosInputField")
            );
            items.add(SettingsHelper.asSwitchCG(sendAsChannelButtonRow, getString(R.string.CP_HideSendAsChannel))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getHideSendAsChannel())
                    .slug("hideSendAs")
            );
            items.add(SettingsHelper.asSwitchCG(oldChannelBottomBarRow, getString(R.string.CP_OldChannelBottomBar))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getOldChannelBottomBar())
                    .slug("oldChannelBottomBar")
            );
            items.add(SettingsHelper.asSwitchCG(hideBottomBarRow, getString(R.string.CP_HideMuteUnmuteButton))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getHideMuteUnmuteButton())
                    .slug("hideBottomBar")
            );
            items.add(UItem.asButton(recentEmojisStickersRow, R.drawable.msg_reactions2, getString(R.string.CP_Slider_RecentEmojisAndStickers))
                    .slug("recentsCounter")
            );
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_ChatTools)));
        items.add(UItem.asButton(messagesPreferencesRow, R.drawable.msg_discussion, getString(R.string.MessagesSettings))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Messages)
        );
        items.add(UItem.asButton(chatMenuShortcutsRow, R.drawable.msg_list, getString(R.string.CP_ChatMenuShortcuts))
                .slug("chatMenuShortcuts")
        );
        items.add(UItem.asButton(cameraRow, R.drawable.msg_camera, getString(R.string.CP_Category_Camera))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Camera)
        );
        items.add(UItem.asButton(chatEffectsRow, R.drawable.msg_premium_liststar, getString(R.string.RG_ChatEffects))
                .slug("rg_chat_effects")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_SavedMessages)));
        items.add(SettingsHelper.asSwitchCG(customChatRow, getString(R.string.EP_CustomChat))
                .setChecked(CherrygramChatsConfig.INSTANCE.getCustomChatForSavedMessages())
                .slug("customSaved")
        );
        if (CherrygramChatsConfig.INSTANCE.getCustomChatForSavedMessages()) {
            items.add(SettingsHelper.asCustomWithBackground(createUserCell()));
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_ChatActions)));
        items.add(SettingsHelper.asSwitchCG(autoQuoteRow, getString(R.string.CP_AutoQuoteReplies))
                .setChecked(CherrygramChatsConfig.INSTANCE.getAutoQuoteReplies())
                .slug("quoteReplies")
        );
        items.add(SettingsHelper.asSwitchCG(disableSwipeToNextRow, getString(R.string.CP_DisableSwipeToNext))
                .setChecked(CherrygramChatsConfig.INSTANCE.getDisableSwipeToNext())
                .slug("swipeToNext")
        );
        items.add(SettingsHelper.asSwitchCG(disableVibrationRow, getString(R.string.CP_DisableVibration))
                .setChecked(CherrygramChatsConfig.INSTANCE.getDisableVibration())
                .slug("vibration")
        );
        items.add(SettingsHelper.asSwitchCG(openLinksInIVRow, getString(R.string.CP_OpenLinksInIV))
                .setChecked(CherrygramChatsConfig.INSTANCE.getOpenLinksInIV())
                .slug("linksInIV")
        );
        items.add(SettingsHelper.asSwitchCG(confirmSendStickersRow, getString(R.string.RG_ConfirmSendStickers))
                .setChecked(CherrygramChatsConfig.INSTANCE.getConfirmSendStickers())
                .slug("confirmSendStickers")
        );
        items.add(SettingsHelper.asSwitchCG(hideDateOnScrollRow, getString(R.string.RG_HideDateOnScroll))
                .setChecked(CherrygramChatsConfig.INSTANCE.getHideDateOnScroll())
                .slug("hideDateOnScroll")
        );
        items.add(SettingsHelper.asSwitchCG(copyMsgIdShortcutRow, getString(R.string.RG_CopyMsgIdShortcut))
                .setChecked(CherrygramChatsConfig.INSTANCE.getCopyMessageIdShortcut())
                .slug("copyMsgIdShortcut")
        );
        items.add(SettingsHelper.asSwitchCG(replaceEditedWithIconRow, getString(R.string.RG_ReplaceEditedWithIcon))
                .setChecked(CherrygramChatsConfig.INSTANCE.getReplaceEditedWithIcon())
                .slug("replaceEditedIcon")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.CP_HideKbdOnScroll)));
        items.add(
                UItem.asIntSlideView(
                        hideKbdSliderRow,
                        0,
                        CherrygramChatsConfig.INSTANCE.getHideKeyboardOnScrollIntensity(),
                        10,
                        val -> val == 0 ? getString(R.string.VibrationDisabled) : String.valueOf(val),
                        CherrygramChatsConfig.INSTANCE::setHideKeyboardOnScrollIntensity
                )
                .slug("hideKeyboard")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.CP_Header_Record)));
        items.add(SettingsHelper.asSwitchCG(multiMicRow, getString(R.string.CP_RecordMultiMic))
                .setChecked(CherrygramChatsConfig.INSTANCE.getRecordMultiMic())
                .slug("multiMic")
        );
        if (CherrygramChatsConfig.INSTANCE.getRecordMultiMic()) {
            items.add(SettingsHelper.asSwitchCG(recordInStereoRow, getString(R.string.CP_RecordInStereo))
                    .setChecked(CherrygramChatsConfig.INSTANCE.getRecordInStereo())
                    .slug("recordInStereo")
            );
        }
        items.add(SettingsHelper.asSwitchCG(muteSystemSounds, getString(R.string.CP_MuteSystemSounds))
                .setChecked(CherrygramChatsConfig.INSTANCE.getMuteSystemSounds())
                .slug("muteSystemSounds")
        );
        items.add(SettingsHelper.asSwitchCG(voiceMessagesAutoPlayRow, getString(R.string.CP_VoiceMessagesAutoPlay))
                .setChecked(CherrygramChatsConfig.INSTANCE.getVoiceMessagesAutoPlay())
                .slug("voiceAutoPlay")
        );
        items.add(UItem.asShadow(null));

        items.add(SettingsHelper.asSwitchCG(playVideoOnVolumeBtnRow, getString(R.string.CP_PlayVideo))
                .setChecked(CherrygramChatsConfig.INSTANCE.getPlayVideoOnVolume())
                .slug("playVideoOnVolumeClick")
        );
        items.add(SettingsHelper.asSwitchCG(autoPauseVideoRow, getString(R.string.CP_AutoPauseVideo))
                .setChecked(CherrygramChatsConfig.INSTANCE.getAutoPauseVideo())
                .slug("videoAutoPause")
        );
        items.add(SettingsHelper.asSwitchCG(maxVideoQualityRow, getString(R.string.CP_MaxVideoQuality))
                .setChecked(CherrygramChatsConfig.INSTANCE.getMaxVideoQuality())
                .slug("maxVideoQuality")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.CP_VideoSeekDuration)));
        items.add(
                UItem.asIntSlideView(
                        videoSeekSliderRow,
                        0,
                        CherrygramChatsConfig.INSTANCE.getVideoSeekDuration(),
                        25,
                        val -> val == 0 ? getString(R.string.VibrationDisabled) : String.valueOf(val),
                        CherrygramChatsConfig.INSTANCE::setVideoSeekDuration
                )
                .slug("doubleTapToSeek")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.SettingsNotifications)));
        items.add(UItem.asButton(notificationSoundRow, getString(R.string.NotificationsSound), getNotificationSoundValue())
                .slug("notificationSound")
        );
        items.add(UItem.asButton(vibrateInChatsRow, getString(R.string.CP_VibrateInChats), getVibrationValue())
                .slug("inChatVibration")
        );
        items.add(UItem.asShadow(getString(R.string.CP_VibrateInChats_Desc)));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == cameraRow) {
            CherrygramPreferencesNavigator.INSTANCE.createCamera(this);
            return;
        }
        if (item.id == headerSettingsRow) {
            expandedHeaderSettingsSection = !expandedHeaderSettingsSection;
            item.collapsed = !item.collapsed;

            updateRows(true);
        } else if (item.id == centerTitleRow) {
            CherrygramChatsConfig.INSTANCE.setCenterChatTitle(!CherrygramChatsConfig.INSTANCE.getCenterChatTitle());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getCenterChatTitle());

            updateRows(true);
        } else if (item.id == centerTitleAdaptiveWidthRow) {
            CherrygramChatsConfig.INSTANCE.setCenterChatTitle_AdaptiveWidth(!CherrygramChatsConfig.INSTANCE.getCenterChatTitle_AdaptiveWidth());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getCenterChatTitle_AdaptiveWidth());

            updateRows(true);
        } else if (item.id == unreadBadgeRow) {
            CherrygramChatsConfig.INSTANCE.setUnreadBadgeOnBackButton(!CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton());

            updateRows(true);
        } else if (item.id == iOSUnreadBadgeRow) {
            CherrygramChatsConfig.INSTANCE.setUnreadBadgeOnBackButton_iOS(!CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton_iOS());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton_iOS());

            updateRows(true);
        } else if (item.id == chatMenuShortcutsRow) {
            showChatMenuItemsConfigurator(this);
        } else if (item.id == chatEffectsRow) {
            presentFragment(new RustChatEffectsEntry());
        } else if (item.id == confirmSendStickersRow) {
            CherrygramChatsConfig.INSTANCE.setConfirmSendStickers(!CherrygramChatsConfig.INSTANCE.getConfirmSendStickers());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getConfirmSendStickers());
        } else if (item.id == hideDateOnScrollRow) {
            CherrygramChatsConfig.INSTANCE.setHideDateOnScroll(!CherrygramChatsConfig.INSTANCE.getHideDateOnScroll());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getHideDateOnScroll());
        } else if (item.id == copyMsgIdShortcutRow) {
            CherrygramChatsConfig.INSTANCE.setCopyMessageIdShortcut(!CherrygramChatsConfig.INSTANCE.getCopyMessageIdShortcut());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getCopyMessageIdShortcut());
        } else if (item.id == replaceEditedWithIconRow) {
            CherrygramChatsConfig.INSTANCE.setReplaceEditedWithIcon(!CherrygramChatsConfig.INSTANCE.getReplaceEditedWithIcon());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getReplaceEditedWithIcon());
        } else if (item.id == bottomBarSettingsRow) {
            expandedBottomBarSettingsSection = !expandedBottomBarSettingsSection;
            item.collapsed = !item.collapsed;

            updateRows(true);
        } else if (item.id == iOSMessageInputField) {
            CherrygramChatsConfig.INSTANCE.setIOSMessageInputField(!CherrygramChatsConfig.INSTANCE.getIOSMessageInputField());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getIOSMessageInputField());

            updateRows(true);
//            showRestartBulletin();
        } else if (item.id == sendAsChannelButtonRow) {
            CherrygramChatsConfig.INSTANCE.setHideSendAsChannel(!CherrygramChatsConfig.INSTANCE.getHideSendAsChannel());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getHideSendAsChannel());

            updateRows(true);
        } else if (item.id == oldChannelBottomBarRow) {
            CherrygramChatsConfig.INSTANCE.setOldChannelBottomBar(!CherrygramChatsConfig.INSTANCE.getOldChannelBottomBar());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getOldChannelBottomBar());
        } else if (item.id == hideBottomBarRow) {
            CherrygramChatsConfig.INSTANCE.setHideMuteUnmuteButton(!CherrygramChatsConfig.INSTANCE.getHideMuteUnmuteButton());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getHideMuteUnmuteButton());
        } else if (item.id == recentEmojisStickersRow) {
            AlertDialogSwitchers.showRecentEmojisAndStickers(this);
        } else if (item.id == messagesPreferencesRow) {
            CherrygramPreferencesNavigator.INSTANCE.createMessages(this);
        } else if (item.id == customChatRow) {
            CherrygramChatsConfig.INSTANCE.setCustomChatForSavedMessages(!CherrygramChatsConfig.INSTANCE.getCustomChatForSavedMessages());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getCustomChatForSavedMessages());

            updateRows(true);
        } else if (item.id == autoQuoteRow) {
            CherrygramChatsConfig.INSTANCE.setAutoQuoteReplies(!CherrygramChatsConfig.INSTANCE.getAutoQuoteReplies());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getAutoQuoteReplies());
        } else if (item.id == disableSwipeToNextRow) {
            CherrygramChatsConfig.INSTANCE.setDisableSwipeToNext(!CherrygramChatsConfig.INSTANCE.getDisableSwipeToNext());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getDisableSwipeToNext());
        } else if (item.id == disableVibrationRow) {
            CherrygramChatsConfig.INSTANCE.setDisableVibration(!CherrygramChatsConfig.INSTANCE.getDisableVibration());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getDisableVibration());

            showRestartBulletin();
        } else if (item.id == openLinksInIVRow) {
            CherrygramChatsConfig.INSTANCE.setOpenLinksInIV(!CherrygramChatsConfig.INSTANCE.getOpenLinksInIV());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getOpenLinksInIV());
        } else if (item.id == voiceMessagesAutoPlayRow) {
            CherrygramChatsConfig.INSTANCE.setVoiceMessagesAutoPlay(!CherrygramChatsConfig.INSTANCE.getVoiceMessagesAutoPlay());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getVoiceMessagesAutoPlay());
        } else if (item.id == multiMicRow) {
            CherrygramChatsConfig.INSTANCE.setRecordMultiMic(!CherrygramChatsConfig.INSTANCE.getRecordMultiMic());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getRecordMultiMic());

            updateRows(true);
            showRestartBulletin();
        } else if (item.id == recordInStereoRow) {
            CherrygramChatsConfig.INSTANCE.setRecordInStereo(!CherrygramChatsConfig.INSTANCE.getRecordInStereo());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getRecordInStereo());

            showRestartBulletin();
        } else if (item.id == muteSystemSounds) {
            CherrygramChatsConfig.INSTANCE.setMuteSystemSounds(!CherrygramChatsConfig.INSTANCE.getMuteSystemSounds());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getMuteSystemSounds());
        } else if (item.id == playVideoOnVolumeBtnRow) {
            CherrygramChatsConfig.INSTANCE.setPlayVideoOnVolume(!CherrygramChatsConfig.INSTANCE.getPlayVideoOnVolume());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getPlayVideoOnVolume());
        } else if (item.id == autoPauseVideoRow) {
            CherrygramChatsConfig.INSTANCE.setAutoPauseVideo(!CherrygramChatsConfig.INSTANCE.getAutoPauseVideo());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getAutoPauseVideo());
        } else if (item.id == maxVideoQualityRow) {
            CherrygramChatsConfig.INSTANCE.setMaxVideoQuality(!CherrygramChatsConfig.INSTANCE.getMaxVideoQuality());
            SettingsHelper.updateCheckState(item, view, CherrygramChatsConfig.INSTANCE.getMaxVideoQuality());
        } else if (item.id == notificationSoundRow) {
            showNotificationSoundSelector(() -> {
                SettingsHelper.updateButtonValue(view, getNotificationSoundValue());

                int sound = CherrygramChatsConfig.INSTANCE.getNotificationSound();
                if (sound != CherrygramChatsConfig.NOTIF_SOUND_DISABLE) {
                    int tone = (sound == CherrygramChatsConfig.NOTIF_SOUND_DEFAULT) ? R.raw.sound_in : R.raw.sound_in_ios;
                    MediaPlayer mp = null;
                    try {
                        mp = MediaPlayer.create(getContext(), tone);
                        if (mp != null) {
                            mp.setOnCompletionListener(MediaPlayer::release);
                            mp.setOnErrorListener((player, what, extra) -> {
                                player.release();
                                return true;
                            });
                            mp.start();
                        }
                    } catch (Exception ignored) {
                        if (mp != null) {
                            try { mp.release(); } catch (Exception ignore2) {}
                        }
                    }
                }

                showRestartBulletin();
            });
        } else if (item.id == vibrateInChatsRow) {
            showVibrationSelector(() -> {
                try {
                    switch (CherrygramChatsConfig.INSTANCE.getVibrateInChats()) {
                        case CherrygramChatsConfig.VIBRATION_CLICK ->
                                VibrateUtil.INSTANCE.makeClickVibration();
                        case CherrygramChatsConfig.VIBRATION_WAVE_FORM ->
                                VibrateUtil.INSTANCE.makeWaveVibration();
                        case CherrygramChatsConfig.VIBRATION_KEYBOARD_TAP ->
                                VibrateUtil.INSTANCE.makeTapVibration();
                        case CherrygramChatsConfig.VIBRATION_LONG ->
                                VibrateUtil.INSTANCE.vibrate();
                    }
                } catch (Exception ignored) { }

                SettingsHelper.updateButtonValue(view, getVibrationValue());
            });
        }
    }

    @Override
    public void scrollToRow(String slug, Runnable unknown) {
        boolean needsExpand = false;
        if (HEADER_SECTION_SLUGS.contains(slug) && !expandedHeaderSettingsSection) {
            expandedHeaderSettingsSection = true;
            needsExpand = true;
        }
        if (BOTTOM_BAR_SECTION_SLUGS.contains(slug) && !expandedBottomBarSettingsSection) {
            expandedBottomBarSettingsSection = true;
            needsExpand = true;
        }
        if (needsExpand) {
            updateRows(true);
        }
        super.scrollToRow(slug, unknown);
    }

    private UserCell createUserCell() {
        UserCell userCell = new UserCell(getContext(), 14, 0, false, true, getResourceProvider(), false, false);

        userCell.addButton.setText(getString(R.string.Edit));
        userCell.addButton.setOnClickListener(view1 -> {
            if (getUserConfig().getCurrentUser() == null) {
                return;
            }
            Bundle args = new Bundle();
            args.putBoolean("onlySelect", true);
            args.putBoolean("cgPrefs", true);
            args.putBoolean("allowGlobalSearch", false);
            args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_FORWARD);
            args.putBoolean("resetDelegate", false);
            args.putBoolean("closeFragment", true);
            DialogsActivity fragment = new DialogsActivity(args);
            fragment.setDelegate((fragment1, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
                long did = dids.get(0).dialogId;

                String selectedChatId = String.valueOf(did);

                SharedPreferences.Editor editor = MessagesController.getMainSettings(currentAccount).edit();
                editor.putString("CP_CustomChatIDSM", selectedChatId).apply();

                fragment.finishFragment(true);

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    View avatar = userCell.avatarImageView;

                    int[] loc = new int[2];
                    avatar.getLocationOnScreen(loc);

                    float cx = loc[0] + avatar.getWidth() / 2f;
                    float cy = loc[1] + avatar.getHeight() / 2f;

                    LaunchActivity.makeRipple(cx, cy, 5f);
                }

                updateRows(false);
                return true;
            });
            presentFragment(fragment);
        });

        long chatId = ChatsHelper2.INSTANCE.getCustomChatID();

        TLRPC.Chat chat = MessagesController.getInstance(currentAccount).getChat(-chatId);
        TLRPC.User user = MessagesController.getInstance(currentAccount).getUser(chatId);

        StringBuilder status = new StringBuilder();
        status.append(getString(R.string.EP_CustomChat_Selected_Title));
        status.append(' ');
        status.append("\"");
        status.append(getString(R.string.SavedMessages));
        status.append("\".");

        if (chatId == getUserConfig().clientUserId) {
            userCell.setData("saved_cg", getString(R.string.SavedMessages), "", 0);
        } else if (chat != null) {
            userCell.setData(chat, chat.title, status, 0);
        } else {
            userCell.setData(user, UserObject.getUserName(user), status, 0);
        }

        return userCell;
    }

    public static void showChatMenuItemsConfigurator(BaseFragment fragment) {
        List<MenuItemConfig> menuItems = Arrays.asList(
                new MenuItemConfig(
                        getString(R.string.CG_JumpToBeginning),
                        R.drawable.ic_upward,
                        CherrygramChatsConfig.INSTANCE::getShortcut_JumpToBegin,
                        () -> CherrygramChatsConfig.INSTANCE.setShortcut_JumpToBegin(!CherrygramChatsConfig.INSTANCE.getShortcut_JumpToBegin()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.CG_DeleteAllFromSelf),
                        R.drawable.msg_delete,
                        CherrygramChatsConfig.INSTANCE::getShortcut_DeleteAll,
                        () -> CherrygramChatsConfig.INSTANCE.setShortcut_DeleteAll(!CherrygramChatsConfig.INSTANCE.getShortcut_DeleteAll()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.SavedMessages),
                        R.drawable.msg_saved,
                        CherrygramChatsConfig.INSTANCE::getShortcut_SavedMessages,
                        () -> CherrygramChatsConfig.INSTANCE.setShortcut_SavedMessages(!CherrygramChatsConfig.INSTANCE.getShortcut_SavedMessages()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.RG_Shortcut_Browser),
                        R.drawable.msg_language,
                        CherrygramChatsConfig.INSTANCE::getShortcut_Browser,
                        () -> CherrygramChatsConfig.INSTANCE.setShortcut_Browser(!CherrygramChatsConfig.INSTANCE.getShortcut_Browser()),
                        true,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.CP_AdminActions),
                        R.drawable.msg_admins,
                        () -> false,
                        () -> showChatAdminItemsConfigurator(fragment),
                        false,
                        true
                )
        );

        handleMenuAlert(getString(R.string.CP_ChatMenuShortcuts), menuItems, fragment);
    }

    private static void showChatAdminItemsConfigurator(BaseFragment fragment) {
        List<MenuItemConfig> menuItems = Arrays.asList(
                new MenuItemConfig(
                        getString(R.string.Reactions),
                        R.drawable.msg_reactions2,
                        CherrygramChatsConfig.INSTANCE::getAdmins_Reactions,
                        () -> CherrygramChatsConfig.INSTANCE.setAdmins_Reactions(!CherrygramChatsConfig.INSTANCE.getAdmins_Reactions()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.ChannelPermissions),
                        R.drawable.msg_permissions,
                        CherrygramChatsConfig.INSTANCE::getAdmins_Permissions,
                        () -> CherrygramChatsConfig.INSTANCE.setAdmins_Permissions(!CherrygramChatsConfig.INSTANCE.getAdmins_Permissions()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.ChannelAdministrators),
                        R.drawable.msg_admins,
                        CherrygramChatsConfig.INSTANCE::getAdmins_Administrators,
                        () -> CherrygramChatsConfig.INSTANCE.setAdmins_Administrators(!CherrygramChatsConfig.INSTANCE.getAdmins_Administrators()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.ChannelMembers),
                        R.drawable.msg_groups,
                        CherrygramChatsConfig.INSTANCE::getAdmins_Members,
                        () -> CherrygramChatsConfig.INSTANCE.setAdmins_Members(!CherrygramChatsConfig.INSTANCE.getAdmins_Members()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.StatisticsAndBoosts),
                        R.drawable.msg_stats,
                        CherrygramChatsConfig.INSTANCE::getAdmins_Statistics,
                        () -> CherrygramChatsConfig.INSTANCE.setAdmins_Statistics(!CherrygramChatsConfig.INSTANCE.getAdmins_Statistics()),
                        false,
                        false
                ),
                new MenuItemConfig(
                        getString(R.string.EventLog),
                        R.drawable.msg_log,
                        CherrygramChatsConfig.INSTANCE::getAdmins_RecentActions,
                        () -> CherrygramChatsConfig.INSTANCE.setAdmins_RecentActions(!CherrygramChatsConfig.INSTANCE.getAdmins_RecentActions()),
                        false,
                        false
                )
        );

        handleMenuAlert(getString(R.string.CP_AdminActions), menuItems, fragment);
    }

    private String getVoiceProfileName() {
        return switch (uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig.INSTANCE.getVoiceEnhanceProfile()) {
            case 1 -> getString(R.string.RG_VoiceStudio_Studio);
            case 2 -> getString(R.string.RG_VoiceStudio_Gate);
            case 3 -> getString(R.string.RG_VoiceStudio_Podcast);
            default -> getString(R.string.AutoDownloadOff);
        };
    }

    private String getNotificationSoundValue() {
        return switch (CherrygramChatsConfig.INSTANCE.getNotificationSound()) {
            case CherrygramChatsConfig.NOTIF_SOUND_DEFAULT -> getString(R.string.Default);
            case CherrygramChatsConfig.NOTIF_SOUND_IOS -> getString(R.string.RG_NotificationSound_iOS);
            default -> getString(R.string.PopupDisabled);
        };
    }

    private void showNotificationSoundSelector(Runnable runnable) {
        ArrayList<String> configStringKeys = new ArrayList<>();
        ArrayList<Integer> configValues = new ArrayList<>();

        configStringKeys.add(getString(R.string.PopupDisabled));
        configValues.add(CherrygramChatsConfig.NOTIF_SOUND_DISABLE);

        configStringKeys.add(getString(R.string.Default));
        configValues.add(CherrygramChatsConfig.NOTIF_SOUND_DEFAULT);

        configStringKeys.add(getString(R.string.RG_NotificationSound_iOS));
        configValues.add(CherrygramChatsConfig.NOTIF_SOUND_IOS);

        PopupHelper.show(configStringKeys, getString(R.string.NotificationsSound), configValues.indexOf(CherrygramChatsConfig.INSTANCE.getNotificationSound()), getContext(), i -> {
            CherrygramChatsConfig.INSTANCE.setNotificationSound(configValues.get(i));
            if (runnable != null) runnable.run();
        });
    }

    private String getHeaderSummary() {
        int active = 0;
        if (CherrygramChatsConfig.INSTANCE.getCenterChatTitle()) active++;
        if (CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton()) active++;
        if (active == 0) return getString(R.string.RG_Summary_Off);
        return formatString("RG_Summary_CountRatio", R.string.RG_Summary_CountRatio, active, 2);
    }

    private String getBottomBarSummary() {
        int active = 0;
        if (CherrygramChatsConfig.INSTANCE.getIOSMessageInputField()) active++;
        if (CherrygramChatsConfig.INSTANCE.getHideSendAsChannel()) active++;
        if (CherrygramChatsConfig.INSTANCE.getOldChannelBottomBar()) active++;
        if (CherrygramChatsConfig.INSTANCE.getHideMuteUnmuteButton()) active++;
        if (active == 0) return getString(R.string.RG_Summary_Off);
        return formatString("RG_Summary_CountRatio", R.string.RG_Summary_CountRatio, active, 4);
    }

    private String getVibrationValue() {
        return switch (CherrygramChatsConfig.INSTANCE.getVibrateInChats()) {
            case CherrygramChatsConfig.VIBRATION_CLICK -> getString(R.string.RG_Vib_Click);
            case CherrygramChatsConfig.VIBRATION_WAVE_FORM -> getString(R.string.RG_Vib_Wave);
            case CherrygramChatsConfig.VIBRATION_KEYBOARD_TAP -> getString(R.string.RG_Vib_Tap);
            case CherrygramChatsConfig.VIBRATION_LONG -> getString(R.string.RG_Vib_Long);
            default -> getString(R.string.AutoLockDisabled);
        };
    }

    private void showVibrationSelector(Runnable runnable) {
        ArrayList<String> configStringKeys = new ArrayList<>();
        ArrayList<Integer> configValues = new ArrayList<>();

        configStringKeys.add(getString(R.string.AutoLockDisabled));
        configValues.add(CherrygramChatsConfig.VIBRATION_DISABLE);

        configStringKeys.add(getString(R.string.RG_Vib_Click));
        configValues.add(CherrygramChatsConfig.VIBRATION_CLICK);

        configStringKeys.add(getString(R.string.RG_Vib_Wave));
        configValues.add(CherrygramChatsConfig.VIBRATION_WAVE_FORM);

        configStringKeys.add(getString(R.string.RG_Vib_Tap));
        configValues.add(CherrygramChatsConfig.VIBRATION_KEYBOARD_TAP);

        configStringKeys.add(getString(R.string.RG_Vib_Long));
        configValues.add(CherrygramChatsConfig.VIBRATION_LONG);

        PopupHelper.show(configStringKeys, getString(R.string.CP_VibrateInChats), configValues.indexOf(CherrygramChatsConfig.INSTANCE.getVibrateInChats()), getContext(), i -> {
            CherrygramChatsConfig.INSTANCE.setVibrateInChats(configValues.get(i));
            if (runnable != null) runnable.run();
        });
    }

    private static void handleMenuAlert(String title, List<MenuItemConfig> items, BaseFragment fragment) {
        ArrayList<CharSequence> prefTitle = new ArrayList<>();
        ArrayList<Integer> prefIcon = new ArrayList<>();
        ArrayList<Boolean> prefCheck = new ArrayList<>();
        ArrayList<Boolean> prefCheckInvisible = new ArrayList<>();
        ArrayList<Boolean> prefDivider = new ArrayList<>();
        ArrayList<Runnable> clickListener = new ArrayList<>();

        for (MenuItemConfig item : items) {
            prefTitle.add(item.title);
            prefIcon.add(item.iconRes);
            prefCheck.add(item.isChecked.get());
            prefCheckInvisible.add(item.isCheckInvisible);
            prefDivider.add(item.divider);
            clickListener.add(item.toggle);
        }

        PopupHelper.showSwitchAlert(
                title,
                fragment,
                prefTitle,
                prefIcon,
                prefCheck,
                prefCheckInvisible,
                null,
                prefDivider,
                clickListener,
                null
        );
    }

    public static class MenuItemConfig {
        String title;
        int iconRes;
        Supplier<Boolean> isChecked;
        Runnable toggle;
        boolean divider;
        boolean isCheckInvisible;

        MenuItemConfig(String title, int iconRes, Supplier<Boolean> isChecked, Runnable toggle, boolean divider, boolean isCheckInvisible) {
            this.title = title;
            this.iconRes = iconRes;
            this.isChecked = isChecked;
            this.toggle = toggle;
            this.divider = divider;
            this.isCheckInvisible = isCheckInvisible;
        }
    }

}
