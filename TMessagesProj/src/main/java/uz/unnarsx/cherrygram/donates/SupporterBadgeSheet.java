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
        final boolean isTester = BadgeHelper.isTester(user);
        int verifiedAccent = Theme.getColor(Theme.key_chats_verifiedBackground, rp);
        int accent = isTester
                ? verifiedAccent
                : BadgeHelper.getEmojiStatusColor(user.id, Theme.getColor(Theme.key_featuredStickers_addButton, rp), false);
        int readableAccent = ColorUtils.calculateContrast(accent, bgColor) >= 3.0
                ? accent
                : ColorUtils.blendARGB(accent, textColor, 0.25f);
        boolean isDark = ColorUtils.calculateLuminance(bgColor) < 0.45;

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(10), dp(20), dp(18));

        // Centered drag handle pill.
        View handle = new View(context);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setShape(GradientDrawable.RECTANGLE);
        handleBg.setCornerRadius(dp(2));
        handleBg.setColor(ColorUtils.setAlphaComponent(textColor, isDark ? 56 : 42));
        handle.setBackground(handleBg);
        root.addView(handle, LayoutHelper.createLinear(36, 4, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 20));

        String userName = UserObject.getUserName(user);

        // Double-ring emblem: soft translucent halo + subtle gradient disc + crisp glyph.
        android.widget.FrameLayout emblem = new android.widget.FrameLayout(context);
        GradientDrawable haloBg = new GradientDrawable();
        haloBg.setShape(GradientDrawable.OVAL);
        haloBg.setColor(ColorUtils.setAlphaComponent(accent, isDark ? 34 : 26));
        haloBg.setStroke(dp(1), ColorUtils.setAlphaComponent(accent, isDark ? 72 : 54));
        emblem.setBackground(haloBg);

        ImageView iconView = new ImageView(context);
        GradientDrawable discBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{
                        ColorUtils.blendARGB(accent, Color.WHITE, isDark ? 0.08f : 0.12f),
                        ColorUtils.blendARGB(accent, Color.BLACK, 0.12f)
                }
        );
        discBg.setShape(GradientDrawable.OVAL);
        iconView.setBackground(discBg);
        Drawable icon = ContextCompat.getDrawable(context, isTester ? R.drawable.menu_verification : R.drawable.rg_supporter_badge);
        if (icon != null) {
            icon = icon.mutate();
            icon.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN));
            iconView.setImageDrawable(icon);
        }
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setPadding(dp(isTester ? 13 : 14), dp(isTester ? 13 : 14), dp(isTester ? 13 : 14), dp(isTester ? 13 : 14));
        emblem.addView(iconView, LayoutHelper.createFrame(56, 56, Gravity.CENTER));
        root.addView(emblem, LayoutHelper.createLinear(80, 80, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 14));

        // Display name.
        TextView titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        titleView.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        titleView.setGravity(Gravity.CENTER_HORIZONTAL);
        titleView.setTextColor(textColor);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setText(TextUtils.isEmpty(userName)
                ? (isTester ? getString(R.string.RG_Badge_Tester_Title) : getString(R.string.RG_Badge_Sheet_Title))
                : userName);
        root.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 4, 0, 4, 8));

        // Compact tinted role pill.
        TextView roleView = new TextView(context);
        roleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        roleView.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        roleView.setGravity(Gravity.CENTER);
        roleView.setTextColor(readableAccent);
        roleView.setPadding(dp(12), dp(5), dp(12), dp(5));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(dp(999));
        pillBg.setColor(ColorUtils.setAlphaComponent(accent, isDark ? 36 : 24));
        pillBg.setStroke(dp(0.75f), ColorUtils.setAlphaComponent(accent, isDark ? 68 : 44));
        roleView.setBackground(pillBg);
        roleView.setText(isTester ? getString(R.string.RG_Badge_Tester_Role) : getTierLabel(badge));
        root.addView(roleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 16));

        // Calm grouped card for description and optional metadata.
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setCornerRadius(dp(14));
        cardBg.setColor(ColorUtils.setAlphaComponent(textColor, isDark ? 16 : 10));
        cardBg.setStroke(dp(0.75f), ColorUtils.setAlphaComponent(textColor, isDark ? 20 : 14));
        card.setBackground(cardBg);

        TextView reasonView = new TextView(context);
        reasonView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        reasonView.setGravity(Gravity.CENTER_HORIZONTAL);
        reasonView.setTextColor(ColorUtils.blendARGB(subColor, textColor, isDark ? 0.2f : 0.15f));
        reasonView.setLineSpacing(dp(3), 1.0f);
        reasonView.setText(isTester ? getString(R.string.RG_Badge_Tester_Desc) : getReasonText(badge));
        card.addView(reasonView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (badge != null && badge.getGrantedAtSec() > 0L) {
            View divider = new View(context);
            divider.setBackgroundColor(ColorUtils.setAlphaComponent(textColor, isDark ? 22 : 16));
            card.addView(divider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 0, 12, 0, 10));

            TextView dateView = new TextView(context);
            dateView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            dateView.setGravity(Gravity.CENTER_HORIZONTAL);
            dateView.setTextColor(subColor);
            String dateStr = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
                    .format(new Date(badge.getGrantedAtSec() * 1000L));
            String meta = formatString(R.string.RG_Badge_Claimed_At, dateStr);
            if (!TextUtils.isEmpty(badge.getNote())) {
                meta = meta + " · " + badge.getNote();
            }
            dateView.setText(meta);
            card.addView(dateView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        root.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));

        if (badge != null && isCollectibleRef(badge.getRef())) {
            TextView nftBtn = new TextView(context);
            nftBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            nftBtn.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
            nftBtn.setGravity(Gravity.CENTER);
            nftBtn.setTextColor(readableAccent);
            nftBtn.setText(getString(R.string.RG_Badge_Open_Nft));
            nftBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                    dp(14),
                    ColorUtils.setAlphaComponent(accent, isDark ? 32 : 22),
                    ColorUtils.setAlphaComponent(accent, isDark ? 56 : 42)
            ));
            nftBtn.setOnClickListener(v -> {
                sheet.dismiss();
                Browser.openUrl(context, normalizeRefUrl(badge.getRef()));
            });
            root.addView(nftBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46, 0, 0, 0, 10));
        }

        // Calm tonal button for tester dismissal; clear rounded accent CTA for supporter sheet.
        TextView ctaBtn = new TextView(context);
        ctaBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        ctaBtn.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
        ctaBtn.setGravity(Gravity.CENTER);
        if (isTester) {
            ctaBtn.setTextColor(textColor);
            ctaBtn.setText(getString(R.string.OK));
            ctaBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                    dp(14),
                    ColorUtils.setAlphaComponent(textColor, isDark ? 26 : 16),
                    ColorUtils.setAlphaComponent(textColor, isDark ? 44 : 30)
            ));
        } else {
            int btnBg = Theme.getColor(Theme.key_featuredStickers_addButton, rp);
            ctaBtn.setTextColor(Color.WHITE);
            ctaBtn.setText(getString(R.string.RG_Badge_Support_Action));
            ctaBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                    dp(14),
                    btnBg,
                    ColorUtils.blendARGB(btnBg, Color.BLACK, 0.14f)
            ));
        }
        ctaBtn.setOnClickListener(v -> {
            sheet.dismiss();
            if (!isTester) {
                CherrygramPreferencesNavigator.INSTANCE.createDonate(fragment, true);
            }
        });
        root.addView(ctaBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));

        sheet.setCustomView(root);
        sheet.setBackgroundColor(bgColor);
        sheet.show();
    }

    private static String getTierLabel(RemoteBadgeInfo badge) {
        if (badge == null) return getString(R.string.RG_Badge_Role_Supporter);
        switch (badge.getTier()) {
            case "nft":
                return getString(R.string.RG_Badge_Role_Nft);
            case "stars":
                return getString(R.string.RG_Badge_Role_Stars);
            case "gift":
                return getString(R.string.RG_Badge_Role_Gift);
            default:
                return getString(R.string.RG_Badge_Role_Supporter);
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
