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

package uz.unnarsx.cherrygram.core.configs

import android.app.Activity
import android.content.SharedPreferences
import androidx.annotation.Keep
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.analytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.MessagesController
import org.telegram.messenger.UserConfig
import uz.unnarsx.cherrygram.core.firebase.remoteConfig.RemoteConfigHelper
import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper
import uz.unnarsx.cherrygram.preferences.boolean
import uz.unnarsx.cherrygram.preferences.int
import uz.unnarsx.cherrygram.preferences.long
import uz.unnarsx.cherrygram.preferences.string

@Keep
object CherrygramFirebaseConfig: CoroutineScope by CoroutineScope(
    context = SupervisorJob() + Dispatchers.Default
) {

    private val sharedPreferences: SharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)

    // Preserve legacy stored values without exposing upstream payment identities.
    var humoCardNumber by sharedPreferences.string("CP_Humo_Card_Number", "")
    var tbankCardNumber by sharedPreferences.string("CP_TBank_Card_Number", "")

    /** SafeStars start */
    var allowSafeStars by sharedPreferences.boolean("CG_AllowSafeStarsUI1", true)
    var safe_stars_URL by sharedPreferences.string("CP_SafeStarsURL", "https://safe-stars.com/?partner=rustgram")
    var safe_stars_URL_RU by sharedPreferences.string("CP_SafeStarsURL_RU", "https://safe-stars.com/ru/?partner=rustgram")
    /** SafeStars finish */

    /** SafeSurf start */
    var allowSafeSurf by sharedPreferences.boolean("CG_AllowSafeSurfUI", true)
    var safe_surf_URL by sharedPreferences.string("CP_SafeSurfURL", "https://t.me/safe_surfbot?start=rustgram")
    /** SafeSurf finish */

    /** SafePay start */
    var allowSafePay by sharedPreferences.boolean("CG_AllowSafePayUI", true)
    var safe_pay_URL by sharedPreferences.string("CP_SafePayURL", "https://t.me/safepaycard_bot?start=rustgram")
    /** SafePay finish */

    /** Edify start */
    var allowEdify by sharedPreferences.boolean("CG_AllowEdify", true)
    var edify_URL by sharedPreferences.string("CP_EdifyURL", "https://t.me/edify_reels_bot?start=rustgram")
    /** Edify finish */

    /** AdsGram start */
    var showAdsRandomly by sharedPreferences.boolean("CG_ShowAdsRandomly", false)
    var showAdsScreenInSettings by sharedPreferences.boolean("CG_ShowAdsScreenInSettings", true)
    var showAdsInPlayStoreBuilds by sharedPreferences.boolean("CG_ShowAdsInPlayStoreBuilds", true)
    var alwaysShowAdsGramInChats by sharedPreferences.boolean("CG_AlwaysShowAdsGramInChats", false)
    /** AdsGram finish */

    /** Misc start */
    var useBrailleSpoiler by sharedPreferences.boolean("CG_UseBrailleSpoiler", false)
    var allow_CommandsListener by sharedPreferences.boolean("CG_Allow_CommandsListener", true)

    var lastRemoteConfigCheckTime by sharedPreferences.long("CG_LastRemoteConfigCheckTime", 0)

    var showProxyInSettings by sharedPreferences.boolean("CG_ShowProxyInSettings", false)
    var proxyURL by sharedPreferences.string("CP_ProxyURL", "https://t.me/proxy?server=78.17.39.137&port=443&secret=ee7ae12ad5e1268d51eccdc0d1acb595ea74656c6567612e6d65")
    /** Misc finish */

    /** Deleted Gifts start */
    var showDeletedGifts by sharedPreferences.boolean("CG_ShowDeletedGifts", false)
    var deletedGiftsConfigURL by sharedPreferences.string("CG_DeletedGiftsConfigURL", "")
    var deletedGiftsStickerPackName by sharedPreferences.string("CG_DeletedGiftsStickerPackLink", "RustGram_HiddenGifts")
    var deletedGiftsStickerPackOffset by sharedPreferences.int("CG_DeletedGiftsStickerpackOffset", 0)
    /** Deleted Gifts finish */

    fun init() {
        launch {
            FirebaseApp.initializeApp(ApplicationLoader.applicationContext)
            FirebaseCrashlytics.getInstance().isCrashlyticsCollectionEnabled = true
            Firebase.analytics.setUserProperty("rustgram_version", CGResourcesHelper.getCherryVersion())
            Firebase.analytics.setUserProperty("code_version", CGResourcesHelper.getCodeVersion())
            Firebase.analytics.setUserProperty("source_code_version", CGResourcesHelper.getSourceCodeVersion())
            /*FirebaseRemoteConfigHelper_deprecated.init()
            val success = FirebaseRemoteConfigHelper_deprecated.fetchAndActivate()
            if (success) {
                FirebaseRemoteConfigHelper_deprecated.applyConfig()
            }*/

            RemoteConfigHelper.fetchAndActivate()

            if (allowSafeStars) {
                val messagesController = MessagesController.getInstance(UserConfig.selectedAccount)

                val exceptions = messagesController.getWebBrowserExceptionsList(false)

                delay(10000)
                val inAppBrowserEnabled = messagesController.isWebBrowserInAppEnabled

                val hasSafeStarsPro = exceptions.any { it.domain.equals("safestars.pro", ignoreCase = true) }
                if (!hasSafeStarsPro) {
                    messagesController.addWebBrowserException("safestars.pro", inAppBrowserEnabled)
                }

                delay(15000)

                val hasSafeStarsCom = exceptions.any { it.domain.equals("safe-stars.com", ignoreCase = true) }
                if (!hasSafeStarsCom) {
                    messagesController.addWebBrowserException("safe-stars.com", inAppBrowserEnabled)
                }
            }

        }
    }

}
