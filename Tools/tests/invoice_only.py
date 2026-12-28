#!/usr/bin/env python3
"""Exercise the real Telegram invoice formatter and tiers with Java 17, offline."""
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "TMessagesProj"
JAVA = APP / "src/main/java/org/telegram"
MSG = JAVA / "messenger"
UI = JAVA / "ui"


def read(path):
    return path.read_text(encoding="utf-8")


def block(path, declaration):
    text = read(path)
    begin = text.index(declaration)
    balance = 0
    for pos in range(text.index("{", begin), len(text)):
        balance += int(text[pos] == "{") - int(text[pos] == "}")
        if not balance:
            return text[begin:pos + 1]
    raise ValueError(declaration)


for file in [APP / "build.gradle", APP / "src/main/AndroidManifest.xml",
             MSG / "ApplicationLoader.java", MSG / "BillingController.java",
             UI / "PremiumPreviewFragment.java", UI / "Stars/StarsController.java",
             UI / "Stars/StarsIntroActivity.java", UI / "Gifts/SendGiftSheet.java"]:
    for marker in ("com.android.billingclient", "com.android.vending.BILLING",
                   "INSTALL_REFERRER", "BillingClient", "SafeStars", "useInvoiceBilling"):
        if marker in read(file):
            raise AssertionError(f"{file} contains {marker}")

currencies = json.loads(read(APP / "src/main/assets/currencies.json"))
exponents = "".join(f'm.put("{iso}", {currencies[iso]["exp"]});' for iso in ("USD", "UAH", "JPY", "BHD"))
source = """
package org.telegram.messenger;
import java.util.*;
import java.util.stream.IntStream;
import org.telegram.ui.Components.Premium.GiftPremiumBottomSheet.GiftTier;
import org.telegram.tgnet.TLRPC;
class LocaleController {
    static String formatNumber(long amount, char sep) { return Long.toString(amount); }
}
class InvoiceTest {
    TLRPC.TL_help_premiumPromo premiumPromo;
    static void check(boolean condition) { if (!condition) throw new AssertionError(); }
    static TLRPC.TL_premiumSubscriptionOption tier(String iso, long amount, int months) {
        var option = new TLRPC.TL_premiumSubscriptionOption();
        option.months = months;
        option.amount = amount;
        option.currency = iso;
        return option;
    }
    public static void main(String[] args) {
        Locale.setDefault(Locale.US);
        var b = BillingController.getInstance();
        IntStream.range(0, 400).parallel().forEach(i -> {
            check(b.formatCurrency(1234, "USD").equals("$12.34"));
            check(b.formatCurrency(1234, "BHD").endsWith("1.234"));
            check(b.formatCurrency(1234, "JPY").endsWith("1,234"));
            check(b.formatCurrency(10000, "UAH").endsWith("100.00"));
        });
        check(b.formatCurrency(200, "XTR").equals("XTR 200"));
        check(b.formatCurrency(1, "XYZ_NONE").equals("1 XYZ_NONE"));
        check(b.formatCurrency(1, null).equals("1"));
        var controller = new InvoiceTest();
        check(controller.getPremiumHintAnnualDiscount() == null);
        var promo = controller.premiumPromo = new TLRPC.TL_help_premiumPromo();
        promo.period_options.add(tier("UAH", 10000, 1));
        promo.period_options.add(tier("USD", 5000, 12));
        check(controller.getPremiumHintAnnualDiscount() == null);
        var annual = tier("UAH", 96000, 12);
        promo.period_options.add(annual);
        check(controller.getPremiumHintAnnualDiscount() == 20);
        var subscription = new SubscriptionTier(annual);
        subscription.setPricePerYearRegular(120000);
        check(subscription.getPrice() == 96000 && subscription.getPricePerMonth() == 8000);
        check(subscription.getDiscount() == 20);
        check(new SubscriptionTier(tier("USD", 100, 0)).getPricePerMonth() == 100);
        var gift = new TLRPC.TL_premiumGiftOption();
        gift.months = 3; gift.amount = 24000; gift.currency = "UAH";
        var stars = new TLRPC.TL_premiumGiftCodeOption();
        stars.amount = 250; stars.currency = "XTR";
        var giftTier = new GiftTier(gift, stars);
        giftTier.setPricePerMonthRegular(10000);
        check(giftTier.getPricePerMonth() == 8000 && giftTier.getDiscount() == 20);
        check(giftTier.getStarsPrice() == 250 && giftTier.isStarsPaymentAvailable());
        check(new GiftTier(stars, null).getPrice() == 250);
        System.out.println("PASS invoice currencies, concurrency, plan comparison, gifts and Stars");
    }
""" + block(UI / "PremiumPreviewFragment.java", "public final static class SubscriptionTier") + block(
    MSG / "MediaDataController.java", "public Integer getPremiumHintAnnualDiscount()") + "}"

with tempfile.TemporaryDirectory() as temp:
    work = Path(temp)
    (work / "InvoiceTest.java").write_text(source, encoding="utf-8")
    (work / "TLRPC.java").write_text("""
package org.telegram.tgnet;
import java.util.*;
public class TLRPC {
    public static class TL_premiumSubscriptionOption { public long amount; public int months; public String currency; }
    public static class TL_premiumGiftOption extends TL_premiumSubscriptionOption {}
    public static class TL_premiumGiftCodeOption extends TL_premiumSubscriptionOption {}
    public static class TL_help_premiumPromo { public List<TL_premiumSubscriptionOption> period_options = new ArrayList<>(); }
}
""", encoding="utf-8")
    (work / "BillingUtilities.java").write_text("""
package org.telegram.messenger.utils;
import java.util.Map;
public class BillingUtilities {
    public static void extractCurrencyExp(Map<String, Integer> m) { if (!m.isEmpty()) return;
""" + exponents + "}}", encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, MSG / "BillingController.java",
                    UI / "Components/Premium/GiftPremiumBottomSheet.java", *work.glob("*.java")], check=True)
    subprocess.run(["java", "-cp", work, "org.telegram.messenger.InvoiceTest"], check=True)
