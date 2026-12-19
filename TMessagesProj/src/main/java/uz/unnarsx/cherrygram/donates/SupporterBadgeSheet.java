/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.donates;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

import me.s0nd3r.rustgram.presence.RemoteBadgeInfo;
import me.s0nd3r.rustgram.presence.RustPresenceSync;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import uz.unnarsx.cherrygram.preferences.CherrygramPreferencesNavigator;

public class SupporterBadgeSheet {

    public static void show(BaseFragment fragment, TLRPC.User user) {
        if (fragment == null || fragment.getParentActivity() == null || user == null) {
            return;
        }
        RemoteBadgeInfo badge = RustPresenceSync.getCachedBadge(user.id);
        showInternal(fragment, user, badge);
    }

    private static void showInternal(BaseFragment fragment, TLRPC.User user, RemoteBadgeInfo badge) {
        Context context = fragment.getParentActivity();
        Theme.ResourcesProvider rp = fragment.getResourceProvider();

        BottomSheet sheet = new BottomSheet(context, false, rp);
        sheet.fixNavigationBar();

        int bgColor = Theme.getColor(Theme.key_dialogBackground, rp);
        int textColor = Theme.getColor(Theme.key_dialogTextBlack, rp);
        int subColor = Theme.getColor(Theme.key_dialogTextGray2, rp);
        int accent = BadgeHelper.getEmojiStatusColor(user.id, Theme.getColor(Theme.key_featuredStickers_addButton, rp), false);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(18));

        ImageView iconView = new ImageView(context);
        GradientDrawable badgeHalo = new GradientDrawable();
        badgeHalo.setShape(GradientDrawable.OVAL);
        badgeHalo.setColor(ColorUtils.setAlphaComponent(accent, 34));
        iconView.setBackground(badgeHalo);
        Drawable icon = ContextCompat.getDrawable(context, R.drawable.rg_supporter_badge);
        if (icon != null) {
            icon = icon.mutate();
            icon.setColorFilter(new PorterDuffColorFilter(accent, PorterDuff.Mode.SRC_IN));
            iconView.setImageDrawable(icon);
        }
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.addView(iconView, LayoutHelper.createLinear(68, 68, Gravity.CENTER_HORIZONTAL, 0, 2, 0, 12));

        TextView titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
        titleView.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        titleView.setGravity(Gravity.CENTER_HORIZONTAL);
        titleView.setTextColor(textColor);
        String userName = UserObject.getUserName(user);
        final boolean isTester = BadgeHelper.isTester(user);
        titleView.setText(TextUtils.isEmpty(userName)
                ? (isTester ? "RustGram Tester" : getString(R.string.RG_Badge_Sheet_Title))
                : userName + (isTester ? " · Тестер RustGram" : " · " + getString(R.string.RG_Badge_Sheet_Title)));
        root.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        TextView pillView = new TextView(context);
        pillView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        pillView.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        pillView.setTextColor(accent);
        pillView.setPadding(dp(12), dp(4), dp(12), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(dp(12));
        pillBg.setColor(ColorUtils.setAlphaComponent(accent, 30));
        pillView.setBackground(pillBg);
        pillView.setText(isTester ? "TESTER" : getTierLabel(badge));
        root.addView(pillView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 12));

        TextView reasonView = new TextView(context);
        reasonView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        reasonView.setGravity(Gravity.CENTER_HORIZONTAL);
        reasonView.setTextColor(textColor);
        reasonView.setText(isTester ? "Официальный тестер клиента RustGram" : getReasonText(badge));
        root.addView(reasonView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        if (badge != null && badge.getGrantedAtSec() > 0L) {
            TextView dateView = new TextView(context);
            dateView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            dateView.setGravity(Gravity.CENTER_HORIZONTAL);
            dateView.setTextColor(subColor);
            String dateStr = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
                    .format(new Date(badge.getGrantedAtSec() * 1000L));
            String meta = formatString(R.string.RG_Badge_Claimed_At, dateStr);
            if (!TextUtils.isEmpty(badge.getNote())) {
                meta = meta + "\n\"" + badge.getNote() + "\"";
            }
            dateView.setText(meta);
            root.addView(dateView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        }

        TextView descView = new TextView(context);
        descView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        descView.setGravity(Gravity.CENTER_HORIZONTAL);
        descView.setTextColor(subColor);
        descView.setText(getString(R.string.RG_Badge_Sheet_Desc));
        root.addView(descView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        if (badge != null && isCollectibleRef(badge.getRef())) {
            TextView nftBtn = new TextView(context);
            nftBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            nftBtn.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
            nftBtn.setGravity(Gravity.CENTER);
            nftBtn.setTextColor(accent);
            nftBtn.setText(getString(R.string.RG_Badge_Open_Nft));
            nftBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                    dp(10),
                    ColorUtils.setAlphaComponent(accent, 22),
                    ColorUtils.setAlphaComponent(accent, 48)
            ));
            nftBtn.setOnClickListener(v -> {
                sheet.dismiss();
                Browser.openUrl(context, normalizeRefUrl(badge.getRef()));
            });
            root.addView(nftBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 10));
        }

        TextView ctaBtn = new TextView(context);
        ctaBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        ctaBtn.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        ctaBtn.setGravity(Gravity.CENTER);
        ctaBtn.setTextColor(Color.WHITE);
        ctaBtn.setText(getString(R.string.RG_Badge_Support_Action));
        int btnBg = Theme.getColor(Theme.key_featuredStickers_addButton, rp);
        ctaBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                btnBg,
                ColorUtils.blendARGB(btnBg, Color.BLACK, 0.14f)
        ));
        ctaBtn.setOnClickListener(v -> {
            sheet.dismiss();
            CherrygramPreferencesNavigator.INSTANCE.createDonate(fragment, true);
        });
        root.addView(ctaBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));

        sheet.setCustomView(root);
        sheet.setBackgroundColor(bgColor);
        sheet.show();
    }

    private static String getTierLabel(RemoteBadgeInfo badge) {
        if (badge == null) return "SUPPORTER";
        switch (badge.getTier()) {
            case "nft":
                return "COLLECTIBLE NFT";
            case "stars":
                return "TELEGRAM STARS";
            case "gift":
                return "TELEGRAM GIFT";
            default:
                return "SUPPORTER";
        }
    }

    private static String getReasonText(RemoteBadgeInfo badge) {
        if (badge == null) return getString(R.string.RG_Badge_Reason_Supporter);
        switch (badge.getMethod()) {
            case "stars_reaction":
                return getString(R.string.RG_Badge_Reason_Stars);
            case "gift":
                return getString(R.string.RG_Badge_Reason_Gift);
            case "nft":
                return getString(R.string.RG_Badge_Reason_Nft);
            default:
                return getString(R.string.RG_Badge_Reason_Supporter);
        }
    }

    private static boolean isCollectibleRef(String ref) {
        if (TextUtils.isEmpty(ref)) return false;
        String lower = ref.toLowerCase(Locale.US).trim();
        return lower.startsWith("https://t.me/nft/") || lower.startsWith("t.me/nft/");
    }

    private static String normalizeRefUrl(String ref) {
        String s = ref.trim();
        if (s.startsWith("t.me/")) {
            return "https://" + s;
        }
        return s;
    }
}
