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

import android.view.View;

import org.telegram.messenger.R;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;

import kotlin.Unit;
import me.s0nd3r.rustgram.cosmetics.PricingConfig;
import me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager;
import me.s0nd3r.rustgram.cosmetics.RustCosmeticsSheets;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.misc.Constants;

public class DonatesPreferencesEntry extends BaseCGPreferencesEntry {
    private static final int STARS = 2;
    private static final int GIFT = 3;
    private static final int NFT = 4;
    private static final int VERIFY = 5;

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
        if (!super.onFragmentCreate()) return false;
        if (RustCosmeticsManager.isEnabled()) {
            RustCosmeticsManager.prepareAccount(currentAccount);
            RustCosmeticsManager.fetchCatalogAsync(catalog -> refreshStatus());
        }
        return true;
    }

    private Unit refreshStatus() {
        if (!isFinished) updateRows(false);
        return Unit.INSTANCE;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        PricingConfig prices = RustCosmeticsManager.INSTANCE.getCurrentCatalog().getPricing();
        items.add(UItem.asHeader(getString(R.string.DP_SupportOptions)));
        items.add(UItem.asButton(STARS, R.drawable.filled_star_plus,
                formatString(R.string.RG_CosmeticsReaction, prices.getReactionStarsMin())));
        items.add(UItem.asButton(GIFT, R.drawable.msg_gift_premium,
                formatString(R.string.RG_CosmeticsGift, prices.getGiftStarsMin())));
        items.add(UItem.asButton(NFT, R.drawable.menu_gift,
                formatString(R.string.RG_CosmeticsNft, prices.getNftFloorStarsMin())));
        if (RustCosmeticsManager.isEnabled()) {
            items.add(UItem.asShadow(formatString(R.string.RG_CosmeticsHelp, prices.getMinUahEquivalent())));
            items.add(UItem.asButton(VERIFY, getString(R.string.RG_CosmeticsSupport),
                    RustCosmeticsManager.isSelfPro(currentAccount) ? getString(R.string.RG_CosmeticsActive) : "")
                    .slug("verifySupport"));
            items.add(UItem.asShadow(null));
        } else {
            items.add(UItem.asShadow(getString(R.string.RG_CosmeticsChannel)));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == VERIFY) {
            RustCosmeticsSheets.showSupportSheet(this, this::refreshStatus);
        } else if (item.id == STARS || item.id == GIFT || item.id == NFT) {
            getMessagesController().openByUserName(Constants.CG_CHANNEL_USERNAME, this, 1);
        }
    }
}
