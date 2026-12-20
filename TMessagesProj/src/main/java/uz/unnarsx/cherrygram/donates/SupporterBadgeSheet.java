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
        root.setPadding(dp(20), dp(14), dp(20), dp(16));

        int surfaceTint = ColorUtils.setAlphaComponent(textColor, Theme.isCurrentThemeDark() ? 16 : 9);
        final boolean isTester = BadgeHelper.isTester(user);
        String userName = UserObject.getUserName(user);

        // Compact native header: emblem + aligned title & role.
        ImageView iconView = new ImageView(context);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(ColorUtils.setAlphaComponent(accent, Theme.isCurrentThemeDark() ? 38 : 24));
        iconView.setBackground(badgeBg);
        Drawable icon = ContextCompat.getDrawable(context, R.drawable.rg_supporter_badge);
        if (icon != null) {
            icon = icon.mutate();
            icon.setColorFilter(new PorterDuffColorFilter(accent, PorterDuff.Mode.SRC_IN));
            iconView.setImageDrawable(icon);
        }
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setPadding(dp(14), dp(14), dp(14), dp(14));
        root.addView(iconView, LayoutHelper.createLinear(56, 56, Gravity.CENTER_HORIZONTAL, 0, 2, 0, 12));

        TextView titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        titleView.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        titleView.setGravity(Gravity.CENTER_HORIZONTAL);
        titleView.setTextColor(textColor);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setText(TextUtils.isEmpty(userName)
                ? (isTester ? "Тестер RustGram" : getString(R.string.RG_Badge_Sheet_Title))
                : userName);
        root.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        TextView roleView = new TextView(context);
        roleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        roleView.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        roleView.setGravity(Gravity.CENTER_HORIZONTAL);
        roleView.setTextColor(accent);
        roleView.setText(isTester ? "Официальный тестер RustGram" : getTierLabel(badge));
        root.addView(roleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        // Clean compact info card instead of stacked centered labels.
        LinearLayout infoCard = new LinearLayout(context);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        infoCard.setBackground(Theme.createRoundRectDrawable(dp(14), surfaceTint));

        TextView reasonView = new TextView(context);
        reasonView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        reasonView.setTextColor(textColor);
        reasonView.setLineSpacing(dp(2), 1.0f);
        reasonView.setText(isTester
                ? "Участник закрытого тестирования и проверки сборок RustGram."
                : getReasonText(badge));
        infoCard.addView(reasonView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (badge != null && badge.getGrantedAtSec() > 0L) {
            TextView dateView = new TextView(context);
            dateView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            dateView.setTextColor(subColor);
            String dateStr = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
                    .format(new Date(badge.getGrantedAtSec() * 1000L));
            String meta = formatString(R.string.RG_Badge_Claimed_At, dateStr);
            if (!TextUtils.isEmpty(badge.getNote())) {
                meta = meta + " · " + badge.getNote();
            }
            dateView.setText(meta);
            infoCard.addView(dateView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
        }

        root.addView(infoCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        if (badge != null && isCollectibleRef(badge.getRef())) {
            TextView nftBtn = new TextView(context);
            nftBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            nftBtn.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
            nftBtn.setGravity(Gravity.CENTER);
            nftBtn.setTextColor(accent);
            nftBtn.setText(getString(R.string.RG_Badge_Open_Nft));
            nftBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                    dp(12),
                    ColorUtils.setAlphaComponent(accent, 22),
                    ColorUtils.setAlphaComponent(accent, 44)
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
        ctaBtn.setText(isTester ? getString(R.string.OK) : getString(R.string.RG_Badge_Support_Action));
        int btnBg = Theme.getColor(Theme.key_featuredStickers_addButton, rp);
        ctaBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                btnBg,
                ColorUtils.blendARGB(btnBg, Color.BLACK, 0.14f)
        ));
        ctaBtn.setOnClickListener(v -> {
            sheet.dismiss();
            if (!isTester) {
                CherrygramPreferencesNavigator.INSTANCE.createDonate(fragment, true);
            }
        });
        root.addView(ctaBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46));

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
