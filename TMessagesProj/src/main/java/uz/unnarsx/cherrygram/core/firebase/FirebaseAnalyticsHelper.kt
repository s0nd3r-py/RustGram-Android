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

package uz.unnarsx.cherrygram.core.firebase

import android.content.Context
import android.os.Bundle

/**
 * No-op analytics stub. RustGram GitHub builds do not send CherryGram or Play telemetry.
 */
object FirebaseAnalyticsHelper {

    fun init(context: Context) {
        // Intentionally disabled.
    }

    fun onPrivacyConfigChanged(isEnabled: Boolean) {
        // Intentionally disabled.
    }

    fun trackEventWithEmptyBundle(eventName: String) {
        // Intentionally disabled.
    }

    fun trackEvent(eventName: String, bundle: Bundle) {
        // Intentionally disabled.
    }

}
