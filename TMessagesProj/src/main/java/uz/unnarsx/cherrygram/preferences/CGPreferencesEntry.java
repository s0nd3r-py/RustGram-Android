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

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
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
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LauncherIconController;
import org.telegram.ui.ProfileActivity;

import java.util.ArrayList;

import me.s0nd3r.rustgram.core.RustCustomIconManager;
import uz.unnarsx.cherrygram.core.configs.backup.BackupHelper;
import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.firebase.crashlytics.Crashlytics;
import uz.unnarsx.cherrygram.core.helpers.AppRestartHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;
import uz.unnarsx.cherrygram.preferences.helpers.CGSettingsSearch;

public class CGPreferencesEntry extends BaseCGPreferencesEntry {

    private final int headerRow = 0;
    private final int generalRow = 1;
    private final int appearanceRow = 2;
    private final int chatsRow = 3;
    private final int pluginsRow = 4;
    private final int otherRow = 5;
    private final int sourceCodeRow = 6;
    private final int aboutRow = 7;

    private static final int MENU_EXPORT = 1;
    private static final int MENU_IMPORT = 2;
    private static final int MENU_RESET = 3;
    private static final int MENU_COPY_REPORT = 4;
    private static final int MENU_RESTART = 5;

    private CGSettingsSearch search;
    private boolean searchActive;
    private LinearLayout headerCardView;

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
        headerCardView = buildHeaderCard(context);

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

    private LinearLayout buildHeaderCard(Context context) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(18), dp(20), dp(18));

        ImageView iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap customBmp = RustCustomIconManager.isCustomIconActive() ? RustCustomIconManager.loadBitmap(256) : null;
        if (customBmp != null) {
            iconView.setImageBitmap(customBmp);
            iconView.setClipToOutline(true);
            iconView.setBackground(Theme.createRoundRectDrawable(dp(18), 0));
        } else {
            iconView.setImageDrawable(new LauncherIconDrawable(context, LauncherIconController.getCurrentIcon(), dp(72)));
        }
        box.addView(iconView, LayoutHelper.createLinear(72, 72, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 10));

        TextView titleTv = new TextView(context);
        titleTv.setText("RustGram");
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        box.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 2));

        TextView subTv = new TextView(context);
        subTv.setText("v" + BuildVars.BUILD_VERSION_STRING);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        subTv.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
        box.addView(subTv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        return box;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (searchActive) {
            search.fillItems(items);
            return;
        }

        if (headerCardView != null) {
            items.add(UItem.asCustomShadow(headerRow, headerCardView));
        }

        items.add(UItem.asHeader(getString(R.string.RG_Categories)));
        items.add(UItem.asButton(generalRow, R.drawable.msg_media, getString(R.string.AP_Header_General))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_General));
        items.add(UItem.asButton(appearanceRow, R.drawable.msg_theme, getString(R.string.AP_Header_Appearance))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Appearance));
        items.add(UItem.asButton(chatsRow, R.drawable.msg_discussion, getString(R.string.FilterChats))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Chats));
        items.add(UItem.asButton(pluginsRow, R.drawable.msg_settings, getString(R.string.RG_Plugins_Title)));
        items.add(UItem.asButton(otherRow, R.drawable.msg_fave, getString(R.string.LocalOther)));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Links)));
        items.add(UItem.asButton(aboutRow, R.drawable.msg_info, getString(R.string.CGP_Header_About))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_About));
        items.add(UItem.asButton(sourceCodeRow, R.drawable.msg_link, getString(R.string.RG_SourceCode), "GitHub"));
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

        if (item.id == generalRow) {
            CherrygramPreferencesNavigator.INSTANCE.createGeneral(this);
        } else if (item.id == appearanceRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAppearance(this);
        } else if (item.id == chatsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createChats(this);
        } else if (item.id == pluginsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createPlugins(this);
        } else if (item.id == otherRow) {
            presentFragment(new RustOtherSettingsEntry());
        } else if (item.id == aboutRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAbout(this);
        } else if (item.id == sourceCodeRow) {
            Browser.openUrl(getContext(), "https://github.com/s0nd3r-py/RustGram-Android");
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
