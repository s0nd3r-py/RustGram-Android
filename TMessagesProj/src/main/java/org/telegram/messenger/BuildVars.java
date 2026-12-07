/*
 * This is the source code of Telegram for Android v. 7.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2020.
 */

package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.Extra;
import uz.unnarsx.cherrygram.misc.Constants;

import com.android.billingclient.api.ProductDetails;

import org.telegram.tgnet.ConnectionsManager;

import java.util.Objects;

public class BuildVars {

    public static boolean DEBUG_VERSION = BuildConfig.DEBUG_VERSION;
    public static boolean LOGS_ENABLED = BuildConfig.DEBUG_VERSION;
    public static boolean DEBUG_PRIVATE_VERSION = BuildConfig.DEBUG_PRIVATE_VERSION;
    public static boolean USE_CLOUD_STRINGS = true;
    public static boolean CHECK_UPDATES = true;
    public static boolean NO_SCOPED_STORAGE = Build.VERSION.SDK_INT <= 29;
    public static String BUILD_VERSION_STRING = BuildConfig.BUILD_VERSION_STRING;

    public static int APP_ID = BuildConfig.TELEGRAM_APP_ID;
    public static String APP_HASH = BuildConfig.TELEGRAM_APP_HASH;

    // SafetyNet key for Google Identity SDK, set it to empty to disable
    public static String SAFETYNET_KEY = "";
    public static String PLAYSTORE_APP_URL = "https://play.google.com/store/apps/details?id=org.telegram.messenger";
    public static String HUAWEI_STORE_URL = "https://appgallery.huawei.com/app/C101184875";
    public static String GOOGLE_AUTH_CLIENT_ID = "119732785963-ooptebss6v859a1ojsqn05j6oejon5ug.apps.googleusercontent.com";

    public static String HUAWEI_APP_ID = "106911607";

    // You can use this flag to disable Google Play Billing (If you're making fork and want it to be in Google Play)
    public static boolean IS_BILLING_UNAVAILABLE = /*CherrygramCoreConfig.isPlayStoreBuild()*/ false;

    // works only on official app ids, disable on your forks
    public static boolean SUPPORTS_PASSKEYS = Build.VERSION.SDK_INT >= 34;
    // the second main tab: News, or Contacts as before them

    public static boolean SUPPORTS_FPNV = true;
    public static final String RUSTGRAM_WORKER_URL = "https://rustgram-sync.sonderdaniil824-878.workers.dev";

    static {
        String envAppId = System.getenv("TELEGRAM_APP_ID");
        if (envAppId != null && !envAppId.trim().isEmpty()) {
            try {
                APP_ID = Integer.parseInt(envAppId.trim());
            } catch (NumberFormatException ignored) {
            }
        } else {
            APP_ID = BuildConfig.TELEGRAM_APP_ID > 0 ? BuildConfig.TELEGRAM_APP_ID : Extra.INSTANCE.getAppID();
        }
        String envAppHash = System.getenv("TELEGRAM_APP_HASH");
        if (envAppHash != null && !envAppHash.trim().isEmpty()) {
            APP_HASH = envAppHash.trim();
        } else {
            APP_HASH = (BuildConfig.TELEGRAM_APP_HASH != null && !BuildConfig.TELEGRAM_APP_HASH.isEmpty()) ? BuildConfig.TELEGRAM_APP_HASH : Extra.INSTANCE.getAppHash();
        }
        if (APP_ID <= 0 || APP_ID == 33113944) {
            APP_ID = 4;
            APP_HASH = "014b35b6184100b085b0d0572f9b5103";
        }
        PLAYSTORE_APP_URL = Constants.UPDATE_APP_URL;
        HUAWEI_STORE_URL = Constants.UPDATE_APP_URL;

        if (ApplicationLoader.applicationContext != null) {
            SharedPreferences sharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
            LOGS_ENABLED = DEBUG_VERSION || sharedPreferences.getBoolean("logsEnabled", DEBUG_VERSION);
            if (LOGS_ENABLED) {
                final Thread.UncaughtExceptionHandler pastHandler = Thread.getDefaultUncaughtExceptionHandler();
                Thread.setDefaultUncaughtExceptionHandler((thread, exception) -> {
                    FileLog.fatal(exception, false);
                    if (pastHandler != null) {
                        pastHandler.uncaughtException(thread, exception);
                    }
                });
            }
        }
    }

    public static boolean useInvoiceBilling() {
        return BillingController.billingClientEmpty || DEBUG_VERSION && false || ApplicationLoader.isStandaloneBuild() || isBetaApp() && false || isHuaweiStoreApp() || hasDirectCurrency();
    }

    private static boolean hasDirectCurrency() {
        if (!BillingController.getInstance().isReady() || BillingController.PREMIUM_PRODUCT_DETAILS == null) {
            return false;
        }
        for (ProductDetails.SubscriptionOfferDetails offerDetails : BillingController.PREMIUM_PRODUCT_DETAILS.getSubscriptionOfferDetails()) {
            for (ProductDetails.PricingPhase phase : offerDetails.getPricingPhases().getPricingPhaseList()) {
                for (String cur : MessagesController.getInstance(UserConfig.selectedAccount).directPaymentsCurrency) {
                    if (Objects.equals(phase.getPriceCurrencyCode(), cur)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

//    private static Boolean betaApp;
    public static boolean isBetaApp() {
        /*if (betaApp == null) {
            betaApp = ApplicationLoader.applicationContext != null && "org.telegram.messenger.beta".equals(ApplicationLoader.applicationContext.getPackageName());
        }
        return betaApp;*/
        return CherrygramCoreConfig.isStandaloneBetaBuild();
    }


    public static boolean isHuaweiStoreApp() {
        return ApplicationLoader.isHuaweiStoreBuild();
    }

    public static String getSmsHash() {
//        return ApplicationLoader.isStandaloneBuild() ? "w0lkcmTZkKh" : (DEBUG_VERSION ? "O2P2z+/jBpJ" : "oLeq9AcOZkT");
        return Extra.SMS_HASH;
    }
}
