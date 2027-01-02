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
import uz.unnarsx.cherrygram.core.configs.backup.BackupHelper;
import uz.unnarsx.cherrygram.core.firebase.crashlytics.Crashlytics;
import uz.unnarsx.cherrygram.core.helpers.AppRestartHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.helpers.CGSettingsSearch;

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
    private final int botStudioRow = 11;

    private static final int MENU_EXPORT = 1;
    private static final int MENU_IMPORT = 2;
    private static final int MENU_RESET = 3;
    private static final int MENU_COPY_REPORT = 4;
    private static final int MENU_RESTART = 5;

    private CGSettingsSearch search;
    private String searchQuery = "";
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

        searchItem = menu.addItem(0, R.drawable.outline_header_search, getResourceProvider()).setIsSearchField(true).setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
            @Override
            public void onSearchExpand() {
                searchActive = true;
                searchQuery = "";
                updateActionBarVisible();
                updateRows(false);
            }

            @Override
            public void onSearchCollapse() {
                searchActive = false;
                searchQuery = "";
                search = null;
                updateActionBarVisible();
                updateRows(false);
            }

            @Override
            public void onTextChanged(EditText editText) {
                searchQuery = editText.getText().toString().trim();
                if (!searchQuery.isEmpty()) {
                    if (search == null) search = new CGSettingsSearch(CGPreferencesEntry.this);
                    search.search(searchQuery);
                }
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
        if (searchActive && !searchQuery.isEmpty() && search != null) {
            search.fillItems(items);
            return;
        }

        items.add(UItem.asHeader(getString(R.string.RG_Header_Main)));
        items.add(UItem.asButton(generalRow, R.drawable.msg_settings, getString(R.string.AP_Header_General))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_General));
        items.add(UItem.asButton(appearanceRow, R.drawable.msg_theme, getString(R.string.AP_Header_Appearance),
                RustThemeController.getUiStyleTitle(CherrygramAppearanceConfig.INSTANCE.getUiStyle()))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Appearance));
        items.add(UItem.asButton(chatsRow, R.drawable.msg_discussion, getString(R.string.FilterChats))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Chats));
        items.add(UItem.asButton(profileRow, R.drawable.msg_openprofile, getString(R.string.RG_CosmeticsProfile))
                .slug("rg_banner_and_activity"));
        items.add(UItem.asButton(privacyRow, R.drawable.msg_secret, getString(R.string.SettingsPrivacySecurity))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Privacy));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_Tools)));
        items.add(UItem.asButton(pluginsRow, R.drawable.menu_feature_code, getString(R.string.RG_Plugins_Title),
                getPluginsSummary()).slug("rg_plugins"));
        items.add(UItem.asButton(botStudioRow, R.drawable.msg_bot, getString(R.string.RG_BotStudio_Title))
                .slug("rg_bot_studio"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_SystemDebug)));
        items.add(UItem.asButton(engineRow, R.drawable.msg2_data, getString(R.string.RG_Engine_Title))
                .slug("rg_engine"));
        items.add(UItem.asButton(otherRow, R.drawable.msg_customize, getString(R.string.RG_Advanced_Title))
                .slug("rg_other_settings"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asButton(aboutRow, R.drawable.msg_info, getString(R.string.CGP_Header_About),
                "v" + BuildVars.BUILD_VERSION_STRING).slug(DeeplinkHelper.DeepLinksRepo.CG_About));
        items.add(UItem.asShadow(null));
    }

    private String getPluginsSummary() {
        int active = PluginHost.cachedActiveCount();
        if (active > 0) {
            return formatString("RG_Summary_ActivePlugins", R.string.RG_Summary_ActivePlugins, active);
        }
        return getString(R.string.RG_Summary_NoActivePlugins);
    }

    @Override
    public void onResume() {
        super.onResume();
        PluginHost.INSTANCE.listen(pluginListener, true);
        search = null;
        if (searchActive && !searchQuery.isEmpty()) {
            search = new CGSettingsSearch(this);
            search.search(searchQuery);
        }
        updateRows(false);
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
