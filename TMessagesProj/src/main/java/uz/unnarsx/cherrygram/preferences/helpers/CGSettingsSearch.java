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

package uz.unnarsx.cherrygram.preferences.helpers;

import static org.telegram.messenger.LocaleController.getString;

import android.net.Uri;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.SettingsSearchCell;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.ProfileActivity.SearchAdapter.SearchResult;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.camera.CameraXUtils;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper.DeepLinksRepo;

public class CGSettingsSearch {

    private final BaseFragment fragment;

    private final ArrayList<Entry> index = new ArrayList<>();
    private final ArrayList<SearchResult> results = new ArrayList<>();
    private final ArrayList<CharSequence> names = new ArrayList<>();
    private final ArrayList<CharSequence> descriptions = new ArrayList<>();
    private static final class Entry {
        final SearchResult result;
        final String title;
        final String path;
        final String keywords;
        final String extra;

        Entry(SearchResult result, String keywords) {
            this.result = result;
            this.keywords = keywords;
            title = normalize(result.searchTitle);
            path = result.path == null ? "" : normalize(TextUtils.join(" ", result.path));
            extra = keywords == null ? "" : normalize(keywords);
        }
    }

    private static String normalize(String text) {
        StringBuilder out = new StringBuilder(text.length() + 1).append(' ');
        for (int i = 0; i < text.length();) {
            int codePoint = text.codePointAt(i);
            if (Character.isLetterOrDigit(codePoint)) {
                out.appendCodePoint(Character.toLowerCase(codePoint));
            } else {
                out.append(' ');
                if (Character.isSupplementaryCodePoint(codePoint)) out.append(' ');
            }
            i += Character.charCount(codePoint);
        }
        return out.toString();
    }

    private String screenKey;
    private String screenTitle;
    private int screenIcon;

    public CGSettingsSearch(BaseFragment fragment) {
        this.fragment = fragment;

        screen(DeepLinksRepo.CG_General, R.string.AP_Header_General, R.drawable.settings_filled_solar);
        row("navigation", R.string.EP_NavigationAnimation, R.string.LiteMode);
        if (CherrygramCoreConfig.INSTANCE.getNavigationAnimation() == CherrygramCoreConfig.ANIMATION_SPRING) row("actionbarCrossfade", R.string.EP_NavigationAnimationCrossfading, R.string.LiteMode);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) row("predictiveBack", R.string.CG_PredictiveBackAnimation, R.string.LiteMode);
        row("silenceNonContacts", R.string.CP_SilenceNonContacts, R.string.SettingsNotifications);
        row("oldNotifIcon", R.string.AP_Old_Notification_Icon, R.string.SettingsNotifications);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) row("residentNotification", R.string.CG_ResidentNotification, R.string.SettingsNotifications);
        row("greetingNotification", R.string.RG_QuietNotification, R.string.SettingsNotifications);
        row("ignoreMentions", R.string.CG_IgnoreMentions, R.string.RG_Header_Mentions);
        if (CherrygramCoreConfig.INSTANCE.getIgnoreMentions()) row("ignoreMentionsExclusions", R.string.CG_IgnoreMentionsIgnoredChats, R.string.RG_Header_Mentions);
        if (CherrygramCoreConfig.INSTANCE.getIgnoreMentions()) row("ignoreMentionsAutoRead", R.string.CG_IgnoreMentionsAutoRead, R.string.RG_Header_Mentions);
        row("hideStories", R.string.CP_HideStories, R.string.FilterStories);
        row("archiveStories", R.string.CP_ArchiveStories, R.string.FilterStories);
        row("archiveStoriesUsers", R.string.FilterContacts, R.string.CP_ArchiveStories);
        row("archiveStoriesChannels", R.string.FilterChannels, R.string.CP_ArchiveStories);
        row("tabletMode", R.string.AP_Tablet_Mode, R.string.AP_Header_General);
        row("filterZalgo", R.string.RG_FilterZalgo, R.string.AP_Header_General);
        row("noRounding", R.string.RG_NoRounding, R.string.AP_Header_General);
        row("archiveOnPull", R.string.RG_ArchiveOnPull, R.string.AP_Header_General);
        row("downloadSpeedBoost", R.string.EP_DownloadSpeedBoost, R.string.EP_Network);
        row("uploadSpeedBoost", R.string.EP_UploadloadSpeedBoost, R.string.EP_Network);
        row("slowNetworkMode", R.string.EP_SlowNetworkMode, R.string.EP_Network);
        row("autoUpdateComponents", R.string.RG_AutoUpdateComponents, R.string.UP_Category_Updates);

        screen(DeepLinksRepo.CG_Appearance, R.string.AP_Header_Appearance, R.drawable.settings_palette_filled_solar);
        row("chatUiStyle", R.string.RG_UiStyle, R.string.RG_Header_StyleAndTheme);
        row("chatColorScheme", R.string.RG_ColorScheme, R.string.RG_Header_StyleAndTheme);
        row("appearance", R.string.RG_ThemeAndColors, R.string.RG_Header_StyleAndTheme);
        row("iconPack", R.string.AP_IconReplacements, R.string.RG_Header_StyleAndTheme);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) row("iconBasedSplash", R.string.AP_IconBasedSplash, R.string.RG_Header_StyleAndTheme);
        row("avatarShape", R.string.RG_CosmeticsDefaultShape, R.string.RG_Header_Layout);
        row("systemFonts", R.string.AP_SystemFonts, R.string.RG_Header_FontsAndEmoji);
        row("importFont", R.string.RG_ImportFont, R.string.RG_Header_FontsAndEmoji);
        row("systemEmoji", R.string.AP_SystemEmoji, R.string.RG_Header_FontsAndEmoji);
        row("emojiPack", R.string.RG_EmojiPack, R.string.RG_Header_FontsAndEmoji);
        row("importEmoji", R.string.RG_ImportEmoji, R.string.RG_Header_FontsAndEmoji);
        row("animatedWallpaper", R.string.RG_VideoWallpaper, R.string.RG_Header_Wallpapers);
        if (me.s0nd3r.rustgram.core.RustAnimatedWallpaper.hasWallpaperFile()) {
            row("editAnimatedWallpaper", R.string.RG_WallpaperFraming, R.string.RG_Header_Wallpapers);
        }
        row("customBackground", R.string.CP_CustomWallpapers, R.string.RG_Header_Wallpapers);
        row("centerTitle", R.string.AP_CenterTitle, R.string.RG_InterfaceTweaks);
        row("hideSearchBar", R.string.AP_HideSearchBar, R.string.RG_InterfaceTweaks);
        row("snowflakes", R.string.CP_Snowflakes_Header, R.string.RG_InterfaceTweaks);
        row("particleStyle", R.string.RG_ParticleStyle_Title, R.string.RG_InterfaceTweaks);
        row("motionBlur", R.string.RG_MotionBlur, R.string.RG_InterfaceTweaks);
        row("switchColor", R.string.RG_SwitchColor, R.string.RG_InterfaceTweaks);
        row("dividers", R.string.AP_DisableDividers, R.string.RG_InterfaceTweaks);
        row("glareEffects", R.string.CP_StrokeOnViews, R.string.AP_Header_Appearance);
        row("glareEffectsType", R.string.AP_StrokeOnViews_Type, R.string.CP_StrokeOnViews);

        screen("rg_pixel_pets_settings", R.string.RG_Pets_Settings, R.drawable.msg_openprofile, getString(R.string.RG_ClawdPet_Header));
        row("petsEnabled", R.string.RG_Pets_Enable, R.string.RG_Pets_Section_General);
        row("pixelPetsPicker", R.string.RG_Pets_Title, R.string.RG_Pets_Section_General, R.string.RG_Pets_PickPet);
        row("petsShowProfile", R.string.RG_Pets_ShowProfile, R.string.RG_Pets_Section_General);
        row("petsShowChats", R.string.RG_Pets_ShowChats, R.string.RG_Pets_Section_General);
        row("petsShowDialogs", R.string.RG_Pets_ShowDialogs, R.string.RG_Pets_Section_General);
        row("petsShowOthers", R.string.RG_Pets_ShowOthers, R.string.RG_Pets_Section_General);
        row("clawdPetSize", R.string.RG_ClawdPet_Size, R.string.RG_Pets_Section_General);
        row("clawdPetColor", R.string.RG_ClawdPet_Color, R.string.RG_Pets_Section_General);
        row("clawdCompanionMode", R.string.RG_ClawdPet_Companion, R.string.RG_Pets_Section_General);
        row("petsAnimEnabled", R.string.RG_Pets_AnimEnabled, R.string.RG_Pets_Section_Animation);
        row("petsAnimSpeed", R.string.RG_Pets_AnimSpeed, R.string.RG_Pets_Section_Animation);
        row("petsExtraAnims", R.string.RG_Pets_ExtraAnims, R.string.RG_Pets_Section_Animation);
        row("petsReduceMotion", R.string.RG_Pets_ReduceMotion, R.string.RG_Pets_Section_Animation);
        row("petsEcoMode", R.string.RG_Pets_EcoMode, R.string.RG_Pets_Section_Performance);
        row("petsPauseOffscreen", R.string.RG_Pets_PauseOffscreen, R.string.RG_Pets_Section_Performance);
        row("petsMaxConcurrent", R.string.RG_Pets_MaxConcurrent, R.string.RG_Pets_Section_Performance);

        screen("rg_icons", R.string.RGPluginPacks, R.drawable.settings_palette_filled_solar);
        screen(DeepLinksRepo.CG_App_Icon, R.string.AppIcon, R.drawable.settings_palette_filled_solar);

        screen(DeepLinksRepo.CG_Folders, R.string.CP_Filters_Header, R.drawable.settings_palette_filled_solar);
        row("hideAllChatsTab", R.string.CP_NewTabs_RemoveAllChats, null);
        row("hideCounterInTabs", R.string.CP_NewTabs_NoCounter, null);
        row("includeMutedInCounters", R.string.CP_IncludeMutedIn_FolderCounters, null);
        row("tabStyle", R.string.AP_Tab_Style, null);
        row("stroke", R.string.AP_Tab_Style_Stroke, null);
        row("folderNameInHeader", R.string.AP_FolderNameInHeader, null);
        row("foldersAtBottom", R.string.AP_FoldersAtBottom, null);

        screen(DeepLinksRepo.CG_Tabs, R.string.CP_MainTabs_Header, R.drawable.settings_palette_filled_solar);
        row("enableTabs", R.string.CP_MainTabs_ShowTabs, R.string.CP_MainTabs_Layout);
        row("openSettings", R.string.CP_MainTabs_OpenSettings, R.string.CP_MainTabs_Layout);
        row("showTitles", R.string.CP_MainTabs_ShowTabsTitle, R.string.RG_Header_TabAppearance);
        row("forceOpenChats", R.string.CP_MainTabs_ForceOpenChats, R.string.RG_Header_TabActions);
        row("iosPreset", R.string.RG_IosPreset, R.string.RG_Header_TabActions);
        row("resetTabs", R.string.ThemeResetToDefaults, R.string.RG_Header_TabActions);

        screen(DeepLinksRepo.CG_Messages_And_Profiles, R.string.CP_ProfileReplyBackground, R.drawable.settings_palette_filled_solar);
        row("showForwardDate", R.string.CP_ForwardMsgDate, R.string.CP_CustomizeMessage);
        row("showPencilIcon", R.string.AP_ShowPencilIcon, R.string.CP_CustomizeMessage);
        row("showSeconds", R.string.CP_ShowSeconds, R.string.CP_CustomizeMessage);
        row("disablePremiumStatuses", R.string.CP_DisablePremiumStatuses, R.string.CP_CustomizeMessage);
        row("replyBackground", R.string.CP_ReplyBackground, R.string.CP_CustomizeMessage);
        row("replyColors", R.string.CP_ReplyCustomColors, R.string.CP_CustomizeMessage);
        row("replyEmoji", R.string.CP_ReplyBackgroundEmoji, R.string.CP_CustomizeMessage);
        row("roundProfileActions", R.string.CP_RoundProfileActions, R.string.CP_CustomizeProfile);
        row("profilePreviews", R.string.Info, R.string.Info);
        row("hidePhoneNumber", R.string.CP_ProfileHidePhoneNumbers, R.string.Info);
        row("channelPreview", R.string.CP_ProfileChannelPreview, R.string.Info);
        row("showIdDc", R.string.AP_ShowID, R.string.Info);
        row("birthdayPreview", R.string.CP_ProfileBirthDatePreview, R.string.Info);
        row("businessPreview", R.string.CP_ProfileBusinessPreview, R.string.Info);
        row("premiumSection", R.string.TelegramPremium, R.string.TelegramPremium);
        row("profileBackground", R.string.CP_ProfileBackgroundColor, R.string.TelegramPremium);
        row("newProfileDesign", R.string.CG_NewProfileDesign, R.string.TelegramPremium);
        row("profileEmoji", R.string.CP_ProfileBackgroundEmoji, R.string.TelegramPremium);

        screen(DeepLinksRepo.CG_Chats, R.string.FilterChats, R.drawable.settings_chats_filled_solar);
        row("header", R.string.AP_Header, R.string.RG_Header_ChatAppearance);
        row("centerTitle", R.string.AP_CenterTitle, R.string.RG_Header_ChatAppearance);
        if (CherrygramChatsConfig.INSTANCE.getCenterChatTitle()) {
            row("adaptiveWidth", R.string.AP_CenterTitle_AdaptiveWidth, R.string.RG_Header_ChatAppearance);
        }
        row("unreadBadge", R.string.CP_UnreadBadgeOnBackButton, R.string.RG_Header_ChatAppearance);
        if (CherrygramChatsConfig.INSTANCE.getCenterChatTitle() && CherrygramChatsConfig.INSTANCE.getUnreadBadgeOnBackButton()) {
            row("unreadBadgeIOS", R.string.CP_UnreadBadgeOnBackButton_IOS, R.string.RG_Header_ChatAppearance);
        }
        row("chatMenuShortcuts", R.string.CP_ChatMenuShortcuts, R.string.RG_Header_ChatTools);
        row("bottomBar", R.string.CP_BottomBar, R.string.RG_Header_ChatAppearance);
        row("iosInputField", R.string.CP_iOSMessageInputField, R.string.RG_Header_ChatAppearance);
        row("hideSendAs", R.string.CP_HideSendAsChannel, R.string.RG_Header_ChatAppearance);
        row("oldChannelBottomBar", R.string.CP_OldChannelBottomBar, R.string.RG_Header_ChatAppearance, R.string.CP_OldChannelBottomBar_Desc);
        row("hideBottomBar", R.string.CP_HideMuteUnmuteButton, R.string.RG_Header_ChatAppearance);
        row("recentsCounter", R.string.CP_Slider_RecentEmojisAndStickers, R.string.RG_Header_ChatAppearance);
        row("customSaved", R.string.EP_CustomChat, R.string.RG_Header_SavedMessages);
        row("quoteReplies", R.string.CP_AutoQuoteReplies, R.string.RG_Header_ChatActions);
        row("swipeToNext", R.string.CP_DisableSwipeToNext, R.string.RG_Header_ChatActions);
        row("vibration", R.string.CP_DisableVibration, R.string.RG_Header_ChatActions);
        row("linksInIV", R.string.CP_OpenLinksInIV, R.string.RG_Header_ChatActions);
        row("confirmSendStickers", R.string.RG_ConfirmSendStickers, R.string.RG_Header_ChatActions);
        row("hideDateOnScroll", R.string.RG_HideDateOnScroll, R.string.RG_Header_ChatActions);
        row("copyMsgIdShortcut", R.string.RG_CopyMsgIdShortcut, R.string.RG_Header_ChatActions);
        row("replaceEditedIcon", R.string.RG_ReplaceEditedWithIcon, R.string.RG_Header_ChatActions);
        row("hideKeyboard", R.string.CP_HideKbdOnScroll, null);
        row("multiMic", R.string.CP_RecordMultiMic, R.string.CP_Header_Record);
        if (CherrygramChatsConfig.INSTANCE.getRecordMultiMic()) {
            row("recordInStereo", R.string.CP_RecordInStereo, R.string.CP_Header_Record);
        }
        row("muteSystemSounds", R.string.CP_MuteSystemSounds, R.string.CP_Header_Record);
        row("voiceAutoPlay", R.string.CP_VoiceMessagesAutoPlay, R.string.CP_Header_Record);
        row("playVideoOnVolumeClick", R.string.CP_PlayVideo, null);
        row("videoAutoPause", R.string.CP_AutoPauseVideo, null);
        row("maxVideoQuality", R.string.CP_MaxVideoQuality, null);
        row("doubleTapToSeek", R.string.CP_VideoSeekDuration, null);
        row("notificationSound", R.string.NotificationsSound, R.string.SettingsNotifications);
        row("inChatVibration", R.string.CP_VibrateInChats, R.string.SettingsNotifications);

        screen(DeepLinksRepo.CG_Messages, R.string.MessagesSettings, R.drawable.settings_chats_filled_solar);
        row("bubbleSize", R.string.CP_Messages_Size, R.string.RG_Header_MessageLook);
        row("directShare", R.string.DirectShare, R.string.RG_Header_MessageLook);
        row("wideLayout", R.string.CP_WideMessagesLayout, R.string.RG_Header_MessageLook);
        row("hideTimeOnStickers", R.string.CP_TimeOnStick, R.string.RG_Header_MessageLook);
        row("vttProvider", R.string.CP_GeminiAI_VoiceTranscriptionProvider, null);
        row("leftButtonAction", R.string.CP_LeftBottomButtonAction, R.string.RG_Header_ChatActions);
        row("doubleTapAction", R.string.CP_DoubleTapAction, R.string.RG_Header_ChatActions);
        row("slideAction", R.string.CG_MsgSlideAction, R.string.RG_Header_ChatActions);
        row("deleteForAll", R.string.CP_DeleteForAll, R.string.RG_Header_ChatActions);
        row("reactionsOverlay", R.string.CP_DisableReactionsOverlay, R.string.RG_Header_ReactionsAndStickers);
        row("reactionsAnimation", R.string.CP_DisableReactionAnim, R.string.RG_Header_ReactionsAndStickers);
        row("tapsOnPremStickers", R.string.CP_DisablePremStickAnim, R.string.RG_Header_ReactionsAndStickers);
        row("premStickersAutoPlay", R.string.CP_DisablePremStickAutoPlay, R.string.RG_Header_ReactionsAndStickers);

        screen(DeepLinksRepo.CG_Message_Menu, R.string.CP_MessageMenu, R.drawable.settings_chats_filled_solar);
        row("blurBehindMessage", R.string.RG_BlurBehindMessage, R.string.RG_Header_MenuStyle);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) row("iosMsgMenu", R.string.CP_BlurMessageMenu, R.string.RG_Header_MenuStyle);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) row("nativeBlur", R.string.CP_MessageMenuNativeBlur, R.string.RG_Header_MenuStyle);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) row("openByLongPress", R.string.CG_MsgMenuOpenByLongPress, R.string.RG_Header_MenuStyle);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) row("showWholeAlbum", R.string.CG_MsgMenuShowWholeAlbum, R.string.RG_Header_MenuStyle);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) row("rememberKbdState", R.string.CP_RememberKeyboardState, R.string.RG_Header_MenuStyle);
        row("menuItems", R.string.CP_MessageMenuItems, R.string.RG_Header_MenuItems);
        row("compactMsgMenu", R.string.CP_MessageMenuCompactLayout, R.string.RG_Header_MenuItems);

        screen(DeepLinksRepo.CG_Message_Filters, R.string.CP_Message_Filtering, R.drawable.settings_chats_filled_solar);
        row("enableMessageFilter", R.string.CP_Message_Filtering_Filter, R.string.General);
        row("translitDetection", R.string.CP_Message_Filtering_Translit, R.string.General);
        row("exactWordMatch", R.string.CP_Message_Filtering_Exact_Words, R.string.General);
        row("exclusionsSettings", R.string.CP_Message_Filtering_Exclusions, R.string.General);
        row("excludeUsers", R.string.CP_Message_Filtering_Exclusions_Users, R.string.General);
        row("excludeBots", R.string.CP_Message_Filtering_Exclusions_Bots, R.string.General);
        row("excludeGroups", R.string.CP_Message_Filtering_Exclusions_Groups, R.string.General);
        row("excludeChannels", R.string.CP_Message_Filtering_Exclusions_Channels, R.string.General);
        row("filterFromBlocked", R.string.CP_Message_Filtering_FilterBlocked, R.string.RG_Header_FilterDisplay);
        row("filterEntities", R.string.CP_Message_Filtering_Entities, R.string.RG_Header_FilterDisplay);
        row("spoilAll", R.string.CP_Message_Filtering_HideAll, R.string.RG_Header_FilterDisplay);
        row("collapseMessages", R.string.CP_Message_Filtering_Collapse, R.string.RG_Header_FilterDisplay);
        row("transparency", R.string.CP_Message_Filtering_Transparent, R.string.RG_Header_FilterDisplay);

        screen(DeepLinksRepo.CG_Gemini, R.string.CP_GeminiAI_Header, R.drawable.settings_chats_filled_solar);
        row("apiKeyField", R.string.CP_GeminiAI_API_Key, null);
        row("modelName", R.string.CP_GeminiAI_Model, null);
        row("systemPrompt", R.string.CP_GeminiAI_System_Prompt, null);
        row("temperature", R.string.CP_GeminiAI_Temperature, null);
        if (CherrygramMessagesConfig.INSTANCE.getGeminiProxyMode() == CherrygramMessagesConfig.GEMINI_PROXY_CUSTOM) {
            row("proxyAddress", R.string.Proxy, null);
        }
        row("baseUrl", R.string.CP_GeminiAI_Base_URL, null);

        screen(DeepLinksRepo.CG_Camera, R.string.CP_Category_Camera, R.drawable.settings_camera_filled_solar);
        if (CameraXUtils.isCameraXSupported()) row("cameraType", R.string.CP_CameraType, null);
        row("disableAttachCamera", R.string.CP_DisableCam, R.string.CP_Category_Camera);
        row("aspectRatio", R.string.CP_CameraAspectRatio, R.string.CP_Category_Camera);
        row("dualCamera", R.string.CP_CameraDualCamera, R.string.CP_Header_Videomessages);
        row("rearCamera", R.string.CP_RearCam, R.string.CP_Header_Videomessages);
        if (CameraXUtils.isCurrentCameraCameraX()) row("startFromUW", R.string.CP_CameraUW, R.string.CP_Header_Videomessages);
        row("cameraQuality", R.string.CP_CameraQuality, R.string.CP_Header_Videomessages);
        row("outputResolution", R.string.RoundVideoOutputResolution, R.string.CP_Header_Videomessages);
        row("bitrate", R.string.RoundVideoBitrate, R.string.CP_Header_Videomessages);
        row("fps", "FPS", R.string.CP_Header_Videomessages);
        row("cameraEnhancements", R.string.CP_CategoryEnhancements, R.string.CP_Header_Videomessages);
        if (CameraXUtils.isCurrentCameraCameraX()) row("exposureSlider", R.string.CP_ExposureSliderPosition, R.string.CP_Header_Videomessages);
        row("centerControlButtons", R.string.CP_CenterCameraControlButtons, R.string.CP_Header_Videomessages);

        screen(DeepLinksRepo.CG_Experimental, R.string.EP_Category_Experimental, R.drawable.settings_tube_filled_solar);
        row("oomHandler", R.string.RG_Exp_OomHandler, null);
        if (!CherrygramCoreConfig.isStandaloneStableBuild() && !CherrygramCoreConfig.isPlayStoreBuild()) row("toastRpcErrors", R.string.RG_Exp_RpcErrors, R.string.RG_Header_SystemDebug);
        row("oldTimeStyle", R.string.RG_Exp_OldTimeStyle, R.string.RG_Header_SystemDebug);
        if (CherrygramCoreConfig.isDevBuild()) row("safeSurf", R.string.RG_Exp_SafeSurf, R.string.RG_Header_SystemDebug);
        row("performanceClass", R.string.RG_Exp_PerfClass, R.string.RG_Header_SystemDebug);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) row("fixCalls", R.string.RG_Exp_FixCallsNotif, R.string.RG_Header_SystemDebug);
        row("replacePunctuation", R.string.RG_Exp_ReplacePunct, R.string.RG_Header_InputFixes);
        row("editTextSuggestionsFix", R.string.RG_Exp_EditTextFix, R.string.RG_Header_InputFixes);
        row("fixChineseKeyboards", R.string.RG_Exp_FixChineseKbd, R.string.RG_Header_InputFixes);
        if (CameraXUtils.isCurrentCameraCameraX()) row("fixZoomSlider", R.string.RG_Exp_FixZoom, R.string.RG_Header_InputFixes);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) row("audioSource", R.string.RG_Exp_AudioSource, R.string.CP_Header_Record);
        row("sendVideosMaxQuality", R.string.RG_Exp_SendMaxQuality, R.string.CP_Header_Record);
        row("playGifsAsVideos", R.string.RG_Exp_PlayGifAsVideo, R.string.CP_Header_Record);
        row("hideVideoTimestamp", R.string.RG_Exp_HideTimestamp, R.string.CP_Header_Record);

        screen(DeepLinksRepo.CG_Privacy, R.string.SettingsPrivacySecurity, R.drawable.settings_privacy_solar_filled);
        row("hideArchivedStories", R.string.RG_CompactHideArchivedStories, R.string.RG_Header_ArchiveAndStories);
        row("hideArchive", R.string.SP_HideArchive, R.string.RG_Header_ArchiveAndStories);
        if (fragment.getChatsPasswordHelper().checkBiometricAvailable()) {
            row("passcodeLock", R.string.Passcode, R.string.Passcode);
            row("lockChats", R.string.RG_CompactLockChats, R.string.Passcode);
            row("lockSecretChats", R.string.RG_CompactLockSecret, R.string.Passcode);
            row("lockArchivedChats", R.string.RG_CompactLockArchive, R.string.Passcode);
            if (CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat()) {
                row("lockedChats", R.string.SP_LockedChats, R.string.Passcode);
            }
            row("askPasscodeToDelete", R.string.SP_AskPinBeforeDelete, R.string.Passcode);
            row("useSystemPin", R.string.SP_AllowUseSystemPasscode, R.string.Passcode);
        }
        row("testFingerprint", R.string.SP_TestFingerprint, R.string.Passcode);
        row("ghostMode", R.string.RG_GhostMode, R.string.RG_GhostAndVault_Header);
        row("ghostDontRead", R.string.RG_GhostDontRead, R.string.RG_GhostAndVault_Header);
        row("ghostDontReadStories", R.string.RG_GhostDontReadStories, R.string.RG_GhostAndVault_Header);
        row("ghostDontTyping", R.string.RG_GhostDontTyping, R.string.RG_GhostAndVault_Header);
        row("ghostDontOnline", R.string.RG_GhostDontOnline, R.string.RG_GhostAndVault_Header);
        row("saveDeletedMsgs", R.string.RG_SaveDeletedMsgs, R.string.RG_GhostAndVault_Header);
        row("saveDisappearingMedia", R.string.RG_SaveDisappearingMedia, R.string.RG_GhostAndVault_Header);
        row("saveEditHistory", R.string.RG_SaveEditHistory, R.string.RG_GhostAndVault_Header);
        row("openVault", R.string.RG_Vault_Title, R.string.RG_GhostAndVault_Header);
        row("stripUrlTrackers", R.string.RG_StripTrackers, R.string.RG_Header_LinkProtection);
        row("urlShield", R.string.RG_UrlShield_Title, R.string.RG_Header_LinkProtection);
        row("deleteAccount", R.string.SP_DeleteAccount, R.string.RG_Header_Account);

        screen(DeepLinksRepo.CG_About, R.string.CGP_Header_About, R.drawable.settings_info_filled_solar);
        row("checkUpdates", R.string.UP_CheckForUpdates, null);
        row("sourceCode", R.string.CGP_Source, R.string.CGP_About_Project);
        row("basedOn", R.string.RG_BasedOnCherrygram, R.string.CGP_About_Project);
        row("privacyPolicy", R.string.PrivacyPolicy, R.string.CGP_About_Project);

        screen("rg_other_settings", R.string.RG_Advanced_Title, R.drawable.msg_customize);
        screen("rg_control_center", R.string.RG_ControlCenter_Title, R.drawable.settings_customize_filled_solar);
        row("presets", R.string.RG_Presets_Header, null);
        row("savePreset", R.string.RG_Preset_CustomSave, null);
        row("vanillaMode", R.string.RG_Vanilla_Title, null);
        row("focusTimer", R.string.RG_Focus_Title, R.string.RG_Automation_Header);
        row("autoBatteryThreshold", R.string.RG_Auto_Battery_Threshold, R.string.RG_Automation_Header);
        row("autoCellular", R.string.RG_Auto_Cellular, R.string.RG_Automation_Header);
        row("autoQuietHours", R.string.RG_Auto_Quiet_Hours, R.string.RG_Automation_Header);
        row("chatOverrides", R.string.RG_PerChat_ListTitle, R.string.RG_PerChatAndText_Header);
        row("enableMacros", R.string.RG_Macros_Enabled, R.string.RG_PerChatAndText_Header);
        row("textMacros", R.string.RG_Macros_Title, R.string.RG_PerChatAndText_Header);
        row("quickSnippets", R.string.RG_Snippets_Title, R.string.RG_PerChatAndText_Header);
        row("exportJson", R.string.RG_Config_ExportClipboard, R.string.RG_Tools_Header);
        row("importJson", R.string.RG_Config_ImportClipboard, R.string.RG_Tools_Header);
        row("selectiveReset", R.string.RG_Config_SelectiveReset, R.string.RG_Tools_Header);
        screen("rg_diagnostics", R.string.RG_Diagnostics_Title, R.drawable.bug_solar);
        row("notificationPreview", R.string.RG_NotificationPreview, R.string.RG_Diag_SessionHeader);
        row("workerPing", R.string.RG_Worker_CheckPing, R.string.RG_Worker_Header);
        row("permUsage", R.string.RG_Diag_GameActivity, R.string.RG_Diag_PermHeader);
        row("permNotif", R.string.RG_Diag_MusicActivity, R.string.RG_Diag_PermHeader);
        screen("rg_engine", R.string.RG_Engine_Title, R.drawable.msg2_data);
        row("highRefresh", R.string.RG_HighRefreshUnlock, R.string.RG_Engine_Exclusive);
        row("pingDc", R.string.RG_Engine_PingDC, R.string.RG_Engine_Exclusive);
        row("rustPerfBoost", R.string.RG_RustPerfBoost, R.string.RG_RustOptimizations);
        row("scrollThrottleBg", R.string.RG_ScrollThrottleBg, R.string.RG_RustOptimizations);
        row("ftsIndexing", R.string.RG_FtsIndexing, R.string.RG_RustOptimizations);
        row("rustCryptoAccel", R.string.RG_RustCryptoAccel, R.string.RG_RustOptimizations);
        row("rustFlushCache", R.string.RG_RustFlushCache, R.string.RG_RustOptimizations);
        row("miniAppEngine", R.string.RG_MiniAppEngine, R.string.RG_MiniApp_Header);
        row("geckoModule", R.string.RG_GeckoModule_Title, R.string.RG_MiniApp_Header);
        screen("rg_plugins", R.string.RG_Plugins_Title, R.drawable.menu_feature_code);
        screen("rg_plugin_catalog", R.string.RGPluginCatalog, R.drawable.menu_feature_code);
        screen("rg_bot_studio", R.string.RG_BotStudio_Title, R.drawable.msg_bot);
        screen("rg_chat_effects", R.string.RG_ChatEffects, R.drawable.msg_premium_liststar, getString(R.string.RG_Summary_ChatEffectsSub));
        row("localPremium", R.string.RG_LocalPremium, null);
        row("localStatus", R.string.RG_LocalStatus, null);
        row("hideAds", R.string.RG_HideAdsChannels, null);
        row("typingAnimation", R.string.RG_TypingAnimation, null);
        row("sendAnimation", R.string.RG_SendAnimation, null);
        screen("rg_banner_and_activity", R.string.RG_CosmeticsProfile, R.drawable.msg_openprofile);
        row("editProfile", R.string.RG_CosmeticsEdit, null);
        row("profileColors", R.string.RG_CosmeticsColors, null);
        row("myAvatarShape", R.string.RG_AvatarShape, R.string.RG_CosmeticsStyle);
        row("displayName", R.string.RG_CosmeticsName, R.string.RG_CosmeticsStyle);
        row("bannerParticles", R.string.RG_CosmeticsParticles, R.string.RG_CosmeticsStyle);
        row("bannerMode", R.string.RG_Banner_Mode, R.string.RG_Banner_Header);
        long uid = fragment.getUserConfig().getClientUserId();
        if (uid > 0) {
            CherrygramAppearanceConfig.OwnerPreferences owner = CherrygramAppearanceConfig.INSTANCE.forOwnerUid(uid);
            if (owner.getProfileBannerMode() == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                    && !TextUtils.isEmpty(owner.getBannerLocalCachePath())) {
                row("customizeLayout", R.string.RG_Banner_CustomizeLayout, R.string.RG_Banner_Header);
            }
        }
        row("showOtherBanners", R.string.RG_Banner_ShowOthers, R.string.RG_Banner_Header);
        row("sharePresence", R.string.RG_Presence_Share, R.string.RG_Presence_Header);
        row("shareVoice", R.string.RG_Presence_ShareVoice, R.string.RG_Presence_Header);
        row("shareGames", R.string.RG_Presence_ShareGames, R.string.RG_Presence_Header);
        row("shareMusic", R.string.RG_Presence_ShareMusic, R.string.RG_Presence_Header);
        row("petRealtimeSync", R.string.RG_ClawdPet_RealtimeSync, R.string.RG_ClawdPet_Header);
        row("workerUrl", R.string.RG_Worker_Url, R.string.RG_Worker_Header);
        row("checkPing", R.string.RG_Worker_CheckPing, R.string.RG_Worker_Header);
    }

    private void screen(String key, int titleRes, int icon) {
        screen(key, titleRes, icon, null);
    }

    private void screen(String key, int titleRes, int icon, String keywords) {
        screenKey = key;
        screenTitle = getString(titleRes);
        screenIcon = icon;
        add(screenTitle, null, icon, null, keywords);
    }

    private void row(String slug, Object title, Object header) {
        row(slug, title, header, null);
    }

    private void row(String slug, Object title, Object header, Object keywords) {
        final String titleText = title instanceof Integer ? getString((Integer) title) : (String) title;
        String headerText = header instanceof Integer ? getString((Integer) header) : (String) header;
        if (TextUtils.equals(headerText, titleText) || TextUtils.equals(headerText, screenTitle)) {
            headerText = null;
        }
        String keywordsText = keywords instanceof Integer ? getString((Integer) keywords) : (String) keywords;
        add(titleText, headerText, screenIcon, slug, keywordsText);
    }

    private void add(String title, String header, int icon, String row, String keywords) {
        final String key = screenKey;
        final String path = "/cgSettings/" + key + (row != null ? "?r=" + row : "");
        final Runnable open = () -> DeeplinkHelper.processDeepLink(Uri.parse("https://t.me" + path), f -> {}, () -> {}, null);

        final int guid = index.size() + 1;
        final SearchResult result;
        if (row == null) {
            result = new SearchResult(guid, title, icon, open);
        } else if (header == null) {
            result = new SearchResult(guid, title, null, screenTitle, icon, open);
        } else {
            result = new SearchResult(guid, title, null, screenTitle, header, icon, open);
        }
        result.withLink("https://" + fragment.getMessagesController().linkPrefix + path);
        index.add(new Entry(result, keywords));
    }

    public void search(String text) {
        results.clear();
        names.clear();
        descriptions.clear();
        String normalized = normalize(text).trim();
        if (normalized.isEmpty()) return;

        String[] terms = normalized.split(" +");
        String[] alternatives = new String[terms.length];
        for (int i = 0; i < terms.length; i++) {
            String translit = LocaleController.getInstance().getTranslitString(terms[i]);
            if (!TextUtils.isEmpty(translit) && !translit.equals(terms[i])) {
                alternatives[i] = " " + translit;
            }
            terms[i] = " " + terms[i];
        }

        int color = fragment.getThemedColor(Theme.key_windowBackgroundWhiteBlueText4);
        entries:
        for (Entry entry : index) {
            SpannableStringBuilder name = null;
            SpannableStringBuilder description = null;
            for (int i = 0; i < terms.length; i++) {
                String term = terms[i];
                String alternative = alternatives[i];
                int found = entry.title.indexOf(term);
                if (found < 0 && alternative != null) {
                    term = alternative;
                    found = entry.title.indexOf(term);
                }
                if (found >= 0) {
                    if (name == null) name = new SpannableStringBuilder(entry.result.searchTitle);
                    name.setSpan(new ForegroundColorSpan(color), found, found + term.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    continue;
                }
                term = terms[i];
                if (entry.path.contains(term) || alternative != null && entry.path.contains(alternative)) continue;
                if (entry.keywords == null) continue entries;
                found = entry.extra.indexOf(term);
                if (found < 0 && alternative != null) {
                    term = alternative;
                    found = entry.extra.indexOf(term);
                }
                if (found < 0) continue entries;
                if (description == null) description = new SpannableStringBuilder(entry.keywords);
                description.setSpan(new ForegroundColorSpan(color), found, found + term.length() - 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            results.add(entry.result);
            names.add(name == null ? entry.result.searchTitle : name);
            descriptions.add(description);
        }
    }

    public void fillItems(ArrayList<UItem> items) {
        if (results.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.NoResult)));
            return;
        }
        for (int i = 0; i < results.size(); i++) {
            final UItem item = SettingsSearchCell.Factory.of(names.get(i), results.get(i));
            item.subtext = descriptions.get(i);
            items.add(item);
        }
        items.add(UItem.asShadow(null));
    }

}
