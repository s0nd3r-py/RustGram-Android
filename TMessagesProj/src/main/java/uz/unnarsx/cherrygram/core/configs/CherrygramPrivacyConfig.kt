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
import org.telegram.messenger.ApplicationLoader
import uz.unnarsx.cherrygram.preferences.boolean

object CherrygramPrivacyConfig {

    private val sharedPreferences: SharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)

    /** Privacy start */
    var hideProxySponsor by sharedPreferences.boolean("SP_NoProxySponsor", true)
    var ghostDontReadMessages by sharedPreferences.boolean("RG_GhostDontReadMessages", false)
    var ghostDontReadStories by sharedPreferences.boolean("RG_GhostDontReadStories", false)
    var ghostDontSendTyping by sharedPreferences.boolean("RG_GhostDontSendTyping", false)
    var ghostDontSendOnline by sharedPreferences.boolean("RG_GhostDontSendOnline", false)
    var saveDeletedMessages by sharedPreferences.boolean("RG_SaveDeletedMessages", true)
    var saveDisappearingMedia by sharedPreferences.boolean("RG_SaveDisappearingMedia", false)
    var saveEditHistory by sharedPreferences.boolean("RG_SaveEditHistory", true)
    var stripUrlTrackers by sharedPreferences.boolean("RG_StripUrlTrackers", true)

    fun isGhostModeEnabled(): Boolean {
        return ghostDontReadMessages || ghostDontReadStories || ghostDontSendTyping || ghostDontSendOnline
    }

    fun setGhostModeEnabled(enabled: Boolean) {
        ghostDontReadMessages = enabled
        ghostDontReadStories = enabled
        ghostDontSendTyping = enabled
        ghostDontSendOnline = enabled
    }
    /** Privacy finish */

    /** Passcode lock start */
    var hideArchiveFromChatsList by sharedPreferences.boolean("SP_HideArchiveFromChatsList", false)
    var askBiometricsToOpenArchive by sharedPreferences.boolean("SP_AskBiometricsToOpenArchive", false)
    var askBiometricsToOpenEncrypted by sharedPreferences.boolean("SP_AskBiometricsToOpenEncrypted", false)
    var askBiometricsToOpenChat by sharedPreferences.boolean("SP_AskBiometricsToOpenChat", false)
    var askPasscodeBeforeDelete by sharedPreferences.boolean("SP_AskPinBeforeDelete", false)
    var allowSystemPasscode by sharedPreferences.boolean("SP_AllowSystemPasscode", false)
    /** Passcode lock finish */

    /** Misc **/
    var hideArchivedStories by sharedPreferences.boolean("CP_HideArchivedStories", false)
    /** Misc **/
}
