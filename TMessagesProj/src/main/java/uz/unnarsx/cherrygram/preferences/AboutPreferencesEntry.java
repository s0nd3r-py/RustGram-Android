/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ScaleStateListAnimator;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LauncherIconController;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.misc.Constants;
import uz.unnarsx.cherrygram.preferences.cells.AboutHeaderView;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconTint;

public class AboutPreferencesEntry extends BaseCGPreferencesEntry {

    private static final int ROW_ENGINE = 1;
    private static final int ROW_CLOUD_SYNC = 2;
    private static final int ROW_DIAGNOSTICS = 3;
    private static final int ROW_GITHUB = 4;
    private static final int ROW_SUPPORT = 5;

    private static final int ITEM_HEADER = 10;
    private static final int ITEM_MODULES = 11;
    private static final int ITEM_PROJECT = 12;
    private static final int ITEM_FOOTER = 13;

    private AboutHeaderView headerView;
    private LinearLayout modulesGroup;
    private LinearLayout projectGroup;
    private LinearLayout footerView;
    private TextView githubFooterBtn;
    private TextView policyFooterBtn;
    private TextView supportFooterBtn;

    @Override
    public int getThemedColor(int key) {
        if (key == Theme.key_windowBackgroundGray) {
            int base = super.getThemedColor(key);
            int tint = LauncherIconTint.getColor(LauncherIconController.getCurrentIcon());
            return ColorUtils.compositeColors(ColorUtils.setAlphaComponent(tint, 20), base);
        }
        return super.getThemedColor(key);
    }

    @Override
    protected CharSequence getTitle() {
        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("about_preferences_screen");
        return getString(R.string.CGP_Header_About);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_About;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (headerView == null) return;
        items.add(asFullyCustom(ITEM_HEADER, headerView));
        if (modulesGroup != null) items.add(asFullyCustom(ITEM_MODULES, modulesGroup));
        if (projectGroup != null) items.add(asFullyCustom(ITEM_PROJECT, projectGroup));
        items.add(asFullyCustom(ITEM_FOOTER, footerView));
    }

    private static UItem asFullyCustom(int id, View view) {
        UItem item = UItem.asFullyCustom(view);
        item.id = id;
        return item;
    }

    @Override
    public View createView(Context context) {
        headerView = null;
        View view = super.createView(context);
        listView.setSectionsDrawBackground(false);

        headerView = new AboutHeaderView(context, getResourceProvider(), new AboutHeaderView.Delegate() {
            @Override
            public void onUpdatesClick() {
                CherrygramPreferencesNavigator.INSTANCE.createDiagnostics(AboutPreferencesEntry.this);
            }

            @Override
            public void onUpdatesLongClick() {
                AndroidUtilities.addToClipboard(Constants.CG_APKS_CHANNEL_URL);
            }

            @Override
            public void onLinkClick(int id) {
                if (id == ROW_ENGINE || id == ROW_DIAGNOSTICS) {
                    CherrygramPreferencesNavigator.INSTANCE.createDiagnostics(AboutPreferencesEntry.this);
                } else if (id == ROW_CLOUD_SYNC) {
                    CherrygramPreferencesNavigator.INSTANCE.createBannerAndActivity(AboutPreferencesEntry.this);
                } else if (id == ROW_GITHUB) {
                    Browser.openInTelegramBrowser(getContext(), Constants.CG_GITHUB_URL, null);
                } else if (id == ROW_SUPPORT) {
                    CherrygramPreferencesNavigator.INSTANCE.createDonate(AboutPreferencesEntry.this);
                }
            }

            @Override
            public boolean onLinkLongClick(int id) {
                if (id == ROW_GITHUB) {
                    AndroidUtilities.addToClipboard(Constants.CG_GITHUB_URL);
                    return true;
                }
                return false;
            }
        });

        listView.addItemDecoration(headerView.new Background(), 0);

        ArrayList<AboutHeaderView.Link> modules = new ArrayList<>();
        modules.add(new AboutHeaderView.Link(ROW_ENGINE, R.drawable.msg_speed, "Rust Core", "tgnet · AES · Moka"));
        modules.add(new AboutHeaderView.Link(ROW_CLOUD_SYNC, R.drawable.msg_link, "Cloud Sync", "Workers · SQLite"));
        modules.add(new AboutHeaderView.Link(ROW_DIAGNOSTICS, R.drawable.msg_info, getString(R.string.RG_Engine_Diagnostics), getString(R.string.RG_Engine_Diagnostics_Open)));
        modulesGroup = headerView.createGroup(getString(R.string.RG_About_Modules), null, modules, 8);

        ArrayList<AboutHeaderView.Link> project = new ArrayList<>();
        String commitShort = !TextUtils.isEmpty(BuildConfig.GIT_COMMIT_HASH) && BuildConfig.GIT_COMMIT_HASH.length() >= 7
                ? BuildConfig.GIT_COMMIT_HASH.substring(0, 7)
                : "main";
        project.add(new AboutHeaderView.Link(ROW_GITHUB, R.drawable.github_cat, getString(R.string.CGP_Source), "GitHub · " + commitShort));
        project.add(new AboutHeaderView.Link(ROW_SUPPORT, R.drawable.filled_star_plus, getString(R.string.DP_SupportBtn), getString(R.string.DP_SupportBadgeShort)));
        projectGroup = headerView.createGroup(getString(R.string.CGP_About_Project), null, project, 12);

        footerView = new AboutHeaderView.FullWidthLayout(context);
        footerView.setPadding(0, 0, 0, dp(20));

        TextView creditsView = new TextView(context);
        creditsView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        creditsView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
        creditsView.setGravity(Gravity.CENTER_HORIZONTAL);
        creditsView.setLineSpacing(dp(2), 1f);
        creditsView.setText(getString(R.string.CGP_About_Credits));
        footerView.addView(creditsView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 32, 16, 32, 0));

        LinearLayout footerLinks = new LinearLayout(context);
        footerLinks.setOrientation(LinearLayout.HORIZONTAL);
        footerLinks.setGravity(Gravity.CENTER_HORIZONTAL);

        githubFooterBtn = createFooterLink(context, R.drawable.github_cat, "GitHub",
                () -> Browser.openInTelegramBrowser(getContext(), Constants.CG_GITHUB_URL, null), Constants.CG_GITHUB_URL);
        footerLinks.addView(githubFooterBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36));

        supportFooterBtn = createFooterLink(context, R.drawable.filled_star_plus, getString(R.string.DP_SupportBtn),
                () -> CherrygramPreferencesNavigator.INSTANCE.createDonate(AboutPreferencesEntry.this), null);
        footerLinks.addView(supportFooterBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36, 8, 0, 0, 0));

        footerView.addView(footerLinks, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 16, 14, 16, 0));

        policyFooterBtn = createFooterLink(context, R.drawable.msg_policy_solar, getString(R.string.PrivacyPolicy),
                () -> Browser.openInTelegramBrowser(getContext(), Constants.CG_PRIVACY_URL, null), Constants.CG_PRIVACY_URL);
        footerView.addView(policyFooterBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 36, Gravity.CENTER_HORIZONTAL, 16, 8, 16, 0));

        updateRows(false);
        return view;
    }

    private TextView createFooterLink(Context context, int icon, CharSequence text, Runnable onClick, String copyText) {
        TextView link = new TextView(context);
        link.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        link.setTypeface(AndroidUtilities.bold());
        link.setGravity(Gravity.CENTER_VERTICAL);
        link.setSingleLine(true);
        link.setEllipsize(TextUtils.TruncateAt.END);
        link.setPadding(dp(10), 0, dp(12), 0);
        link.setCompoundDrawablePadding(dp(6));
        link.setBackground(new LayerDrawable(new Drawable[]{
                Theme.createRoundRectDrawable(dp(18), ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlackText), 0x14)),
                Theme.createRadSelectorDrawable(getThemedColor(Theme.key_listSelector), 18, 18)
        }));
        Drawable drawable = ContextCompat.getDrawable(context, icon);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setBounds(0, 0, dp(18), dp(18));
        }
        link.setCompoundDrawables(drawable, null, null, null);
        setFooterLinkColor(link, headerView.getAccentTextColor());
        link.setText(text);
        link.setOnClickListener(v -> onClick.run());
        if (copyText != null) {
            link.setOnLongClickListener(v -> {
                AndroidUtilities.addToClipboard(copyText);
                return true;
            });
        }
        ScaleStateListAnimator.apply(link, .02f, 1.2f);
        return link;
    }

    private void setFooterLinkColor(TextView link, int color) {
        if (link == null) return;
        link.setTextColor(color);
        Drawable drawable = link.getCompoundDrawables()[0];
        if (drawable != null) {
            drawable.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (headerView != null) {
            headerView.update();
            setFooterLinkColor(githubFooterBtn, headerView.getAccentTextColor());
            setFooterLinkColor(policyFooterBtn, headerView.getAccentTextColor());
            setFooterLinkColor(supportFooterBtn, headerView.getAccentTextColor());
        }
    }

    public static String getLastCheckUpdateTime() {
        return getString(R.string.UP_LastCheck) + ": " + org.telegram.messenger.LocaleController.formatDateTime(org.telegram.messenger.SharedConfig.lastUpdateCheckTime / 1000, true);
    }

    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (headerView != null) {
            headerView.update();
            setFooterLinkColor(githubFooterBtn, headerView.getAccentTextColor());
            setFooterLinkColor(policyFooterBtn, headerView.getAccentTextColor());
            setFooterLinkColor(supportFooterBtn, headerView.getAccentTextColor());
        }
    }
}
