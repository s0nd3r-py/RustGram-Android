package org.telegram.ui.Components.Premium;

import org.telegram.messenger.BillingController;
import org.telegram.tgnet.TLRPC;

/** Shared invoice data for the gift picker and the premium preview. */
public final class GiftPremiumBottomSheet {
    private GiftPremiumBottomSheet() {}

    public final static class GiftTier {

        public final TLRPC.TL_premiumGiftOption giftOption;
        public final TLRPC.TL_premiumGiftCodeOption giftCodeOption;
        public final TLRPC.TL_premiumGiftOption starsOption;
        public final TLRPC.TL_premiumGiftCodeOption starsCodeOption;
        private long pricePerMonth;

        private long pricePerMonthRegular;

        public int yOffset;

        public GiftTier(TLRPC.TL_premiumGiftOption giftOption, Object starsOption) {
            this.giftOption = giftOption;
            this.giftCodeOption = null;
            this.starsOption = starsOption instanceof TLRPC.TL_premiumGiftOption ? (TLRPC.TL_premiumGiftOption) starsOption : null;
            this.starsCodeOption = starsOption instanceof TLRPC.TL_premiumGiftCodeOption ? (TLRPC.TL_premiumGiftCodeOption) starsOption : null;
        }
        public GiftTier(TLRPC.TL_premiumGiftCodeOption giftCodeOption, Object starsOption) {
            this.giftOption = null;
            this.giftCodeOption = giftCodeOption;
            this.starsOption = starsOption instanceof TLRPC.TL_premiumGiftOption ? (TLRPC.TL_premiumGiftOption) starsOption : null;
            this.starsCodeOption = starsOption instanceof TLRPC.TL_premiumGiftCodeOption ? (TLRPC.TL_premiumGiftCodeOption) starsOption : null;
        }

        public void setPricePerMonthRegular(long pricePerMonthRegular) {
            this.pricePerMonthRegular = pricePerMonthRegular;
        }

        public int getMonths() {
            if (giftOption != null) return giftOption.months;
            if (giftCodeOption != null) return giftCodeOption.months;
            return 1;
        }

        public int getDiscount() {
            return BillingController.discountPercent(pricePerMonthRegular, getPricePerMonth());
        }

        public long getPricePerMonth() {
            if (pricePerMonth == 0) {
                long price = getPrice();
                if (price != 0) {
                    pricePerMonth = price / Math.max(1, getMonths());
                }
            }
            return pricePerMonth;
        }

        public String getFormattedPricePerMonth() {
            return BillingController.getInstance().formatCurrency(getPricePerMonth(), getCurrency());
        }

        public String getFormattedPrice() {
            return BillingController.getInstance().formatCurrency(getPrice(), getCurrency());
        }

        public long getPrice() {
            return giftOption != null ? giftOption.amount : giftCodeOption != null ? giftCodeOption.amount : 0;
        }

        public String getCurrency() {
            return giftOption != null ? giftOption.currency : giftCodeOption != null ? giftCodeOption.currency : "";
        }

        public Object getStarsOption() {
            if (starsOption != null) return starsOption;
            if (starsCodeOption != null) return starsCodeOption;
            return null;
        }

        public boolean isStarsPaymentAvailable() {
            return starsOption != null || starsCodeOption != null;
        }

        public long getStarsPrice() {
            if (starsOption != null) {
                return starsOption.amount;
            }
            if (starsCodeOption != null) {
                return starsCodeOption.amount;
            }
            return 0;
        }
    }
}
