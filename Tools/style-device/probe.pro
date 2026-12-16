
# Appended only in the manual disposable-key build. No probe bytecode in the app.
-keep class me.s0nd3r.rustgram.core.RustThemeController {
    public static void applyUiStyle(...);
    public static void showUiStyleDialog(...);
    public static void applyColorScheme(java.lang.String,org.telegram.ui.ActionBar.BaseFragment,android.view.View,boolean);
    public static java.lang.String selectedPickerId();
}
-keep class me.s0nd3r.rustgram.core.RustThemePickerActivity { <init>(); }
-keep class org.telegram.ui.LaunchActivity { *** getLastFragment(); *** getActionBarLayout(); boolean presentFragment(...); }
-keep class org.telegram.ui.ActionBar.BaseFragment { boolean finishFragment(boolean); *** getFragmentView(); }
-keep interface org.telegram.ui.ActionBar.INavigationLayout
-keep interface org.telegram.ui.ActionBar.Theme$ResourcesProvider
-keep class org.telegram.ui.ActionBar.Theme$ThemeInfo
-keep class org.telegram.ui.ActionBar.Theme { public static void createChatResources(android.content.Context, boolean);
    public static *** getActiveTheme();
    public static *** getCurrentNightTheme();
    public static *** getTheme(java.lang.String);
    public static void applyTheme(org.telegram.ui.ActionBar.Theme$ThemeInfo,boolean,boolean);
    public static boolean isCurrentThemeDark();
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
-keep class org.telegram.ui.SettingsActivity { <init>(); private *** titleView; private *** subtitleView; private *** avatarView; }
-keep class org.telegram.messenger.UserConfig { public static int selectedAccount; public static *** getInstance(int); public boolean isClientActivated(); }
-keep class org.telegram.ui.Components.AvatarDrawable { <init>(org.telegram.tgnet.TLRPC$User); }
-keep class org.telegram.ui.Components.BackupImageView { *** getImageReceiver(); void setImageDrawable(android.graphics.drawable.Drawable); }
-keep class org.telegram.messenger.ImageReceiver { *** getStaticThumb(); }
-keep class org.telegram.ui.Components.glass.GlassTabView { *** getBackupImageView(); }
-keepclassmembers class org.telegram.ui.MainTabsActivity { public *** tabs; }
-keep class org.telegram.ui.ContactsActivity { <init>(android.os.Bundle); void setInitialSearchString(...); }
-keep class org.telegram.ui.ProfileActivity { <init>(android.os.Bundle); }
-keep class uz.unnarsx.cherrygram.preferences.AppearancePreferencesEntry { <init>(); }
-keep class uz.unnarsx.cherrygram.preferences.MessagesAndProfilesPreferencesEntry { <init>(); }
-keep class uz.unnarsx.cherrygram.preferences.tabs.MainTabsPreferencesEntry { <init>(); }
-keep class org.telegram.ui.DialogsActivity
-keep class org.telegram.ui.MainTabsActivity { <init>(); *** prepareDialogsActivity(android.os.Bundle); private boolean miuixCapturing; private *** styleNavigation; private *** iBlur3SourceTabFrosted; }
-keepclassmembers class org.telegram.utils.glass.source.GlassSourceRenderNode { public boolean isRecordingCanvas(android.graphics.Canvas); }
-keep class org.telegram.ui.ViewPagerActivity { protected *** viewPager; }
-keep class me.s0nd3r.rustgram.design.StyleNavigation { public *** getView(); }
-keep class org.telegram.ui.ChatActivity { <init>(android.os.Bundle); public *** getHeaderItem(); public *** getAvatarContainer(); private void openAttachMenu(); public *** chatAttachAlert; }
-keep class org.telegram.ui.Components.ChatAvatarContainer { public *** getAvatarImageView(); }
-keep class org.telegram.ui.ActionBar.ActionBarMenuItem { public boolean isSubMenuShowing(); public void closeSubMenu(); }
-keep class org.telegram.ui.Cells.DialogCell { <init>(...); void setDialog(...); long getDialogId(); }
-keep class org.telegram.ui.Cells.DialogCell$CustomDialog { <init>(); <fields>; }
-keep class org.telegram.ui.Cells.ThemePreviewMessagesCell { <init>(...); }
-keep class org.telegram.ui.Cells.ChatMessageCell { *** getMessageObject(); }
-keep class uz.unnarsx.cherrygram.preferences.cells.ChatInputPreviewView { <init>(...); }
-keep class org.telegram.ui.Components.ChatActivityEnterView { void setFieldText(...); *** getFieldText(); *** getEditField(); void onDestroy(); }
-keep class me.s0nd3r.rustgram.design.InterfaceStyle { public static int current(); public static boolean choices(android.content.Context,java.lang.String,java.util.List,java.util.List,int,boolean,java.util.function.IntConsumer); }
-keep class uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig { public static *** INSTANCE; public boolean getCenterChatTitle(); public boolean getIOSMessageInputField(); public boolean getUnreadBadgeOnBackButton(); public boolean getUnreadBadgeOnBackButton_iOS(); }
-keep class uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig { public static *** INSTANCE; public int getNavigationAnimation(); }
-keep class org.telegram.messenger.MessagesController { *** getInstance(int); boolean putUser(...); boolean updateInterfaceWithMessages(long,java.util.ArrayList,int); }
-keep class org.telegram.messenger.SharedConfig {
    public static boolean inappCamera;
    private static int overrideDevicePerformanceClass;
    public static int PERFORMANCE_CLASS_HIGH;
    public static *** getDevicePerformanceClass();
}
-keep class org.telegram.messenger.LiteMode {
    public static final int FLAG_CHAT_BLUR;
    public static int getValue();
    public static int getValue(boolean);
    public static boolean isPowerSaverApplied();
    private static int value;
}
-keep class org.telegram.messenger.MessagesStorage { *** getInstance(int); void putMessages(java.util.ArrayList,boolean,boolean,boolean,int,int,long); void processPendingRead(long,int,int,int); }
-keep class org.telegram.messenger.MessageObject { <init>(int,org.telegram.tgnet.TLRPC$Message,boolean,boolean); long getDialogId(); int getId(); boolean isOutOwner(); }
-keep class org.telegram.tgnet.TLRPC$Message { int id; int flags; boolean out; boolean unread; boolean media_unread; int send_state; int date; long dialog_id; *** from_id; *** peer_id; java.lang.String message; }
-keep class org.telegram.tgnet.TLRPC$TL_message { <init>(); }
-keep class org.telegram.tgnet.TLRPC$Peer { long user_id; }
-keep class org.telegram.tgnet.TLRPC$TL_peerUser { <init>(); }
-keep class org.telegram.messenger.ContactsController { *** getInstance(int); *** contacts; *** contactsDict; *** usersSectionsDict; *** sortedUsersSectionsArray; }
-keep class org.telegram.tgnet.TLRPC$User { long id; java.lang.String first_name; java.lang.String last_name; boolean contact; }
-keep class org.telegram.tgnet.TLRPC$TL_user { <init>(); }
-keep class org.telegram.tgnet.TLRPC$TL_contact { <init>(); long user_id; }
