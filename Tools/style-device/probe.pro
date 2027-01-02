
# Appended only in the manual disposable-key build. No probe bytecode in the app.
-keep class me.s0nd3r.rustgram.core.RustThemeController {
    public static void applyUiStyle(...);
    public static void showUiStyleDialog(...);
    public static void applyColorScheme(java.lang.String,org.telegram.ui.ActionBar.BaseFragment,android.view.View,boolean);
    public static java.lang.String selectedPickerId();
}
-keep class me.s0nd3r.rustgram.core.RustThemePickerActivity { <init>(); }
-keep class org.telegram.ui.LaunchActivity {
    *** getLastFragment();
    *** getActionBarLayout();
    boolean presentFragment(...);
    private me.s0nd3r.rustgram.ui.RustInAppNotificationOverlay inAppNotificationOverlay;
}
-keep class androidx.dynamicanimation.animation.DynamicAnimation { public boolean isRunning(); }
-keep class me.s0nd3r.rustgram.ui.RustInAppNotificationOverlay {
    private android.widget.LinearLayout bannerContainer;
    private androidx.dynamicanimation.animation.SpringAnimation springY;
    private void hideAnimated(float, float);
    public void showNotification(...);
    public void hideImmediate();
}
-keep class org.telegram.ui.ActionBar.BaseFragment { boolean finishFragment(boolean); *** getFragmentView(); }
-keep interface org.telegram.ui.ActionBar.INavigationLayout { public boolean isTransitionAnimationInProgress(); }
-keep interface org.telegram.ui.ActionBar.Theme$ResourcesProvider
-keep class org.telegram.ui.ActionBar.Theme$ThemeInfo
-keep class org.telegram.ui.ActionBar.Theme { public static void createChatResources(android.content.Context, boolean);
    public static *** getActiveTheme();
    public static *** getCurrentTheme();
    public static *** getCurrentNightTheme();
    public static *** getTheme(java.lang.String);
    public static void applyTheme(org.telegram.ui.ActionBar.Theme$ThemeInfo,boolean,boolean);
    public static boolean isCurrentThemeDark();
    public static int selectedAutoNightType;
    public static int getCurrentColor(int);
    public static int getColor(int);
    public static int key_windowBackgroundWhite;
    public static int key_actionBarDefault;
    public static int key_dialogBackground;
    public static int key_chat_messagePanelBackground;
    public static int key_windowBackgroundWhiteBlueText;
    public static int key_chat_outBubble;
}
-keep class org.telegram.ui.ActionBar.AlertDialog$Builder { <init>(android.content.Context); *** setTitle(java.lang.CharSequence); *** setItems(java.lang.CharSequence[],android.content.DialogInterface$OnClickListener); *** create(); }
-keep class org.telegram.ui.ActionBar.BottomSheet$Builder { <init>(android.content.Context,boolean); *** setTitle(java.lang.CharSequence); *** setItems(java.lang.CharSequence[],android.content.DialogInterface$OnClickListener); *** create(); }
-keep class org.telegram.ui.SettingsActivity { <init>(); private *** titleView; private *** subtitleView; private *** avatarView; private *** listView; private void onClick(org.telegram.ui.Components.UItem,android.view.View,int,float,float); }
-keep class org.telegram.ui.Components.UniversalRecyclerView { public *** adapter; }
-keep class org.telegram.ui.Components.UniversalAdapter { public *** findItem(int); public *** getItem(int); public int getItemCount(); }
-keepclassmembers class androidx.recyclerview.widget.RecyclerView { public void scrollToPosition(int); public *** findViewHolderForAdapterPosition(int); }
-keepclassmembers class androidx.recyclerview.widget.RecyclerView$ViewHolder { public *** itemView; }
-keepclassmembers class uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry {
    *** listView;
    void onClick(org.telegram.ui.Components.UItem,android.view.View,int,float,float);
}
-keepclassmembers class * extends uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry {
    void onClick(org.telegram.ui.Components.UItem,android.view.View,int,float,float);
}
-keepclassmembers class org.telegram.ui.Components.UItem { public boolean checked; }
-keepnames class me.s0nd3r.rustgram.design.PreferenceRow
-keepnames class uz.unnarsx.cherrygram.preferences.GeneralPreferencesEntry
-keepnames class uz.unnarsx.cherrygram.preferences.PrivacyPreferencesEntry
-keepnames class uz.unnarsx.cherrygram.preferences.PluginsPreferencesEntry
-keep class uz.unnarsx.cherrygram.preferences.RustPluginSettingsActivity {
    private org.telegram.ui.Components.ItemOptions selectorMenu;
}
-keep class org.telegram.ui.Components.ItemOptions {
    public boolean isShown();
    public android.view.ViewGroup getLayout();
    public void dismiss();
}
-keepnames class uz.unnarsx.cherrygram.preferences.RustEnginePreferencesEntry
-keepnames class uz.unnarsx.cherrygram.preferences.RustOtherSettingsEntry
-keepnames class uz.unnarsx.cherrygram.preferences.AboutPreferencesEntry
-keepnames class me.s0nd3r.rustgram.cosmetics.ProfileCustomizationActivity
-keepnames class me.s0nd3r.rustgram.botstudio.ui.BotStudioListActivity

-keep class org.telegram.ui.Components.UItem
-keep class org.telegram.ui.Components.RecyclerListView { public boolean isFastScrollAnimationRunning(); }
-keep class org.telegram.utils.glass.GlassEngine { public static *** getCurrentGlassSettings(); }
-keep class org.telegram.utils.glass.GlassSettings { public final boolean isBlurEnabled; public final boolean isLiquidGlassEnabled; }
-keepclassmembers class org.telegram.ui.ChatActivity { private *** interactionAnchorPopupWindow; public *** chatAdapter; }
-keepclassmembers class org.telegram.ui.ChatActivity { private int startLoadFromMessageId; private int startLoadFromMessageIdSaved; private boolean loadingFromOldPosition; private boolean firstLoading; private java.util.ArrayList waitingForLoad; }
-keepclassmembers class org.telegram.messenger.MessagesController { public static android.content.SharedPreferences getNotificationsSettings(int); }
-keep class org.telegram.messenger.NotificationsController { public static java.lang.String getSharedPrefKey(long,long); }
-keepclassmembers class org.telegram.ui.ChatActivity { public void scrollToLastMessage(boolean,boolean); }
-keepclassmembers class org.telegram.messenger.MessageObject { public boolean forceUpdate; public org.telegram.tgnet.TLRPC$Message messageOwner; }
-keep class org.telegram.ui.ChatActivity$ChatActivityAdapter { public void notifyDataSetChanged(); }
-keep class org.telegram.ui.ThemeActivity { <init>(int); private int currentType; }
-keep class org.telegram.ui.PrivacySettingsActivity { <init>(); }
-keep class org.telegram.ui.NotificationsSettingsActivity { <init>(); }
-keep class org.telegram.ui.DataSettingsActivity { <init>(); }
-keep class org.telegram.ui.FiltersSetupActivity { <init>(); }
-keep class org.telegram.ui.SessionsActivity { <init>(int); private int currentType; }
-keep class org.telegram.ui.LiteModeSettingsActivity { <init>(); }
-keep class org.telegram.ui.LanguageSelectActivity { <init>(); }
-keep class org.telegram.messenger.UserConfig { public static int selectedAccount; public static *** getInstance(int); public boolean isClientActivated(); public boolean isPremium(); public *** getCurrentUser(); private *** currentUser; public long clientUserId; }
-keep class org.telegram.ui.Components.AvatarDrawable { <init>(org.telegram.tgnet.TLRPC$User); }
-keep class org.telegram.ui.Components.BackupImageView { *** getImageReceiver(); void setImageDrawable(android.graphics.drawable.Drawable); }
-keep class org.telegram.messenger.ImageReceiver { *** getStaticThumb(); }
-keep class org.telegram.ui.Components.glass.GlassTabView { *** getBackupImageView(); }
-keepclassmembers class org.telegram.ui.MainTabsActivity { public *** tabs; }
-keep class org.telegram.ui.ContactsActivity { <init>(android.os.Bundle); void setInitialSearchString(...); }
-keep class org.telegram.ui.ProfileActivity { <init>(android.os.Bundle); private *** peerColor; private *** topView; private *** rustBannerBitmap; private boolean rustBannerVisible; private *** extraHeight; private *** searchTransitionOffset; private *** mediaHeaderAnimationProgress; private *** cgMusicDim; private *** onlineTextView; private *** headerBlurFactor; private void refreshRustBannerForegroundColors(); private void updateProfileData(boolean); }
-keep class org.telegram.ui.ActionBar.SimpleTextView { public android.text.TextPaint getPaint(); public java.lang.CharSequence getText(); }
-keepclassmembers class org.telegram.ui.ProfileActivity$TopView { private int currentColor; }
-keepclassmembers class org.telegram.ui.ProfileActivity { private *** listView; public *** sharedMediaLayout; private int sharedMediaRow; private int pagesOverscanTop; private boolean mediaHeaderVisible; private *** headerAnimatorSet; private java.lang.CharSequence mediaCounterText; }
-keepclassmembers class org.telegram.ui.ProfileActivity$TopView { private void drawForCapture(android.graphics.Canvas); }
-keep class androidx.recyclerview.widget.RecyclerView { public *** findViewHolderForAdapterPosition(int); }
-keep class androidx.recyclerview.widget.RecyclerView$ViewHolder { public final android.view.View itemView; }
-keep class org.telegram.ui.Components.SharedMediaLayout { public *** scrollSlidingTextTabStrip; }
-keepclassmembers class org.telegram.ui.ActionBar.BaseFragment { protected *** actionBar; }
-keep class org.telegram.ui.ActionBar.ActionBar { public static int getCurrentActionBarHeight(); public boolean getOccupyStatusBar(); public boolean isSearchFieldVisible(); }
-keep class org.telegram.messenger.AndroidUtilities { public static int statusBarHeight; }
-keep class uz.unnarsx.cherrygram.preferences.AppearancePreferencesEntry { <init>(); }
-keep class uz.unnarsx.cherrygram.preferences.MessagesAndProfilesPreferencesEntry { <init>(); }
-keep class uz.unnarsx.cherrygram.preferences.tabs.MainTabsPreferencesEntry { <init>(); }
-keep class org.telegram.ui.DialogsActivity
-keep class org.telegram.ui.MainTabsActivity { <init>(); *** prepareDialogsActivity(android.os.Bundle); private boolean miuixCapturing; private *** styleNavigation; private *** iBlur3SourceTabFrosted; }
-keepclassmembers class org.telegram.utils.glass.source.GlassSourceRenderNode { public boolean isRecordingCanvas(android.graphics.Canvas); }
-keep class org.telegram.ui.ViewPagerActivity { protected *** viewPager; }
-keep class me.s0nd3r.rustgram.design.StyleNavigation { public *** getView(); }
-keep class org.telegram.ui.ChatActivity { <init>(android.os.Bundle); public *** getHeaderItem(); public *** getAvatarContainer(); private void openAttachMenu(); public *** chatAttachAlert; public *** getChatListView(); public boolean createMenu(android.view.View,boolean,boolean,float,float,boolean); private *** selectedObject; public *** scrimPopupWindow; public *** messagesDict; public *** messages; private boolean sponsoredMessagesAdded; public void onPageDownClicked(boolean); }
-keep class org.telegram.ui.Components.ChatAvatarContainer { public *** getAvatarImageView(); }
-keep class org.telegram.ui.ActionBar.ActionBarMenuItem { public boolean isSubMenuShowing(); public void closeSubMenu(); }
-keep class org.telegram.ui.Cells.DialogCell { <init>(...); void setDialog(...); long getDialogId(); }
-keep class org.telegram.ui.Cells.DialogCell$CustomDialog { <init>(); <fields>; }
-keep class org.telegram.ui.Cells.ThemePreviewMessagesCell { <init>(...); }
-keep class org.telegram.ui.Cells.ChatMessageCell { *** getMessageObject(); public int getBackgroundDrawableLeft(); public int getBackgroundDrawableRight(); public int getBackgroundDrawableTop(); public int getBackgroundDrawableBottom(); }
-keepclassmembers class org.telegram.ui.Cells.ChatMessageCell { public boolean drawPinnedBottom; boolean mediaBackground; boolean isRoundVideo; }
-keep class uz.unnarsx.cherrygram.preferences.cells.ChatInputPreviewView { <init>(...); }
-keep class org.telegram.ui.Components.ChatActivityEnterView { void setFieldText(...); *** getFieldText(); *** getEditField(); void onDestroy(); }
-keep class me.s0nd3r.rustgram.design.InterfaceStyle { public static int current(); public static boolean choices(android.content.Context,java.lang.String,java.util.List,java.util.List,int,boolean,java.util.function.IntConsumer); }
-keep class uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig { public static *** INSTANCE; public boolean getCenterChatTitle(); public boolean getIOSMessageInputField(); public boolean getUnreadBadgeOnBackButton(); public boolean getUnreadBadgeOnBackButton_iOS(); }
-keep class uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig { public static *** INSTANCE; public int getNavigationAnimation(); }
-keep class org.telegram.messenger.MessagesController { *** getInstance(int); boolean putUser(...); public *** getUser(java.lang.Long); public *** getUserFull(long); public *** profilePeerColors; boolean updateInterfaceWithMessages(long,java.util.ArrayList,int); private *** sponsoredMessages; public boolean isSponsoredDisabled(); public *** getSponsoredMessages(long); public static void refreshLocalPremium(); }
-keep class org.telegram.messenger.MessagesController$SponsoredMessagesInfo { <init>(org.telegram.messenger.MessagesController); public *** messages; public long loadTime; }
-keep class androidx.collection.LongSparseArray { public *** get(long); public void put(long,java.lang.Object); public void remove(long); }
-keep class org.telegram.messenger.NotificationCenter { public static *** getInstance(int); public static final int localPremiumChanged; public void postNotificationName(int,java.lang.Object[]); }
-keep class org.telegram.messenger.MessagesController$PeerColors { public static *** fromString(int,java.lang.String); }
-keep class org.telegram.messenger.SharedConfig {
    public static boolean inappCamera;
    private static int overrideDevicePerformanceClass;
    public static int PERFORMANCE_CLASS_HIGH;
    public static *** getDevicePerformanceClass();
    public static boolean canBlurChat();
}
-keep class org.telegram.messenger.LiteMode {
    public static final int FLAG_CHAT_BACKGROUND;
    public static final int FLAG_CHAT_BLUR;
    public static final int FLAG_LIQUID_GLASS;
    public static boolean isEnabled(int);
    public static boolean isBlurSupported();
    public static int getValue();
    public static int getValue(boolean);
    public static int getPowerSaverLevel();
    public static boolean isPowerSaverApplied();
    private static int value;
}
-keep class org.telegram.messenger.MessagesStorage { *** getInstance(int); void putMessages(java.util.ArrayList,boolean,boolean,boolean,int,int,long); void processPendingRead(long,int,int,int); }
-keep class org.telegram.messenger.MessageObject { <init>(int,org.telegram.tgnet.TLRPC$Message,boolean,boolean); long getDialogId(); int getId(); boolean isOutOwner(); public boolean isSponsored(); public byte[] sponsoredId; }
-keep class org.telegram.tgnet.TLRPC$Message { int id; int flags; boolean out; boolean unread; boolean media_unread; int send_state; int date; long dialog_id; *** from_id; *** peer_id; java.lang.String message; java.lang.String originalLanguage; }
-keep class org.telegram.tgnet.TLRPC$TL_message { <init>(); }
-keep class org.telegram.tgnet.TLRPC$Peer { long user_id; }
-keep class org.telegram.tgnet.TLRPC$TL_peerUser { <init>(); }
-keep class org.telegram.messenger.ContactsController { *** getInstance(int); *** contacts; *** contactsDict; *** usersSectionsDict; *** sortedUsersSectionsArray; }
-keep class org.telegram.tgnet.TLRPC$User { long id; java.lang.String first_name; java.lang.String last_name; java.lang.String phone; boolean contact; boolean premium; *** profile_color; }
-keep class org.telegram.tgnet.TLRPC$TL_peerColor { <init>(); }
-keepclassmembers class org.telegram.tgnet.TLRPC$UserFull { public boolean sponsored_enabled; }
-keepclassmembers class org.telegram.tgnet.TLRPC$PeerColor { int flags; int color; }
-keep class org.telegram.tgnet.TLRPC$TL_user { <init>(); }
-keep class org.telegram.tgnet.TLRPC$TL_contact { <init>(); long user_id; }

-keep class uz.unnarsx.cherrygram.preferences.CGPreferencesEntry { <init>(); }

-keep class uz.unnarsx.cherrygram.preferences.ChatsPreferencesEntry { <init>(); }
