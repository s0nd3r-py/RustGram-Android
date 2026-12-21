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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.telegram.messenger.ApplicationLoader
import uz.unnarsx.cherrygram.core.firebase.remoteConfig.RemoteConfigHelper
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

    /** Legacy partner flags kept disabled for RustGram builds. */
    var allowSafeStars by sharedPreferences.boolean("CG_AllowSafeStarsUI1", false)
    var safe_stars_URL by sharedPreferences.string("CP_SafeStarsURL", "")
    var safe_stars_URL_RU by sharedPreferences.string("CP_SafeStarsURL_RU", "")

    var allowSafeSurf by sharedPreferences.boolean("CG_AllowSafeSurfUI", false)
    var safe_surf_URL by sharedPreferences.string("CP_SafeSurfURL", "")

    var allowSafePay by sharedPreferences.boolean("CG_AllowSafePayUI", false)
    var safe_pay_URL by sharedPreferences.string("CP_SafePayURL", "")

    var allowEdify by sharedPreferences.boolean("CG_AllowEdify", false)
    var edify_URL by sharedPreferences.string("CP_EdifyURL", "")

    /** Third-party ad flags kept disabled for RustGram builds. */
    var showAdsRandomly by sharedPreferences.boolean("CG_ShowAdsRandomly", false)
    var showAdsScreenInSettings by sharedPreferences.boolean("CG_ShowAdsScreenInSettings", false)
    var showAdsInPlayStoreBuilds by sharedPreferences.boolean("CG_ShowAdsInPlayStoreBuilds", false)
    var alwaysShowAdsGramInChats by sharedPreferences.boolean("CG_AlwaysShowAdsGramInChats", false)

    /** Misc start */
    var useBrailleSpoiler by sharedPreferences.boolean("CG_UseBrailleSpoiler", false)
    var allow_CommandsListener by sharedPreferences.boolean("CG_Allow_CommandsListener", true)

    var lastRemoteConfigCheckTime by sharedPreferences.long("CG_LastRemoteConfigCheckTime", 0)

    var showProxyInSettings by sharedPreferences.boolean("CG_ShowProxyInSettings", false)
    var proxyURL by sharedPreferences.string("CP_ProxyURL", "")
    /** Misc finish */

    /** Deleted Gifts start */
    var showDeletedGifts by sharedPreferences.boolean("CG_ShowDeletedGifts", false)
    var deletedGiftsConfigURL by sharedPreferences.string("CG_DeletedGiftsConfigURL", "")
    var deletedGiftsStickerPackName by sharedPreferences.string("CG_DeletedGiftsStickerPackLink", "RustGram_HiddenGifts")
    var deletedGiftsStickerPackOffset by sharedPreferences.int("CG_DeletedGiftsStickerpackOffset", 0)
    /** Deleted Gifts finish */

    fun init() {
        // Keep legacy remote-config keys off in GitHub builds.
        allowSafeStars = false
        allowSafeSurf = false
        allowSafePay = false
        allowEdify = false
        showAdsRandomly = false
        showAdsScreenInSettings = false
        showAdsInPlayStoreBuilds = false
        alwaysShowAdsGramInChats = false
        launch {
            RemoteConfigHelper.fetchAndActivate()
        }
    }

}
