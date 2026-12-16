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

import static org.telegram.messenger.LocaleController.getString;

import static uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.applyProSpan;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.SimpleActionBarMenu;
import org.telegram.ui.ActionBar.SimpleActionBarMenuItem;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Cells.SettingsSearchCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.ProfileActivity;
import org.telegram.ui.SettingsActivity;

import java.util.ArrayList;

import kotlin.Pair;
import uz.unnarsx.cherrygram.chats.CGChatMenuInjector;
import uz.unnarsx.cherrygram.core.configs.CherrygramFirebaseConfig;
import uz.unnarsx.cherrygram.core.firebase.crashlytics.Crashlytics;
import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.AppRestartHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.core.configs.backup.BackupHelper;
import uz.unnarsx.cherrygram.preferences.helpers.CGSettingsSearch;
import uz.unnarsx.cherrygram.preferences.helpers.TelegramSettingsHelper;

public class CGPreferencesEntry extends BaseCGPreferencesEntry {

    private final int generalRow = 1;
    private final int appearanceRow = 2;
    private final int chatsRow = 3;
    private final int cameraRow = 4;
    private final int experimentalRow = 5;
    private final int privacyRow = 6;
    private final int aboutRow = 7;

    private final int supportRow = 8;
    private final int proxyRow = 9;

    private final int alternativeSupportRow = 10;
    private final int rustEngineRow = 11;
    private final int pluginsRow = 12;
    private final int bannerActivityRow = 13;
    private final int controlCenterRow = 14;
    private final int diagnosticsRow = 15;
    private final int botStudioRow = 16;
    private final int chatEffectsRow = 17;

    private static final int MENU_EXPORT = 1;
    private static final int MENU_IMPORT = 2;
    private static final int MENU_RESET = 3;
    private static final int MENU_COPY_REPORT = 4;
    private static final int MENU_RESTART = 5;

    private CGSettingsSearch search;
    private boolean searchActive;

    @Override
    protected CharSequence getTitle() {
        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("main_preferences_screen");
        return getString(R.string.CGP_AdvancedSettings);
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

        items.add(UItem.asHeader(getString(R.string.Settings)));
        items.add(
                category(controlCenterRow, R.drawable.settings_customize_filled_solar, getString(R.string.RG_ControlCenter_Title), IconBackgroundColors.BLUE)
                .slug("rg_control_center")
        );
        items.add(
                category(diagnosticsRow, R.drawable.bug_solar, getString(R.string.RG_Diagnostics_Title), IconBackgroundColors.GRAY)
                .slug("rg_diagnostics")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_SettingsGroup_UI)));
        items.add(
                category(appearanceRow, R.drawable.settings_palette_filled_solar, getString(R.string.AP_Header_Appearance), IconBackgroundColors.PURPLE)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Appearance)
        );
        items.add(
                category(bannerActivityRow, R.drawable.msg_openprofile, getString(R.string.RG_BannerAndActivity), IconBackgroundColors.CYAN)
                .slug("rg_banner_and_activity")
        );
        items.add(
                category(chatsRow, R.drawable.settings_chats_filled_solar, getString(R.string.FilterChats), IconBackgroundColors.GREEN)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Chats)
        );
        items.add(
                category(cameraRow, R.drawable.settings_camera_filled_solar, getString(R.string.CP_Category_Camera), IconBackgroundColors.RED)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Camera)
        );
        items.add(category(chatEffectsRow, R.drawable.msg_premium_liststar, getString(R.string.RG_ChatEffects), IconBackgroundColors.PURPLE));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_SettingsGroup_Behavior)));
        items.add(
                category(generalRow, R.drawable.settings_filled_solar, getString(R.string.AP_Header_General), IconBackgroundColors.BLUE)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_General)
        );
        items.add(
                category(privacyRow, R.drawable.settings_privacy_solar_filled, getString(R.string.SettingsPrivacySecurity), IconBackgroundColors.GRAY)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Privacy)
        );
        items.add(
                category(experimentalRow, R.drawable.settings_tube_filled_solar, getString(R.string.EP_Category_Experimental), IconBackgroundColors.ORANGE)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Experimental)
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_SettingsGroup_Engine)));
        items.add(
                category(rustEngineRow, R.drawable.settings_filled_solar, getString(R.string.RG_Engine_Title), IconBackgroundColors.ORANGE_DEEP)
        );
        items.add(
                category(pluginsRow, R.drawable.settings_customize_filled_solar, getString(R.string.RG_Plugins_Title), IconBackgroundColors.PURPLE)
        );
        items.add(
                category(botStudioRow, R.drawable.msg_bot, getString(R.string.RG_BotStudio_Title), IconBackgroundColors.CYAN)
                .slug("rg_bot_studio")
        );
        items.add(UItem.asShadow(null));

        items.add(
                category(aboutRow, R.drawable.settings_info_filled_solar, getString(R.string.CGP_Header_About), IconBackgroundColors.BLUE_DEEP)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_About)
        );
        if (CherrygramFirebaseConfig.INSTANCE.getShowProxyInSettings() && CGChatMenuInjector.INSTANCE.showProxyButton()) {
            items.add(UItem.asShadow(null));
            items.add(
                    category(proxyRow, R.drawable.settings_language, getString(R.string.Proxy), IconBackgroundColors.GREEN)
            );
        }
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.instanceOf(SettingsSearchCell.Factory.class)) {
            if (item.object instanceof ProfileActivity.SearchAdapter.SearchResult result) {
                result.openRunnable.run();
            }
            return;
        }

        if (item.id == chatEffectsRow) {
            presentFragment(new RustChatEffectsEntry());
        } else if (item.id == generalRow) {

            CherrygramPreferencesNavigator.INSTANCE.createGeneral(this);
        } else if (item.id == appearanceRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAppearance(this);
        } else if (item.id == chatsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createChats(this);
        } else if (item.id == cameraRow) {
            CherrygramPreferencesNavigator.INSTANCE.createCamera(this);
        } else if (item.id == experimentalRow) {
            CherrygramPreferencesNavigator.INSTANCE.createExperimental(this);
        } else if (item.id == privacyRow) {
            CherrygramPreferencesNavigator.INSTANCE.createPrivacy(this);
        } else if (item.id == aboutRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAbout(this);
        } else if (item.id == rustEngineRow) {
            CherrygramPreferencesNavigator.INSTANCE.createRustEngine(this);
        } else if (item.id == bannerActivityRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBannerAndActivity(this);
        } else if (item.id == controlCenterRow) {
            CherrygramPreferencesNavigator.INSTANCE.createControlCenter(this);
        } else if (item.id == diagnosticsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createDiagnostics(this);
        } else if (item.id == pluginsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createPlugins(this);
        } else if (item.id == botStudioRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBotStudio(this);
        } else if (item.id == supportRow) {
            CherrygramPreferencesNavigator.INSTANCE.createDonate(this);
        } else if (item.id == proxyRow) {
            Browser.openUrl(getContext(), CherrygramFirebaseConfig.INSTANCE.getProxyURL());
        } else if (item.id == alternativeSupportRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAlternativeSupport(this);
        }
    }

    private static UItem category(int id, int icon, CharSequence title, IconBackgroundColors color) {
        return SettingsActivity.SettingCell.Factory.of(id, color.top, color.bottom, icon, title);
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
