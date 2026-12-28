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

import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LauncherIconController;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.misc.Constants;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;

public class AboutPreferencesEntry extends BaseCGPreferencesEntry {

    private static final int ROW_APP = 1;
    private static final int ROW_UPDATES = 2;
    private static final int ROW_GITHUB = 3;
    private static final int ROW_SUPPORT = 4;
    private static final int ROW_POLICY = 5;
    private static final int ROW_BASE = 6;
    private static final String CHERRYGRAM_SOURCE = "https://github.com/arsLan4k1390/Cherrygram";

    private LauncherIconController.LauncherIcon currentIcon;
    private LauncherIconDrawable appIcon;
    private boolean checkingUpdates;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.CGP_Header_About);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_About;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        LauncherIconController.LauncherIcon icon = LauncherIconController.getCurrentIcon();
        if (appIcon == null || currentIcon != icon) {
            currentIcon = icon;
            appIcon = new LauncherIconDrawable(getContext(), icon, dp(32));
        }
        android.graphics.Bitmap customBmp = me.s0nd3r.rustgram.core.RustCustomIconManager.isCustomIconActive()
                ? me.s0nd3r.rustgram.core.RustCustomIconManager.loadBitmap(128) : null;
        android.graphics.drawable.Drawable rowIcon = customBmp != null && !customBmp.isRecycled()
                ? new android.graphics.drawable.BitmapDrawable(getContext().getResources(), customBmp) : appIcon;
        UItem app = UItem.asButton(ROW_APP, rowIcon, CGResourcesHelper.getAppName());
        app.textValue = getVersion();
        // Keep the selected launcher icon's original colors in the native cell.
        app.onBind(view -> ((TextCell) view).getImageView().setColorFilter(null));
        items.add(app.slug("appVersion"));
        items.add(UItem.asButton(ROW_UPDATES, R.drawable.msg_retry_solar, getString(R.string.UP_CheckForUpdates))
                .setLocked(checkingUpdates)
                .setEnabled(!checkingUpdates)
                .slug("checkUpdates"));
        items.add(UItem.asShadow(SharedConfig.lastUpdateCheckTime > 0 ? getLastCheckUpdateTime() : null));

        items.add(UItem.asHeader(getString(R.string.CGP_About_Project)));
        items.add(UItem.asButton(ROW_GITHUB, R.drawable.github_cat, getString(R.string.CGP_Source), "GitHub")
                .slug("sourceCode"));
        items.add(UItem.asButton(ROW_BASE, R.drawable.github_cat, getString(R.string.RG_BasedOnCherrygram))
                .slug("basedOn"));
        items.add(UItem.asButton(ROW_SUPPORT, R.drawable.filled_star_plus, getString(R.string.DP_SupportBtn))
                .slug("support"));
        items.add(UItem.asButton(ROW_POLICY, R.drawable.msg_policy_solar, getString(R.string.PrivacyPolicy))
                .slug("privacyPolicy"));
        items.add(UItem.asShadow(null));
    }

    private static String getVersion() {
        String version = CGResourcesHelper.getCherryVersion();
        if (BuildConfig.RUSTGRAM_BUILD_NUMBER > 0) {
            version += " (#" + BuildConfig.RUSTGRAM_BUILD_NUMBER + ")";
        }
        return version;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == ROW_APP) {
            AndroidUtilities.addToClipboard(CGResourcesHelper.getAppName() + " " + getVersion());
            BulletinFactory.of(this).createCopyBulletin(getString(R.string.TextCopied)).show();
        } else if (item.id == ROW_UPDATES) {
            checkForUpdates();
        } else if (item.id == ROW_GITHUB) {
            Browser.openInTelegramBrowser(getContext(), Constants.CG_GITHUB_URL, null);
        } else if (item.id == ROW_BASE) {
            Browser.openInTelegramBrowser(getContext(), CHERRYGRAM_SOURCE, null);
        } else if (item.id == ROW_SUPPORT) {
            CherrygramPreferencesNavigator.INSTANCE.createDonate(this);
        } else if (item.id == ROW_POLICY) {
            Browser.openInTelegramBrowser(getContext(), Constants.CG_PRIVACY_URL, null);
        }
    }

    private void checkForUpdates() {
        if (checkingUpdates || !(getParentActivity() instanceof LaunchActivity activity)) return;
        checkingUpdates = true;
        updateRows(false);
        // Reuse the app updater, including its existing download/install sheet.
        activity.checkAppUpdate(true, new Browser.Progress(null, () -> AndroidUtilities.runOnUIThread(() -> {
            checkingUpdates = false;
            if (listView != null) updateRows(false);
        })));
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        String link = item.id == ROW_GITHUB ? Constants.CG_GITHUB_URL
                : item.id == ROW_BASE ? CHERRYGRAM_SOURCE
                : item.id == ROW_POLICY ? Constants.CG_PRIVACY_URL
                : item.id == ROW_UPDATES ? Constants.CG_APKS_CHANNEL_URL : null;
        if (link == null) return false;
        AndroidUtilities.addToClipboard(link);
        BulletinFactory.of(this).createCopyLinkBulletin().show();
        return true;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (listView != null) updateRows(false);
    }

    public static String getLastCheckUpdateTime() {
        return getString(R.string.UP_LastCheck) + ": " + org.telegram.messenger.LocaleController.formatDateTime(SharedConfig.lastUpdateCheckTime / 1000, true);
    }
}
