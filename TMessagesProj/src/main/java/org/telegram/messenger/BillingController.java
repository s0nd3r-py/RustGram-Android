package org.telegram.messenger;

import org.telegram.messenger.utils.BillingUtilities;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.HashMap;
import java.util.Map;

/** Formats Telegram invoice amounts in their original minor units. */
public final class BillingController {
    private static final BillingController INSTANCE = new BillingController();
    private final Map<String, Integer> currencyExpMap = new HashMap<>();

    private BillingController() {}

    public static BillingController getInstance() {
        return INSTANCE;
    }

    public String formatCurrency(long amount, String currency) {
        return formatCurrency(amount, currency, getCurrencyExp(currency));
    }

    public String formatCurrency(long amount, String currency, int exp) {
        return formatCurrency(amount, currency, exp, false);
    }

    public String formatCurrency(long amount, String currency, int exp, boolean rounded) {
        if (currency == null || currency.isEmpty()) {
            return String.valueOf(amount);
        }
        if ("TON".equalsIgnoreCase(currency)) {
            return "TON " + (amount / 1_000_000_000.0);
        }
        if ("XTR".equalsIgnoreCase(currency)) {
            return "XTR " + LocaleController.formatNumber(amount, ',');
        }
        final Currency cur;
        try {
            cur = Currency.getInstance(currency);
        } catch (IllegalArgumentException ignored) {
            return amount + " " + currency;
        }
        // NumberFormat is mutable and is also used by background message formatting.
        NumberFormat format = NumberFormat.getCurrencyInstance();
        format.setCurrency(cur);
        int digits = rounded ? 0 : Math.max(0, cur.getDefaultFractionDigits());
        format.setMinimumFractionDigits(digits);
        format.setMaximumFractionDigits(digits);
        BigDecimal value = BigDecimal.valueOf(amount, exp);
        return rounded ? format.format(Math.round(value.doubleValue())) : format.format(value);
    }

    /** Floor a whole percentage after subtracting minor units, so 20% never becomes 19%. */
    public static int discountPercent(long regular, long offer) {
        if (regular <= 0 || offer <= 0 || offer >= regular) return 0;
        return BigDecimal.valueOf(regular - offer).movePointRight(2)
                .divideToIntegralValue(BigDecimal.valueOf(regular)).intValue();
    }

    public synchronized int getCurrencyExp(String currency) {
        if (currency == null || currency.isEmpty()) return 0;
        BillingUtilities.extractCurrencyExp(currencyExpMap);
        Integer exp = currencyExpMap.get(currency);
        return exp == null ? 0 : exp;
    }
}
