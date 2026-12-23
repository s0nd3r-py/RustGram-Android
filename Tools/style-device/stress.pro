# Keep only for disposable CI builds. The same reflection boundary on both APKs.
-keep class org.telegram.ui.ThemeActivity { *** listView; *** rustPresetsRow; *** themeListRow2; *** bubbleRadiusRow; void setBubbleRadius(...); }
-keep class org.telegram.ui.ThemeActivity$BubbleRadiusCell { *** sizeBar; }
-keep class org.telegram.ui.DialogsActivity { *** getListView(...); *** getDialogsAdapter(...); }
-keep class org.telegram.ui.SettingsActivity { *** listView; }
-keep class org.telegram.ui.ProfileActivity { *** giftsView; *** rustBanner*; void updateProfileData(...); }
-keep class org.telegram.ui.Stars.ProfileGiftsView { *** update(...); *** gifts; *** animatedGifts; }
-keep class org.telegram.ui.Stars.StarsController { public static *** getInstance(...); public *** getProfileGiftsList(...); }
-keep class org.telegram.ui.Stars.StarsController$GiftsList { <fields>; *** notify(...); }
-keep class org.telegram.tgnet.tl.TL_stars$*Gift* { <fields>; <init>(); }
-keep class org.telegram.tgnet.TLRPC$*Document* { <fields>; <init>(); }
-keep class org.telegram.tgnet.TLRPC$*essageMedia* { <fields>; <init>(); }
-keep class org.telegram.tgnet.TLRPC$*Photo* { <fields>; <init>(); }
-keep class org.telegram.tgnet.TLRPC$*WebPage* { <fields>; <init>(); }
-keep class org.telegram.tgnet.TLRPC$*StickerSet* { <fields>; <init>(); }
-keep class org.telegram.tgnet.TLRPC$*FileLocation* { <fields>; <init>(); }
-keepclassmembers class org.telegram.tgnet.TLRPC$Message { *** media; }
-keepclassmembers class org.telegram.tgnet.TLRPC$User { *** self; *** photo; }
-keep class org.telegram.messenger.FileLoader { public static *** getInstance(...); public *** getPathToAttach(...); }
-keep class org.telegram.messenger.MessagesController { *** getAllDialogs(...); *** dialogs_dict; *** sortDialogs(...); }
-keep class org.telegram.tgnet.ConnectionsManager { public static *** getInstance(...); public *** getConnectionState(...); public *** getCurrentNetworkType(...); public *** isNetworkOnline(...); *** requests*; }
-keep class org.telegram.messenger.ApplicationLoader { public static *** isNetworkOnline(...); public static *** getCurrentNetworkType(...); }
-keep class org.telegram.messenger.SharedConfig { public static *** bubbleRadius; }
-keep class androidx.recyclerview.widget.RecyclerView { public *** scrollToPosition(...); public *** findViewHolderForAdapterPosition(...); public int getChildAdapterPosition(android.view.View); }
-keep class uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig { public *; public *** get*(...); public *** set*(...); }
-keep class uz.unnarsx.cherrygram.profile.CGProfileGiftsView { *** update(...); *** *ubble*; *** gifts; }
-keep class uz.unnarsx.cherrygram.preferences.RustControlCenterEntry { <init>(); }
-keep class uz.unnarsx.cherrygram.preferences.PluginsPreferencesEntry { <init>(); }
-keep class uz.unnarsx.cherrygram.preferences.AppIconsPreferencesEntry { <init>(); }
-keep class me.s0nd3r.rustgram.core.RustThemeController { *** getPickerPresetItems(...); *** applyColorScheme(...); *** selectedPickerId(...); }
-keep class me.s0nd3r.rustgram.core.RustTheme* { *** getId(...); *** presetsList; }
-keep class me.s0nd3r.rustgram.core.RustIosThemeBridge { public *; }
-keep class me.s0nd3r.rustgram.core.RustThemeRequest { public *; }
-keep class me.s0nd3r.rustgram.plugins.** { public *; }
-keep class me.s0nd3r.rustgram.icons.** { public *; }
-keep class me.s0nd3r.rustgram.cosmetics.RustBannerParticlesView { public *; }
-keep class me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager { public static *** prepareAccount(int); }

# Synthetic profile gestures. For the instrumented build only, in addition to probe.pro and stress.pro.
-keepclassmembers class org.telegram.ui.SettingsActivity {
    private *** avatarTouchView;
    private *** cameraButton;
    public void setInfo();
}
-keepclassmembers class org.telegram.ui.ActionBar.BaseFragment { public *** getVisibleDialog(); }
-keepclassmembers class org.telegram.ui.Cells.ThemePreviewMessagesCell {
    public static final int TYPE_COSMETICS;
    public *** getCells();
}
-keepclassmembers class org.telegram.ui.Cells.ChatMessageCell { *** nameLayout; }
-keep class me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager {
    public static *** prepareAccount(int);
    public static *** getSelfCosmetics(int);
}
-keep class me.s0nd3r.rustgram.cosmetics.UserCosmetics {
    public java.lang.String getAvatarShape();
    public java.lang.String getFont();
}

# Inspect the native theme carousel and its local items on the candidate APK.
-keep class org.telegram.ui.DefaultThemesPreviewCell { *** recyclerView; *** adapter; }
-keep class org.telegram.ui.DefaultThemesPreviewCell$LocalThemeItem { public java.lang.String presetId; }
-keep class org.telegram.ui.Components.ChatThemeBottomSheet$Adapter { public *** items; }
-keep class org.telegram.ui.Components.ThemeSmallPreviewView

# Converted iOS themes are opened through the same chat and Android wallpaper code as normal files.
-keep class org.telegram.tgnet.TLRPC$TL_theme
-keepclassmembers class org.telegram.ui.ActionBar.Theme {
    public static *** key_chat_wallpaper*;
    public static *** key_chat_outBubble*;
    public static *** wallpaperLoadTask;
    public static *** fillThemeValues(...);
    public static *** createBackgroundDrawable(...);
    public static *** applyThemePreview(...);
    public static *** isCurrentThemeDark(...);
    public static *** isWallpaperMotion(...);
    public static *** isPatternWallpaper(...);
    public static *** getColor(...);
    public static *** getCachedWallpaperNonBlocking(...);
    public static *** applyPreviousTheme(...);
}
-keepclassmembers class org.telegram.ui.ActionBar.Theme$BackgroundDrawableSettings { *** wallpaper; }
-keepclassmembers class org.telegram.ui.ActionBar.Theme$ThemeInfo {
    *** pathToWallpaper;
    public boolean createBackground(java.io.File,java.lang.String);
    *** preparedColors;
    *** isMotion;
    *** slug;
    *** pattern*;
}
-keepclassmembers class org.telegram.ui.ChatActivity { *** contentView; }
-keepclassmembers class org.telegram.ui.Components.SizeNotifierFrameLayout { *** getBackgroundImage(); }
-keep class org.telegram.utils.wallpaper.drawable.MotionBackgroundDrawable { public *; }
-keepclassmembers class org.telegram.tgnet.ConnectionsManager {
    *** requestCallbacks;
    private static native long[] native_getTransportStats(int,int);
    public int sendRequest(org.telegram.tgnet.TLObject,org.telegram.tgnet.RequestDelegate,int);
    public void cancelRequest(int,boolean,java.lang.Runnable);
}
-keep class org.telegram.tgnet.TLObject
-keep interface org.telegram.tgnet.RequestDelegate { *; }
-keep class org.telegram.tgnet.TLRPC$TL_help_getConfig { public <init>(); }
-keep class uz.unnarsx.cherrygram.profile.CGProfileGiftsView$GiftItem { *** drawAlpha; *** bounds; }

# Compare production palette roles after mapping them into Android theme keys.
-keep class me.s0nd3r.rustgram.design.StylePalettes { public static *** forStyle(...); }
-keep class me.s0nd3r.rustgram.design.StylePalettes$Preset { public *** id; public *** colors(...); }
-keep class me.s0nd3r.rustgram.design.StylePalettes$Roles { public <fields>; }
-keepclassmembers class me.s0nd3r.rustgram.design.InterfaceStyle { *** INSTANCE; *** mapPalette(...); }
-keep class me.s0nd3r.rustgram.design.ThemeHairline { public static *** between(...); public static *** selectionMark(...); }
-keepclassmembers class me.s0nd3r.rustgram.core.RustThemeController { *** INSTANCE; *** mapRustPalette(...); *** getAvailablePresets(...); }
-keep class me.s0nd3r.rustgram.core.RustThemePreset { public *** getId(); public *** getDark(); }
-keepclassmembers class org.telegram.ui.ActionBar.Theme { public static *** key_chat_inBubble*; public static *** key_chat_messageText*; public static *** key_chat_messageLink*; public static *** key_windowBackgroundWhite; public static *** key_windowBackgroundWhiteBlackText; public static *** key_windowBackgroundGray; public static *** key_chats_unreadCounter*; }


# Offline AVC/AAC upload and profile photo resume. Test builds only.
-keep class org.telegram.messenger.Utilities { static *** stageQueue; }
-keep class org.telegram.messenger.DispatchQueue2 { public boolean postRunnable(java.lang.Runnable); }
-keep class org.telegram.messenger.FileLoader {
    static *** fileLoaderQueue;
    *** uploadOperationPaths;
    *** loadOperationPaths;
    public *** takeRoundVideoUpload(java.lang.String,long);
    public void cancelFileUpload(java.lang.String,boolean);
    public void loadFile(org.telegram.messenger.ImageLocation,java.lang.Object,java.lang.String,int,int);
    public void cancel(org.telegram.messenger.FileLoadOperation);
    public boolean isLoadingFile(java.lang.String);
}
-keep class org.telegram.messenger.FileUploadOperation {
    *** state;
    *** estimatedSize;
    *** requestTokens;
    *** uploadChunkSize;
    *** uploadedBytesCount;
    *** totalFileSize;
    *** stream;
    *** inFlight;
}
-keep class org.telegram.messenger.FileLoadOperation {
    *** state;
    *** requestInfos;
    *** location;
    *** cacheFileTemp;
    *** cacheFileFinal;
    *** cacheFileFinalReady;
    *** downloadedBytes;
}
-keep class org.telegram.messenger.FileLoadOperation$RequestInfo {
    *** requestToken;
    *** offset;
    *** chunkSize;
    *** sentDatacenterId;
}
-keep class org.telegram.messenger.ImageLocation { <init>(); *** location; *** photoPeer; *** photoPeerType; *** photoId; *** dc_id; *** currentSize; }
-keep class org.telegram.tgnet.TLRPC$TL_fileLocationToBeDeprecated { <init>(); }
-keep class org.telegram.tgnet.TLRPC$FileLocation { *** volume_id; *** local_id; }
-keep class org.telegram.tgnet.TLRPC$TL_inputPeerSelf { <init>(); }
-keep class org.telegram.tgnet.TLRPC$TL_inputPeerPhotoFileLocation
-keep class org.telegram.tgnet.TLRPC$InputFile { *** parts; *** id; *** name; }
-keep class org.telegram.tgnet.ConnectionsManager {
    public static void onRequestComplete(int,int,long,int,java.lang.String,int,long,long,int);
    public static native void native_cancelRequest(int,int,boolean);
}
-keep class org.telegram.tgnet.NativeByteBuffer {
    <init>(int);
    *** address;
    public void writeInt32(int);
    public void writeByteArray(byte[],int,int);
    public void position(int);
    public void reuse();
}
-keep class org.telegram.ui.Components.TelegramRoundVideoUpload {
    <init>(int,boolean);
    void onOutputStarted(...);
    void onBytesAvailable(...);
    void onOutputCompleted(...);
    void onOutputError(...);
    *** getUploadInfo(...);
    void release(boolean);
}
-keep class org.telegram.ui.Components.TelegramRoundVideoUpload$UploadInfo {
    *** file;
    *** size;
    *** inputFile;
}
-keep class org.telegram.utils.recorder.round.RoundVideoDiagnostics { <init>(); }
-keep class org.telegram.utils.recorder.round.RoundVideoMp4Writer {
    <init>(...);
    void finish();
    void closeForReplacement();
    long getDurationMs();
}
-keep interface org.telegram.utils.recorder.round.RoundVideoMp4Writer$Listener { *; }
-keep class org.telegram.utils.recorder.round.RoundVideoCodecRecorder {
    <init>(...);
    *** videoCodec;
    *** audioCodec;
    void resetStats();
    boolean drainVideoOutput(...);
    boolean drainAudioOutput(...);
}
-keep interface org.telegram.utils.recorder.round.RoundVideoCodecRecorder$ErrorListener { *; }

# Opt-in iOS language JNI/cache/dialog runtime fixture. Disposable offline CI APKs only.
-keep class me.s0nd3r.rustgram.core.RustIosLangBridge { *; }
-keep class me.s0nd3r.rustgram.core.RustIosLangBridge$Prepared { *; }
-keep class me.s0nd3r.rustgram.core.RustIosLangBridge$Request { *; }
-keep interface me.s0nd3r.rustgram.core.RustIosLangBridge$Callback { *; }
-keep class org.telegram.messenger.LocaleController$LocaleInfo { *; }
-keep class org.telegram.messenger.LocaleController {
    private java.lang.String languageOverride;
    public java.util.HashMap languagesDict;
    public static *** getInstance();
    public *** getCurrentLocaleInfo();
    public static java.lang.String getString(java.lang.String);
    public static java.lang.String formatPluralString(java.lang.String,int,java.lang.Object[]);
    public int applyLanguage(org.telegram.messenger.LocaleController$LocaleInfo,boolean,boolean,int);
    public boolean deleteLanguage(org.telegram.messenger.LocaleController$LocaleInfo,int);
    private static java.util.HashMap getConvertedIosFileStrings(java.io.File);
}
-keepclassmembers class org.telegram.messenger.MessagesController { public static android.content.SharedPreferences getGlobalMainSettings(); }
-keep class org.telegram.utils.localization.Localization { public java.lang.String getByResName(java.lang.String); }
-keep class org.telegram.utils.localization.Localization$Builder { *; }
-keep class org.telegram.localization.LocalizationUtils { *; }
-keep class org.telegram.ui.Components.AlertsCreator {
    public static *** createLanguageAlert(org.telegram.ui.LaunchActivity,org.telegram.tgnet.TLRPC$TL_langPackLanguage,boolean,java.lang.Runnable);
}
-keep class org.telegram.ui.ActionBar.AlertDialog { public *** getButton(int); }
-keep class org.telegram.ui.ActionBar.AlertDialog$Builder { public *** show(); }
-keep class org.telegram.ui.Components.AnimatedTextView { public java.lang.CharSequence getText(); }

# Public iOS theme fixture import and native preview, only in disposable CI APKs.
-keepclassmembers class me.s0nd3r.rustgram.core.RustIosThemeBridge { private static *** localPreview; }
-keep class org.telegram.ui.ThemePreviewActivity {
    private *** applyingTheme;
    private *** viewPager;
    private *** listView;
    private *** listView2;
    private *** backgroundImages;
    private *** messagesAdapter;
}
-keepclassmembers class org.telegram.ui.ThemePreviewActivity$MessagesAdapter { private boolean showSecretMessages; }
-keep class org.telegram.ui.ThemePreviewActivity$BackgroundView { public android.graphics.drawable.Drawable getBackground(); }
-keep class org.telegram.ui.ActionBar.MessageDrawable {
    public void setTop(int,int,int,boolean,boolean);
    public android.graphics.Shader getGradientShader();
}
-keep class org.telegram.ui.Cells.ChatMessageCell {
    *** currentBackgroundDrawable;
    public *** getMessageObject();
}
-keep class org.telegram.messenger.MessageObject { public boolean isOutOwner(); }
-keep class org.telegram.ui.Cells.DialogCell
-keep interface org.telegram.ui.ActionBar.INavigationLayout { public boolean isTransitionAnimationInProgress(); }
-keep class androidx.viewpager.widget.ViewPager { public void setCurrentItem(int,boolean); }
-keepclassmembers class org.telegram.ui.ActionBar.Theme {
    public static *** getPreviousTheme();
    public static void applyTheme(org.telegram.ui.ActionBar.Theme$ThemeInfo,boolean,boolean);
    public static int key_actionBarDefault;
    public static int key_windowBackgroundWhite;
    public static int key_chat_inBubble;
    public static int key_chat_inBubbleGradient1;
    public static int key_chat_inBubbleGradient2;
    public static int key_chat_inBubbleGradient3;
    public static int key_chat_inBubbleGradientAnimated;
    public static int key_chat_outBubble;
    public static int key_chat_outBubbleGradient1;
    public static int key_chat_outBubbleGradient2;
    public static int key_chat_outBubbleGradient3;
    public static int key_chat_outBubbleGradientAnimated;
    public static int key_actionBarDefaultTitle;
    public static int key_chat_inTimeText;
    public static int key_chat_messageInputBackground;
    public static int key_chat_messageLinkIn;
    public static int key_chat_messageLinkOut;
    public static int key_chat_messagePanelBackground;
    public static int key_chat_messagePanelText;
    public static int key_chat_messageTextIn;
    public static int key_chat_messageTextOut;
    public static int key_chat_outSentCheck;
    public static int key_chat_outTimeText;
    public static int key_chat_serviceBackground;
    public static int key_chat_serviceText;
    public static int key_chat_wallpaper;
    public static int key_chat_wallpaper_gradient_to1;
    public static int key_chat_wallpaper_gradient_to2;
    public static int key_chat_wallpaper_gradient_to3;
    public static int key_chats_itemBackground;
    public static int key_chats_listBackground;
    public static int key_chats_message;
    public static int key_chats_name;
    public static int key_chats_separator;
    public static int key_chats_tabBadgeText;
    public static int key_chats_tabUnreadActiveBackground;
    public static int key_glass_tabSelected;
    public static int key_windowBackgroundGray;
    public static int key_windowBackgroundWhiteBlueText;
}
-keepclassmembers class org.telegram.ui.ActionBar.Theme$ThemeInfo {
    public boolean isDark();
    public *** info;
}
-keep class org.telegram.tgnet.TLRPC$TL_langPackLanguage { *; }
-keep class org.telegram.tgnet.TLRPC$LangPackString { *; }
-keep class org.telegram.tgnet.TLRPC$TL_langPackString { *; }
-keep class org.telegram.tgnet.TLRPC$TL_langPackStringPluralized { *; }
