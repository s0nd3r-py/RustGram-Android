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
    private static final int CHANNEL = 2;
    private static final int RETRY = 3;
    private static final int VERIFY = 5;
    private PricingConfig prices;
    private boolean loading;
    private int generation;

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
    public void onResume() {
        super.onResume();
        if (RustCosmeticsManager.isEnabled()) {
            RustCosmeticsManager.prepareAccount(currentAccount);
            loadPrices();
        } else {
            prices = null;
            updateRows(false);
        }
    }

    @Override
    public void onPause() {
        generation++;
        loading = false;
        super.onPause();
    }

    private void loadPrices() {
        if (loading || !RustCosmeticsManager.isEnabled()) return;
        int request = ++generation;
        long uid = getUserConfig().getClientUserId();
        loading = true;
        prices = null;
        updateRows(false);
        RustCosmeticsManager.refreshCatalog(ready -> {
            if (request == generation && !isFinished && !isPaused() && uid == getUserConfig().getClientUserId()) {
                loading = false;
                if (ready) prices = RustCosmeticsManager.INSTANCE.getCurrentCatalog().getPricing();
                refreshStatus();
            }
            return Unit.INSTANCE;
        });
    }

    private Unit refreshStatus() {
        if (!isFinished && !isPaused()) updateRows(false);
        return Unit.INSTANCE;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.DP_SupportOptions)));
        items.add(UItem.asButton(CHANNEL, R.drawable.msg_channel, getString(R.string.ViewChannel),
                "@" + Constants.CG_CHANNEL_USERNAME));
        if (!RustCosmeticsManager.isEnabled()) {
            items.add(UItem.asShadow(getString(R.string.RG_CosmeticsChannel)));
            return;
        }
        if (prices != null) {
            items.add(UItem.asShadow(formatString(R.string.RG_CosmeticsReaction, prices.getReactionStarsMin()) + "\n"
                    + formatString(R.string.RG_CosmeticsGift, prices.getGiftStarsMin()) + "\n"
                    + formatString(R.string.RG_CosmeticsNft, prices.getNftFloorStarsMin()) + "\n\n"
                    + formatString(R.string.RG_CosmeticsHelp, prices.getMinUahEquivalent())));
        } else if (loading) {
            items.add(UItem.asShadow(getString(R.string.Loading)));
        } else {
            items.add(UItem.asShadow(getString(R.string.RG_CosmeticsQuoteUnavailable)));
            items.add(UItem.asButton(RETRY, R.drawable.msg_retry_solar, getString(R.string.Retry)));
        }
        items.add(UItem.asButton(VERIFY, R.drawable.filled_star_plus, getString(R.string.RG_CosmeticsSupport),
                RustCosmeticsManager.isSelfPro(currentAccount) ? getString(R.string.RG_CosmeticsActive) : "")
                .slug("verifySupport"));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == VERIFY) {
            RustCosmeticsSheets.showSupportSheet(this, this::refreshStatus);
        } else if (item.id == RETRY) {
            loadPrices();
        } else if (item.id == CHANNEL) {
            getMessagesController().openByUserName(Constants.CG_CHANNEL_USERNAME, this, 1);
        }
    }
}
