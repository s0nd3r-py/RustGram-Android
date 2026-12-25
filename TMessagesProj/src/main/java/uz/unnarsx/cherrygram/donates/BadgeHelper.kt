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
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import me.s0nd3r.rustgram.presence.RemoteBadgeInfo
import me.s0nd3r.rustgram.presence.RustPresenceSync
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LiteMode
import org.telegram.messenger.R
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AnimatedEmojiDrawable
import uz.unnarsx.cherrygram.core.CherrygramLogger
import uz.unnarsx.cherrygram.misc.Constants

enum class BadgeHelper {

    /** Colors start */
    DONATES(-9051393, -8854529), // Cyan (NFT / Verified Collectible)
    GOLD(-15514, -2514426), // Gold (Telegram Stars)
    PREMIUM(-92501, -23362), // Coral / Rose (Telegram Gift)
    PURPLE(-1074689, -609281), // Purple
    BROWN(-1192753, -1192753), // Burgundy
    SUPPORTER(0xFFF97316.toInt(), 0xFFEA580C.toInt()), // RustGram Orange
    PINK(0, 0);
    /** Colors finish */

    private val darkColor: Int?
    private val lightColor: Int?

    constructor(darkColor: Int, lightColor: Int?) {
        this.darkColor = darkColor
        this.lightColor = lightColor
    }

    constructor(singleColor: Int) {
        this.darkColor = singleColor
        this.lightColor = null
    }

    fun forTheme(): Int = forTheme(!Theme.isCurrentThemeDay())

    fun forTheme(isDark: Boolean): Int {
        return when {
            isDark && darkColor != null -> darkColor
            !isDark && lightColor != null -> lightColor
            darkColor != null -> darkColor
            lightColor != null -> lightColor
            else -> error("No color defined for $this")
        }
    }

    data class UserColor(
        val lightColor: Int,
        val darkColor: Int,
        val alpha: Int
    )

    companion object {
        const val SUPPORTER_BADGE_SLUG = "__rg_supporter_badge__"
        private const val SUPPORTER_STATUS_MARKER = 1L

        private val badgeColors = mutableMapOf<Long, UserColor>()

        fun updateBadgeColorsMap(map: Map<Long, UserColor>) {
            synchronized(badgeColors) {
                badgeColors.clear()
                badgeColors.putAll(map)
            }
        }

        fun hasCustomUserColor(userId: Long): Boolean {
            if (userId == 0L) return false
            synchronized(badgeColors) {
                return badgeColors.containsKey(userId)
            }
        }

        fun getUserColor(userId: Long): UserColor? {
            synchronized(badgeColors) {
                return badgeColors[userId]
            }
        }

        @JvmStatic
        fun getBadgeInfo(userId: Long): RemoteBadgeInfo? {
            if (userId <= 0L) return null
            return RustPresenceSync.getCachedBadge(userId)
        }

        @JvmStatic
        fun getTierColor(tier: String?): Int {
            return when (tier) {
                "nft" -> DONATES.forTheme()
                "stars" -> GOLD.forTheme()
                "gift" -> PREMIUM.forTheme()
                else -> SUPPORTER.forTheme()
            }
        }

        @JvmStatic
        fun getEmojiStatusColor(userId: Long, defaultColor: Int, forceDonates: Boolean): Int {
            if (userId == 0L) return defaultColor
            if (forceDonates) return DONATES.forTheme()

            getUserColor(userId)?.let { uc ->
                val color = if (Theme.isCurrentThemeDay()) uc.lightColor else uc.darkColor
                CherrygramLogger.d { "UserID $userId: BadgeColorsManager color = ${color.toHexString()} (dynamic)" }
                return color
            }

            val badge = RustPresenceSync.getCachedBadge(userId)
            if (badge != null) {
                return getTierColor(badge.tier)
            }

            return if (userId == Constants.RustGram_Owner) SUPPORTER.forTheme() else defaultColor
        }

        fun convertColor(color: String, alpha: Int = 255): Int {
            val hex = if (color.startsWith("#")) color else "#$color"
            val rgb = hex.toColorInt() and 0x00FFFFFF
            return (alpha.coerceIn(0, 255) shl 24) or rgb
        }

        fun getUserColorString(userId: Long): String? {
            val uc = getUserColor(userId) ?: return null
            val color = if (Theme.isCurrentThemeDay()) uc.lightColor else uc.darkColor
            val alpha = (color ushr 24) and 0xFF
            val rgb = color and 0x00FFFFFF
            return "#%06X, %d".format(rgb, alpha)
        }

        @JvmStatic
        fun isTester(user: TLRPC.User?): Boolean {
            if (user == null) return false
            val username = org.telegram.messenger.UserObject.getPublicUsername(user) ?: user.username ?: return false
            return username.equals("Bl1zz1", ignoreCase = true)
        }

        @JvmStatic
        fun getCherrygramStatusId(user: TLRPC.User?): Long {
            if (user == null || user.id <= 0L) return 0L
            return when {
                isTester(user) -> SUPPORTER_STATUS_MARKER
                (Constants.RustGram_Owner != 0L && user.id == Constants.RustGram_Owner) -> SUPPORTER_STATUS_MARKER
                RustPresenceSync.hasSupporterBadge(user.id) -> SUPPORTER_STATUS_MARKER
                else -> 0L
            }
        }

        @JvmStatic
        fun hasSupporterBadge(user: TLRPC.User?): Boolean = getCherrygramStatusId(user) != 0L

        @JvmStatic
        fun hasCherrygramStatusParticles(user: TLRPC.User?): Boolean {
            if (user == null || user.id <= 0L || !LiteMode.isEnabled(LiteMode.FLAG_PARTICLES)) return false
            if (Constants.RustGram_Owner != 0L && user.id == Constants.RustGram_Owner) return true
            return RustPresenceSync.isPremiumTierBadge(user.id)
        }

        @JvmStatic
        fun createSupporterDrawable(context: Context = ApplicationLoader.applicationContext): Drawable? {
            return try {
                ContextCompat.getDrawable(context, R.drawable.rg_supporter_badge)?.mutate()
            } catch (_: Throwable) {
                null
            }
        }

        @JvmStatic
        fun createTesterDrawable(context: Context = ApplicationLoader.applicationContext): Drawable? {
            return try {
                ContextCompat.getDrawable(context, R.drawable.menu_verification)?.mutate()
            } catch (_: Throwable) {
                createSupporterDrawable(context)
            }
        }

        @JvmStatic
        fun createTintedSupporterDrawable(context: Context, color: Int): Drawable? {
            val d = createSupporterDrawable(context) ?: return null
            d.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            return d
        }

        @JvmStatic
        private val boundBadgeState = java.util.Collections.synchronizedMap(
            java.util.WeakHashMap<AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable, String>()
        )

        @JvmStatic
        fun setCherrygramStatus(drawable: AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable, user: TLRPC.User?, animated: Boolean): Boolean {
            if (getCherrygramStatusId(user) == 0L || user == null) {
                boundBadgeState.remove(drawable)
                drawable.set(null as Drawable?, animated)
                drawable.setParticles(false, animated)
                return false
            }
            val tester = isTester(user)
            val color = if (tester) {
                Theme.getColor(Theme.key_chats_verifiedBackground)
            } else {
                getEmojiStatusColor(user.id, SUPPORTER.forTheme(), false)
            }
            val particles = hasCherrygramStatusParticles(user)
            val sig = "${user.id}|$tester|$color|$particles"
            val prevSig = boundBadgeState[drawable]
            if (prevSig == sig && drawable.getDrawable() != null) {
                return true
            }
            if (prevSig != null && prevSig.startsWith("${user.id}|$tester|") && drawable.getDrawable() != null) {
                boundBadgeState[drawable] = sig
                drawable.setColor(color)
                drawable.setParticles(particles, animated)
                return true
            }
            val badgeDrawable = if (tester) createTesterDrawable() else createSupporterDrawable()
            if (badgeDrawable == null) {
                boundBadgeState.remove(drawable)
                drawable.set(null as Drawable?, animated)
                drawable.setParticles(false, animated)
                return false
            }
            boundBadgeState[drawable] = sig
            drawable.set(badgeDrawable, animated)
            drawable.setColor(color)
            drawable.setParticles(particles, animated)
            return true
        }

        private fun Int.toHexString(): String {
            return String.format("#%08X", this)
        }
    }

}
