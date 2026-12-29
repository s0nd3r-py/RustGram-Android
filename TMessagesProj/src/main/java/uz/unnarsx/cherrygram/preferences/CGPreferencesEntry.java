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

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.SimpleActionBarMenu;
import org.telegram.ui.ActionBar.SimpleActionBarMenuItem;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.SettingsSearchCell;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.ProfileActivity;

import java.util.ArrayList;

import me.s0nd3r.rustgram.core.RustThemeController;
import me.s0nd3r.rustgram.plugins.PluginHost;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig;
import uz.unnarsx.cherrygram.core.configs.backup.BackupHelper;
import uz.unnarsx.cherrygram.core.firebase.crashlytics.Crashlytics;
import uz.unnarsx.cherrygram.core.helpers.AppRestartHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.helpers.CGSettingsSearch;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class CGPreferencesEntry extends BaseCGPreferencesEntry {

    private final int generalRow = 1;
    private final int appearanceRow = 2;
    private final int chatsRow = 3;
    private final int privacyRow = 4;
    private final int pluginsRow = 5;
    private final int profileRow = 6;
    private final int engineRow = 7;
    private final int otherRow = 8;
    private final int aboutRow = 9;
    private final int headerRow = 10;
    private final int botStudioRow = 11;

    private View headerCardView;
    private org.telegram.ui.LauncherIconController.LauncherIcon lastHeaderIcon;
    private int lastHeaderCustomIconGen;

    private static final int MENU_EXPORT = 1;
    private static final int MENU_IMPORT = 2;
    private static final int MENU_RESET = 3;
    private static final int MENU_COPY_REPORT = 4;
    private static final int MENU_RESTART = 5;

    private CGSettingsSearch search;
    private boolean searchActive;
    private final Runnable pluginListener = () -> {
        if (listView != null && !searchActive) updateRows(false);
    };

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.CG_AppName);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Settings;
    }

    @Override
    public View createView(Context context) {
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_EXPORT) {
                    BackupHelper.INSTANCE.backupSettings(CGPreferencesEntry.this);
                } else if (id == MENU_IMPORT) {
                    BackupHelper.INSTANCE.importSettings(CGPreferencesEntry.this);
                } else if (id == MENU_RESET) {
                    BackupHelper.INSTANCE.resetSettings(CGPreferencesEntry.this);
                } else if (id == MENU_COPY_REPORT) {
                    AndroidUtilities.addToClipboard(Crashlytics.getReportMessage() + "\n\n#bug");
                    BulletinFactory.of(CGPreferencesEntry.this).createErrorBulletin(getString(R.string.CG_ReportDetailsCopied))
                            .setDuration(Bulletin.DURATION_SHORT)
                            .show();
                } else if (id == MENU_RESTART) {
                    AppRestartHelper.restartApp(getContext());
                }
            }
        });

        final SimpleActionBarMenu menu = simpleActionBar.createMenu();

        search = new CGSettingsSearch(this);
        searchItem = menu.addItem(0, R.drawable.outline_header_search, getResourceProvider()).setIsSearchField(true).setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
            @Override
            public void onSearchExpand() {
                searchActive = true;
                search.search("");
                updateActionBarVisible();
                updateRows(false);
            }

            @Override
            public void onSearchCollapse() {
                searchActive = false;
                search.search("");
                updateActionBarVisible();
                updateRows(false);
            }

            @Override
            public void onTextChanged(EditText editText) {
                search.search(editText.getText().toString());
                updateRows(true);
            }
        });
        searchItem.setSearchFieldHint(getString(R.string.Search));

        final SimpleActionBarMenuItem otherItem = menu.addItem(0, R.drawable.ic_ab_other);
        otherItem.setContentDescription(getString(R.string.AccDescrMoreOptions));
        otherItem.addSubItem(MENU_EXPORT, R.drawable.msg_shareout_solar, getString(R.string.CG_ExportSettings));
        otherItem.addSubItem(MENU_IMPORT, R.drawable.msg_photo_settings_solar, getString(R.string.CG_ImportSettings));
        otherItem.addColoredGap();
        final ActionBarMenuSubItem resetItem = otherItem.addSubItem(MENU_RESET, R.drawable.msg_reset_solar, getString(R.string.CG_ResetSettings));
        final int red = getThemedColor(Theme.key_text_RedRegular);
        resetItem.setColors(red, red);
        resetItem.setSelectorColor(Theme.multAlpha(red, .12f));
        otherItem.addSpaceGap();
        otherItem.addSubItem(MENU_COPY_REPORT, R.drawable.bug_solar, getString(R.string.CG_CopyReportDetails));
        otherItem.addColoredGap();
        otherItem.addSubItem(MENU_RESTART, R.drawable.msg_retry_solar, getString(R.string.CG_Restart));

        return super.createView(context);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (searchActive) {
            search.fillItems(items);
            return;
        }

        View header = getOrBuildHeaderCard(getContext());
        if (header != null) {
            items.add(UItem.asCustomShadow(headerRow, header));
        }

        items.add(UItem.asHeader(getString(R.string.RG_Header_Main)));
        items.add(SettingsHelper.asTextDetail(appearanceRow, R.drawable.msg_theme,
                getString(R.string.AP_Header_Appearance), getAppearanceSummary())
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Appearance));
        items.add(SettingsHelper.asTextDetail(profileRow, R.drawable.msg_openprofile,
                getString(R.string.RG_CosmeticsProfile), getString(R.string.RG_Summary_ProfileSub))
                .slug("rg_banner_and_activity"));
        items.add(SettingsHelper.asTextDetail(chatsRow, R.drawable.msg_discussion,
                getString(R.string.FilterChats), getString(R.string.RG_Summary_ChatsSub))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Chats));
        items.add(SettingsHelper.asTextDetail(privacyRow, R.drawable.msg_secret,
                getString(R.string.SettingsPrivacySecurity), getPrivacySummary())
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Privacy));
        items.add(SettingsHelper.asTextDetail(generalRow, R.drawable.msg_settings,
                getString(R.string.AP_Header_General), getString(R.string.RG_Summary_GeneralSub))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_General));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_Tools)));
        items.add(SettingsHelper.asTextDetail(pluginsRow, R.drawable.menu_feature_code,
                getString(R.string.RG_Plugins_Title), getPluginsSummary())
                .slug("rg_plugins"));
        items.add(SettingsHelper.asTextDetail(botStudioRow, R.drawable.msg_bot,
                getString(R.string.RG_BotStudio_Title), getString(R.string.RG_Summary_BotStudioSub))
                .slug("rg_bot_studio"));
        items.add(SettingsHelper.asTextDetail(engineRow, R.drawable.msg2_data,
                getString(R.string.RG_Engine_Title), getEngineSummary())
                .slug("rg_engine"));
        items.add(SettingsHelper.asTextDetail(otherRow, R.drawable.msg_customize,
                getString(R.string.RG_Advanced_Title), getString(R.string.RG_Summary_AdvancedSub))
                .slug("rg_other_settings"));
        items.add(UItem.asShadow(null));

        items.add(SettingsHelper.asTextDetail(aboutRow, R.drawable.msg_info,
                getString(R.string.CGP_Header_About), "v" + BuildVars.BUILD_VERSION_STRING)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_About));
        items.add(UItem.asShadow(null));
    }

    private String getAppearanceSummary() {
        String style = RustThemeController.getUiStyleTitle(CherrygramAppearanceConfig.INSTANCE.getUiStyle());
        String scheme = RustThemeController.getActiveSchemeName();
        if (TextUtils.isEmpty(scheme)) return style;
        return style + " · " + scheme;
    }

    private String getPrivacySummary() {
        String ghost = getString(CherrygramPrivacyConfig.INSTANCE.isGhostModeEnabled()
                ? R.string.RG_Summary_GhostOn : R.string.RG_Summary_GhostOff);
        int total = RustEnginePreferencesEntry.getVaultTotalCount(currentAccount);
        if (total > 0) {
            return ghost + " · " + formatString("RG_Summary_VaultCount", R.string.RG_Summary_VaultCount, total);
        }
        return ghost;
    }

    private String getPluginsSummary() {
        int active = PluginHost.cachedActiveCount();
        if (active > 0) {
            return formatString("RG_Summary_ActivePlugins", R.string.RG_Summary_ActivePlugins, active);
        }
        return getString(R.string.RG_Summary_NoActivePlugins);
    }

    private String getEngineSummary() {
        return getString(R.string.RG_Summary_EngineSub);
    }

    @Override
    public void onResume() {
        super.onResume();
        PluginHost.INSTANCE.listen(pluginListener, true);
        if (listView != null && !searchActive) updateRows(false);
    }

    @Override
    public void onPause() {
        PluginHost.INSTANCE.listen(pluginListener, false);
        super.onPause();
    }

    @Override
    public void onFragmentDestroy() {
        PluginHost.INSTANCE.listen(pluginListener, false);
        super.onFragmentDestroy();
    }

    private View getOrBuildHeaderCard(Context context) {
        if (context == null) return null;
        org.telegram.ui.LauncherIconController.LauncherIcon icon = org.telegram.ui.LauncherIconController.getCurrentIcon();
        android.graphics.Bitmap custom = me.s0nd3r.rustgram.core.RustCustomIconManager.isCustomIconActive()
                ? me.s0nd3r.rustgram.core.RustCustomIconManager.loadBitmap(256) : null;
        int customGen = custom != null ? custom.getGenerationId() : 0;
        if (headerCardView != null && lastHeaderIcon == icon && lastHeaderCustomIconGen == customGen) {
            return headerCardView;
        }
        lastHeaderIcon = icon;
        lastHeaderCustomIconGen = customGen;

        android.widget.LinearLayout card = new android.widget.LinearLayout(context);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        card.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(18), AndroidUtilities.dp(16), AndroidUtilities.dp(14));

        android.widget.ImageView iconView = new android.widget.ImageView(context);
        iconView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        if (custom != null) {
            iconView.setImageBitmap(custom);
        } else {
            iconView.setImageDrawable(new uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable(
                    context, icon, AndroidUtilities.dp(68)));
        }
        card.addView(iconView, org.telegram.ui.Components.LayoutHelper.createLinear(68, 68, android.view.Gravity.CENTER_HORIZONTAL, 0, 0, 0, 10));

        android.widget.TextView nameView = new android.widget.TextView(context);
        nameView.setText(uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper.getAppName());
        nameView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20);
        nameView.setTypeface(AndroidUtilities.bold());
        org.telegram.ui.ActionBar.ThemeBind.textColor(nameView, Theme.key_windowBackgroundWhiteBlackText, getResourceProvider());
        nameView.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        card.addView(nameView, org.telegram.ui.Components.LayoutHelper.createLinear(
                org.telegram.ui.Components.LayoutHelper.MATCH_PARENT, org.telegram.ui.Components.LayoutHelper.WRAP_CONTENT, 0, 0, 0, 2));

        android.widget.TextView versionView = new android.widget.TextView(context);
        versionView.setText("v" + BuildVars.BUILD_VERSION_STRING);
        versionView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13);
        org.telegram.ui.ActionBar.ThemeBind.textColor(versionView, Theme.key_windowBackgroundWhiteGrayText, getResourceProvider());
        versionView.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        card.addView(versionView, org.telegram.ui.Components.LayoutHelper.createLinear(
                org.telegram.ui.Components.LayoutHelper.MATCH_PARENT, org.telegram.ui.Components.LayoutHelper.WRAP_CONTENT));

        headerCardView = card;
        return headerCardView;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.instanceOf(SettingsSearchCell.Factory.class)) {
            if (item.object instanceof ProfileActivity.SearchAdapter.SearchResult result) {
                result.openRunnable.run();
            }
            return;
        }

        if (item.id == generalRow) {
            CherrygramPreferencesNavigator.INSTANCE.createGeneral(this);
        } else if (item.id == appearanceRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAppearance(this);
        } else if (item.id == chatsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createChats(this);
        } else if (item.id == privacyRow) {
            CherrygramPreferencesNavigator.INSTANCE.createPrivacy(this);
        } else if (item.id == pluginsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createPlugins(this);
        } else if (item.id == botStudioRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBotStudio(this);
        } else if (item.id == profileRow) {
            CherrygramPreferencesNavigator.INSTANCE.createProfileCustomization(this);
        } else if (item.id == engineRow) {
            CherrygramPreferencesNavigator.INSTANCE.createRustEngine(this);
        } else if (item.id == otherRow) {
            presentFragment(new RustOtherSettingsEntry());
        } else if (item.id == aboutRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAbout(this);
        }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        if (item.instanceOf(SettingsSearchCell.Factory.class) && item.object instanceof ProfileActivity.SearchAdapter.SearchResult result && !TextUtils.isEmpty(result.link)) {
            ItemOptions.makeOptions(this, view)
                    .setScrimViewBackground(listView.getClipBackground(view))
                    .add(R.drawable.msg_copy, getString(R.string.CopyLink), () -> {
                        AndroidUtilities.addToClipboard(result.link);
                        BulletinFactory.of(this).createCopyLinkBulletin().show();
                    })
                    .setMinWidth(190)
                    .show();
            return true;
        }
        return false;
    }
}
