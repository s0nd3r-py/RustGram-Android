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

import java.util.ArrayList;

import me.s0nd3r.rustgram.presence.RemoteBadgeInfo;
import me.s0nd3r.rustgram.presence.RustPresenceSync;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.donates.BadgeHelper;
import uz.unnarsx.cherrygram.donates.SupporterBadgeSheet;
import uz.unnarsx.cherrygram.misc.Constants;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class DonatesPreferencesEntry extends BaseCGPreferencesEntry implements NotificationCenter.NotificationCenterDelegate {

    private final int heroRow = 1;
    private final int starsSupportRow = 2;
    private final int giftSupportRow = 3;
    private final int nftSupportRow = 4;
    private final int claimStarsRow = 5;
    private final int claimGiftRow = 6;
    private final int claimNftRow = 7;
    private final int removeBadgeRow = 8;
    private me.s0nd3r.rustgram.presence.RemoteBadgeInfo lastRenderedBadge;

    @SuppressWarnings("unused")
    public DonatesPreferencesEntry forceShowDonates(boolean force) {
        return this;
    }

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.DP_SupportProject);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Support;
    }

    @Override
    public boolean onFragmentCreate() {
        getNotificationCenter().addObserver(this, NotificationCenter.updateInterfaces);
        TLRPC.User me = getUserConfig().getCurrentUser();
        lastRenderedBadge = me != null ? RustPresenceSync.getCachedBadge(me.id) : null;
        RustPresenceSync.refreshSelfBadgeAsync(currentAccount);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        getNotificationCenter().removeObserver(this, NotificationCenter.updateInterfaces);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.updateInterfaces && listView != null && listView.adapter != null) {
            TLRPC.User me = getUserConfig().getCurrentUser();
            me.s0nd3r.rustgram.presence.RemoteBadgeInfo cur = me != null ? RustPresenceSync.getCachedBadge(me.id) : null;
            if (!java.util.Objects.equals(lastRenderedBadge, cur)) {
                lastRenderedBadge = cur;
                listView.adapter.update(true);
            }
        }
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        TLRPC.User me = getUserConfig().getCurrentUser();
        long uid = me != null ? me.id : 0L;
        RemoteBadgeInfo badge = RustPresenceSync.getCachedBadge(uid);

        items.add(UItem.asCustom(heroRow, buildStatusCard(getContext(), me, badge)));
        items.add(UItem.asShadow(getString(R.string.RG_Support_Hero_Desc)));

        items.add(UItem.asHeader(getString(R.string.DP_SupportOptions)));
        items.add(SettingsHelper.asTextDetail(
                starsSupportRow,
                R.drawable.filled_star_plus,
                getString(R.string.RG_Support_Stars_Title),
                getString(R.string.RG_Support_Stars_Desc)
        ));
        items.add(SettingsHelper.asTextDetail(
                giftSupportRow,
                R.drawable.msg_gift_premium,
                getString(R.string.RG_Support_Gift_Title),
                getString(R.string.RG_Support_Gift_Desc)
        ));
        items.add(SettingsHelper.asTextDetail(
                nftSupportRow,
                R.drawable.menu_gift,
                getString(R.string.RG_Support_Nft_Title),
                getString(R.string.RG_Support_Nft_Desc)
        ));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Support_Claim_Section)));
        items.add(UItem.asButton(claimStarsRow, R.drawable.filled_star_plus, getString(R.string.RG_Support_Claim_Stars)));
        items.add(UItem.asButton(claimGiftRow, R.drawable.msg_gift_premium, getString(R.string.RG_Support_Claim_Gift)));
        items.add(UItem.asButton(claimNftRow, R.drawable.menu_gift, getString(R.string.RG_Support_Claim_Nft)));
        if (badge != null) {
            UItem removeBtn = UItem.asButton(removeBadgeRow, R.drawable.msg_delete, getString(R.string.RG_Support_Remove_Badge));
            removeBtn.red = true;
            items.add(removeBtn);
        }
        items.add(UItem.asShadow(getString(R.string.RG_Badge_Sheet_Desc)));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == heroRow) {
            TLRPC.User me = getUserConfig().getCurrentUser();
            if (me != null) {
                SupporterBadgeSheet.show(this, me);
            }
        } else if (item.id == starsSupportRow || item.id == giftSupportRow || item.id == nftSupportRow) {
            MessagesController.getInstance(currentAccount).openByUserName(Constants.CG_CHANNEL_USERNAME, this, 1);
        } else if (item.id == claimStarsRow) {
            showClaimDialog("stars", "stars_reaction", getString(R.string.RG_Support_Claim_Stars));
        } else if (item.id == claimGiftRow) {
            showClaimDialog("gift", "gift", getString(R.string.RG_Support_Claim_Gift));
        } else if (item.id == claimNftRow) {
            showClaimDialog("nft", "nft", getString(R.string.RG_Support_Claim_Nft));
        } else if (item.id == removeBadgeRow) {
            RustPresenceSync.revokeSupporterBadgeAsync(currentAccount, ok -> {
                if (getParentActivity() == null) return kotlin.Unit.INSTANCE;
                if (ok) {
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.RG_Support_Removed)).show();
                    if (listView != null && listView.adapter != null) {
                        listView.adapter.update(true);
                    }
                } else {
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.error, getString(R.string.RG_Support_Claim_Failed)).show();
                }
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    private void showClaimDialog(String tier, String method, String title) {
        if (getParentActivity() == null) return;
        Theme.ResourcesProvider rp = getResourceProvider();
        LinearLayout box = new LinearLayout(getParentActivity());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), dp(4));

        EditTextBoldCursor edit = new EditTextBoldCursor(getParentActivity());
        edit.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        edit.setHint(getString(R.string.RG_Support_Claim_Dialog_Hint));
        edit.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, rp));
        edit.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        edit.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        edit.setCursorSize(dp(20));
        edit.setSingleLine(true);
        edit.setBackground(Theme.createEditTextDrawable(getParentActivity(), true));
        box.addView(edit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46));

        new AlertDialog.Builder(getParentActivity(), rp)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(getString(R.string.OK), (d, w) -> {
                    String rawInput = edit.getText() != null ? edit.getText().toString().trim() : "";
                    String ref = rawInput.contains("t.me/") ? rawInput : "";
                    String note = ref.isEmpty() ? rawInput : "";
                    RustPresenceSync.claimSupporterBadgeAsync(currentAccount, tier, method, ref, note, (ok, badge) -> {
                        if (getParentActivity() == null) return kotlin.Unit.INSTANCE;
                        if (ok && badge != null) {
                            BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, getString(R.string.RG_Support_Claim_Success)).show();
                            if (listView != null && listView.adapter != null) {
                                listView.adapter.update(true);
                            }
                        } else {
                            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, getString(R.string.RG_Support_Claim_Failed)).show();
                        }
                        return kotlin.Unit.INSTANCE;
                    });
                })
                .setNegativeButton(getString(R.string.Cancel), null)
                .show();
    }

    private View buildStatusCard(Context context, TLRPC.User me, RemoteBadgeInfo badge) {
        Theme.ResourcesProvider rp = getResourceProvider();
        int accent = badge != null
                ? BadgeHelper.getTierColor(badge.getTier())
                : Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, rp);

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        card.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, rp));

        ImageView iconView = new ImageView(context);
        GradientDrawable halo = new GradientDrawable();
        halo.setShape(GradientDrawable.OVAL);
        halo.setColor(ColorUtils.setAlphaComponent(accent, 30));
        iconView.setBackground(halo);
        Drawable d = ContextCompat.getDrawable(context, R.drawable.rg_supporter_badge);
        if (d != null) {
            d = d.mutate();
            d.setColorFilter(new PorterDuffColorFilter(accent, PorterDuff.Mode.SRC_IN));
            iconView.setImageDrawable(d);
        }
        iconView.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.addView(iconView, LayoutHelper.createLinear(52, 52, 0, 0, 14, 0));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(context);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, rp));
        titleTv.setText(getString(R.string.RG_Support_Current_Badge));
        texts.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 3));

        TextView subTv = new TextView(context);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        subTv.setTextColor(badge != null ? accent : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, rp));
        if (badge == null) {
            subTv.setText(getString(R.string.RG_Support_No_Badge));
        } else {
            String tierText;
            switch (badge.getTier()) {
                case "nft":
                    tierText = "Collectible NFT Badge";
                    break;
                case "stars":
                    tierText = "Telegram Stars Badge";
                    break;
                case "gift":
                    tierText = "Telegram Gift Badge";
                    break;
                default:
                    tierText = "RustGram Supporter";
                    break;
            }
            if (!TextUtils.isEmpty(badge.getNote())) {
                tierText = tierText + " · " + badge.getNote();
            }
            subTv.setText(tierText);
        }
        texts.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        card.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        return card;
    }
}
