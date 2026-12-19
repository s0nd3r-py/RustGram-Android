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

package uz.unnarsx.cherrygram.donates

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import me.s0nd3r.rustgram.presence.RemoteBadgeInfo
import me.s0nd3r.rustgram.presence.RustPresenceSync
import org.telegram.messenger.UserConfig

object DonatesManager {

    val verifiedUserIds: MutableSet<Long> = mutableSetOf()
    val verifiedUserIdsMarketplace: MutableSet<Long> = mutableSetOf()

    suspend fun startAutoRefresh(context: Context, force: Boolean = false, fromIntegrityChecker: Boolean = false) = coroutineScope {
        withContext(Dispatchers.IO) {
            try {
                for (i in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
                    val uc = UserConfig.getInstance(i)
                    if (uc.isClientActivated && uc.clientUserId > 0L) {
                        RustPresenceSync.refreshSelfBadgeAsync(i)
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun checkAllDonatedAccounts(): Boolean = RustPresenceSync.hasAnyAccountSupporterBadge()

    fun didUserDonate(userId: Long): Boolean = RustPresenceSync.hasSupporterBadge(userId)

    fun didUserDonate2(userId: Long): Boolean = RustPresenceSync.hasSupporterBadge(userId)

    /** GitHub open builds always keep all client features unlocked. */
    fun didUserDonateForFeature(): Boolean = true

    /** GitHub open builds always keep all client features unlocked. */
    fun checkAllDonatedAccountsForMarketplace(): Boolean = true

    fun didUserDonateForMarketplace(userId: Long): Boolean = RustPresenceSync.isPremiumTierBadge(userId)

    fun getSupporterBadge(userId: Long): RemoteBadgeInfo? = RustPresenceSync.getCachedBadge(userId)

    fun isUserBlocked(userId: Long): Boolean = false

    fun loadLocalTonUsdtRateSync(context: Context) {
        // Legacy Cherrygram TON rate fetch removed; support now uses Telegram Stars / Gifts / Collectible NFTs.
    }

    fun donatesCounter(type: Int): Int = 0

    fun decodeBase64Array(parts: Array<String>): String {
        val joined = parts.joinToString("")
        val decodedBytes = Base64.decode(joined, Base64.DEFAULT)
        return String(decodedBytes)
    }

}
