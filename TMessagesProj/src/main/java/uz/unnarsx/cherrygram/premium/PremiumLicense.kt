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

package uz.unnarsx.cherrygram.premium

import androidx.annotation.Keep

@Keep
object PremiumLicense {

    const val FEATURE_IOS_MESSAGE_MENU = "ios_message_menu"
    const val FEATURE_MESSAGE_FILTERS = "message_filters"
    const val FEATURE_FOLDERS_AT_BOTTOM = "folders_at_bottom"

    @JvmStatic
    fun isFeatureUnlocked(feature: String): Boolean {
        // RustGram open builds retain their existing policy: client features are unlocked.
        return true
    }

}
