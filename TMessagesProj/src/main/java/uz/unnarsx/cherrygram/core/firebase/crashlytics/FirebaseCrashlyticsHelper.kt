/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.firebase.crashlytics

import com.google.firebase.crashlytics.FirebaseCrashlytics
import org.telegram.tgnet.TLRPC
import uz.unnarsx.cherrygram.chats.helpers.ChatsHelper2
import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper

object FirebaseCrashlyticsHelper {

    private val crashlytics: FirebaseCrashlytics
        get() = FirebaseCrashlytics.getInstance()

    fun updateUser(user: TLRPC.User?) {
        if (user == null) {
            crashlytics.setUserId("")

            crashlytics.setCustomKey("userId", "")
            crashlytics.setCustomKey("publicName", "")

            return
        }

        crashlytics.setUserId(user.id.toString())

        crashlytics.setCustomKey("userId", user.id.toString())
        crashlytics.setCustomKey(
            "publicName",
            "@${ChatsHelper2.getActiveUsername(user.id)}"
        )
        crashlytics.setCustomKey("buildDate", CGResourcesHelper.getBuildDate())
        crashlytics.setCustomKey("flavor", CGResourcesHelper.getBuildType())
    }

    fun logAsNonFatal(e: Throwable) {
        try {
            crashlytics.setCustomKey("event_type", "non_fatal")
            crashlytics.recordException(e)
        } finally {
            crashlytics.setCustomKey("event_type", "")
        }
    }

}