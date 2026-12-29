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
import me.s0nd3r.rustgram.cosmetics.UserCosmetics
import me.s0nd3r.rustgram.presence.RustPresenceSync
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import android.content.SharedPreferences
import org.telegram.messenger.AccountInstance
import me.s0nd3r.rustgram.design.InterfaceStyle
import me.s0nd3r.rustgram.core.RustFontController
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.SharedConfig
import org.telegram.messenger.UserConfig
import uz.unnarsx.cherrygram.core.icons.icon_replaces.BaseIconReplace
import uz.unnarsx.cherrygram.core.icons.IconPackResolver
import uz.unnarsx.cherrygram.core.icons.icon_replaces.NoIconReplace
import uz.unnarsx.cherrygram.core.icons.icon_replaces.SolarIconReplace
import uz.unnarsx.cherrygram.donates.DonatesManager
import uz.unnarsx.cherrygram.donates.DonatesManager.verifiedUserIds
import uz.unnarsx.cherrygram.preferences.boolean
import uz.unnarsx.cherrygram.preferences.float
import uz.unnarsx.cherrygram.preferences.int
import uz.unnarsx.cherrygram.preferences.long
import uz.unnarsx.cherrygram.preferences.string

object CherrygramAppearanceConfig {

    private val sharedPreferences: SharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)

    private fun activeAccountUid(): Long {
        val account = UserConfig.selectedAccount
        val uid = UserConfig.getInstance(account).getClientUserId()
        if (uid > 0L && account == 0) {
            migrateLegacyBannerKeysIfNeeded(uid)
        }
        return uid
    }

    private fun scopedKey(base: String): String {
        val uid = activeAccountUid()
        return if (uid > 0L) "${base}_u$uid" else base
    }

    /** Capture once before queueing work; this view never consults selectedAccount. */
    fun forOwnerUid(ownerUid: Long): OwnerPreferences {
        require(ownerUid > 0L)
        if (UserConfig.getInstance(0).getClientUserId() == ownerUid) {
            migrateLegacyBannerKeysIfNeeded(ownerUid)
        }
        return OwnerPreferences(ownerUid)
    }

    private const val SHARE_APPROVAL = "RG_PresenceApproval_v2"
    private const val SHARE_CLEAR = "RG_PresenceClear_v2"
    private const val PET_APPROVAL = "RG_PetRealtimeApproval_v2"
    private const val BANNER_APPROVAL = "RG_BannerAutoApproval_v2"
    private const val AUTO_GRADIENT = "RG_BannerAutoGradient_v2"
    private const val PUBLISHED_GRADIENT = "RG_BannerAutoPublished_v2"

    // A server edit applies to every account. Do not reactivate approvals by switching back.
    fun revokePublishingApprovals(newOrigin: String? = null, petsOnly: Boolean = false) {
        synchronized(sharedPreferences) {
            val editor = sharedPreferences.edit()
            if (newOrigin != null) editor.putString("RG_WorkerUrl_v1", newOrigin)
            for ((key, value) in sharedPreferences.all) {
                when {
                    key.startsWith("${PET_APPROVAL}_u") -> editor.putString(key, null)
                    petsOnly -> continue
                    key.startsWith("${SHARE_APPROVAL}_u") -> {
                        if (newOrigin == null && value is String) {
                            editor.putString(SHARE_CLEAR + key.removePrefix(SHARE_APPROVAL), value)
                        }
                        editor.putString(key, null)
                    }
                    key.startsWith("${SHARE_CLEAR}_u") && newOrigin != null -> editor.putString(key, null)
                    key.startsWith("${BANNER_APPROVAL}_u") || key.startsWith("${PUBLISHED_GRADIENT}_u") -> editor.putString(key, null)
                }
            }
            editor.apply()
        }
    }

    class OwnerPreferences internal constructor(val ownerUid: Long) {
        private fun scopedKey(base: String) = "${base}_u$ownerUid"

        fun localCosmetics(): UserCosmetics? {
            val font = sharedPreferences.getString(scopedKey("RG_NickFont_v1"), null)
            val effect = sharedPreferences.getString(scopedKey("RG_BannerEffect_v1"), null)
            val color = sharedPreferences.getString(scopedKey("RG_NickColor1_v1"), null)
            val shape = sharedPreferences.getString(scopedKey("RG_MyAvatarShape_v1"), null)
            if (font == null && effect == null && color == null && shape == null) return null
            return UserCosmetics(
                uid = ownerUid,
                font = font ?: "default",
                color = color.orEmpty(),
                color2 = sharedPreferences.getString(scopedKey("RG_NickColor2_v1"), null).orEmpty(),
                avatarShape = shape ?: RustAvatarShapeHelper.shapeKeyFromId(avatarShape),
                bannerEffect = effect ?: "none"
            )
        }

        fun saveLocalCosmetics(value: UserCosmetics?) {
            require(value == null || value.uid == ownerUid)
            // A null value clears the draft once the server has confirmed publication.
            sharedPreferences.edit()
                .putString(scopedKey("RG_NickFont_v1"), value?.font)
                .putString(scopedKey("RG_NickColor1_v1"), value?.color)
                .putString(scopedKey("RG_NickColor2_v1"), value?.color2)
                .putString(scopedKey("RG_MyAvatarShape_v1"), value?.avatarShape)
                .putString(scopedKey("RG_BannerEffect_v1"), value?.bannerEffect)
                .apply()
        }

        // Per-account Pixel Pet selection (belongs to Telegram account, synced to Cloudflare Worker).
        var selectedPetId: String
            get() = sharedPreferences.getString(scopedKey("RG_SelectedPetId_v1"), "clawd")
                ?.takeIf { it.isNotBlank() } ?: "clawd"
            set(value) = sharedPreferences.edit().putString(scopedKey("RG_SelectedPetId_v1"), value).apply()

        var accountPetEnabled: Boolean
            get() = sharedPreferences.getBoolean(scopedKey("RG_AccountPetEnabled_v1"), true)
            set(value) = sharedPreferences.edit().putBoolean(scopedKey("RG_AccountPetEnabled_v1"), value).apply()

        var petServerVersion: Int
            get() = sharedPreferences.getInt(scopedKey("RG_PetServerVersion_v1"), 0)
            set(value) = sharedPreferences.edit().putInt(scopedKey("RG_PetServerVersion_v1"), value).apply()

        var petUpdatedAt: Long
            get() = sharedPreferences.getLong(scopedKey("RG_PetUpdatedAt_v1"), 0L)
            set(value) = sharedPreferences.edit().putLong(scopedKey("RG_PetUpdatedAt_v1"), value).apply()

        var petSyncPending: Boolean
            get() = sharedPreferences.getBoolean(scopedKey("RG_PetSyncPending_v1"), false)
            set(value) = sharedPreferences.edit().putBoolean(scopedKey("RG_PetSyncPending_v1"), value).apply()

        var petSyncedOrigin: String
            get() = sharedPreferences.getString(scopedKey("RG_PetSyncedOrigin_v1"), "").orEmpty()
            set(value) = sharedPreferences.edit().putString(scopedKey("RG_PetSyncedOrigin_v1"), value).apply()

        // Old boolean toggles are deliberately insufficient. Approval names a specific HTTPS
        // origin and the Telegram user who accepted it. Neither is restored from a preset.
        private fun approved(key: String, origin: String): Boolean =
            origin.isNotEmpty() && sharedPreferences.getString(scopedKey(key), null) == origin

        private fun approve(key: String, origin: String?) {
            synchronized(sharedPreferences) {
                if (origin != null && (origin.isEmpty() || origin != RustPresenceSync.getWorkerUrl())) return
                val editor = sharedPreferences.edit().putString(scopedKey(key), origin)
                if (key == BANNER_APPROVAL) editor.putString(scopedKey(PUBLISHED_GRADIENT), null)
                if (key == SHARE_APPROVAL) {
                    if (origin != null) editor.putString(scopedKey(SHARE_CLEAR), null)
                    else {
                        val previous = sharedPreferences.getString(scopedKey(SHARE_APPROVAL), null)
                        if (previous != null) editor.putString(scopedKey(SHARE_CLEAR), previous)
                        editor.putBoolean(scopedKey("RG_SharePresence_v1"), false)
                    }
                }
                editor.apply()
            }
        }

        val sharePresenceEnabled: Boolean
            get() = approved(SHARE_APPROVAL, RustPresenceSync.getWorkerUrl())
        fun approvePresence(origin: String?) = approve(SHARE_APPROVAL, origin)

        val petRealtimeSync: Boolean
            get() = approved(PET_APPROVAL, RustPresenceSync.getWorkerUrl())
        fun approvePetSync(origin: String?) = approve(PET_APPROVAL, origin)

        fun approveAutoBanner(origin: String?) = approve(BANNER_APPROVAL, origin)
        fun canPublishAutoBanner(origin: String): Boolean = approved(BANNER_APPROVAL, origin)

        // Keep the avatar-derived colors separate from a saved image's palette. Store both
        // endpoints together so a reader never sees a mixture of two successive avatars.
        val autoBannerGradient: String?
            get() = sharedPreferences.getString(scopedKey(AUTO_GRADIENT), null)

        internal fun updateAutoGradient(colors: String) {
            if (autoBannerGradient != colors) {
                sharedPreferences.edit().putString(scopedKey(AUTO_GRADIENT), colors).apply()
            }
        }

        internal fun needsAutoBannerSync(origin: String, colors: String): Boolean =
            canPublishAutoBanner(origin) && autoBannerGradient == colors &&
                sharedPreferences.getString(scopedKey(PUBLISHED_GRADIENT), null) != "$origin|$colors"

        internal fun markAutoBannerSynced(origin: String, colors: String) {
            synchronized(sharedPreferences) {
                if (profileBannerMode == BANNER_MODE_AUTO && needsAutoBannerSync(origin, colors)) {
                    sharedPreferences.edit().putString(scopedKey(PUBLISHED_GRADIENT), "$origin|$colors").apply()
                }
            }
        }

        fun canPublishPresence(kind: String, origin: String): Boolean {
            if (!approved(SHARE_APPROVAL, origin)) return kind == "none" && approved(SHARE_CLEAR, origin)
            return when (kind) {
                "voice" -> presenceShareVoice
                "game" -> presenceShareGames
                "music" -> presenceShareMusic
                "none" -> true
                else -> false
            }
        }

        fun finishPresenceClear(origin: String) {
            synchronized(sharedPreferences) {
                if (approved(SHARE_CLEAR, origin)) sharedPreferences.edit().putString(scopedKey(SHARE_CLEAR), null).apply()
            }
        }

        var showOtherBannersEnabled: Boolean
            get() = sharedPreferences.getBoolean(scopedKey("RG_ShowOtherBanners_v1"), true)
            set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_ShowOtherBanners_v1"), v).apply()

        var presenceShareVoice: Boolean
            get() = sharedPreferences.getBoolean(scopedKey("RG_PresenceVoice_v1"), true)
            set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_PresenceVoice_v1"), v).apply()

        var presenceShareGames: Boolean
            get() = sharedPreferences.getBoolean(scopedKey("RG_PresenceGames_v1"), false)
            set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_PresenceGames_v1"), v).apply()

        var presenceShareMusic: Boolean
            get() = sharedPreferences.getBoolean(scopedKey("RG_PresenceMusic_v1"), false)
            set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_PresenceMusic_v1"), v).apply()

        var presenceExcludedGames: String
            get() = sharedPreferences.getString(scopedKey("RG_PresenceExcludedGames_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_PresenceExcludedGames_v1"), v).apply()

        var presenceExcludedMusic: String
            get() = sharedPreferences.getString(scopedKey("RG_PresenceExcludedMusic_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_PresenceExcludedMusic_v1"), v).apply()

        var cachedWorkerTokenUid: String
            get() = sharedPreferences.getString(scopedKey("RG_WorkerTokUid_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_WorkerTokUid_v1"), v).apply()
        var cachedWorkerSessionToken: String
            get() = sharedPreferences.getString(scopedKey("RG_WorkerToken_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_WorkerToken_v1"), v).apply()
        fun workerToken(origin: String): String = synchronized(sharedPreferences) {
            val savedOrigin = sharedPreferences.getString(scopedKey("RG_WorkerOrigin_v2"), "")
            if (origin.isNotEmpty() && savedOrigin == origin && cachedWorkerTokenUid == ownerUid.toString()) {
                cachedWorkerSessionToken
            } else ""
        }

        fun clearRejectedToken(origin: String, token: String) = synchronized(sharedPreferences) {
            if (workerToken(origin) == token) saveWorkerToken("", "")
        }

        fun saveWorkerToken(origin: String, token: String) = synchronized(sharedPreferences) {
            sharedPreferences.edit()
                .putString(scopedKey("RG_WorkerOrigin_v2"), if (token.isEmpty()) "" else origin)
                .putString(scopedKey("RG_WorkerTokUid_v1"), if (token.isEmpty()) "" else ownerUid.toString())
                .putString(scopedKey("RG_WorkerToken_v1"), token)
                .apply()
        }

        /** Runs on the banner transport queue. Retire the old source only after
         * the entire replacement is durable and no other account references it. */
        internal fun replaceCustomBanner(
            version: String, path: String, preview: String, gradient1: String, gradient2: String,
            scale: Float, offsetX: Float, offsetY: Float
        ): String? {
            val previous = bannerLocalCachePath
            val committed = sharedPreferences.edit()
                .putString(scopedKey("RG_BannerGrad1_v1"), gradient1)
                .putString(scopedKey("RG_BannerGrad2_v1"), gradient2)
                .putString(scopedKey("RG_BannerImageVer_v1"), version)
                .putString(scopedKey("RG_BannerPreviewB64_v1"), preview)
                .putString(scopedKey("RG_BannerLocalPath_v1"), path)
                .putFloat(scopedKey("RG_BannerScale_v1"), scale)
                .putFloat(scopedKey("RG_BannerOffsetX_v1"), offsetX)
                .putFloat(scopedKey("RG_BannerOffsetY_v1"), offsetY)
                .putString(scopedKey(BANNER_APPROVAL), null)
                .putString(scopedKey(PUBLISHED_GRADIENT), null)
                .putInt(scopedKey("RG_BannerMode_v1"), BANNER_MODE_CUSTOM)
                .commit()
            if (!committed || previous.isEmpty() || previous == path) return null
            return if (sharedPreferences.all.values.any { it == previous }) null else previous
        }

        var profileBannerMode: Int
            get() = sharedPreferences.getInt(scopedKey("RG_BannerMode_v1"), BANNER_MODE_AUTO)
            set(v) = sharedPreferences.edit().putInt(scopedKey("RG_BannerMode_v1"), v).apply()
        var bannerGradientHex1: String
            get() = sharedPreferences.getString(scopedKey("RG_BannerGrad1_v1"), "#2C6FB8") ?: "#2C6FB8"
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerGrad1_v1"), v).apply()
        var bannerGradientHex2: String
            get() = sharedPreferences.getString(scopedKey("RG_BannerGrad2_v1"), "#163B66") ?: "#163B66"
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerGrad2_v1"), v).apply()
        var bannerPreviewB64: String
            get() = sharedPreferences.getString(scopedKey("RG_BannerPreviewB64_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerPreviewB64_v1"), v).apply()
        var bannerLocalCachePath: String
            get() = sharedPreferences.getString(scopedKey("RG_BannerLocalPath_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerLocalPath_v1"), v).apply()
        var bannerImageVersion: String
            get() = sharedPreferences.getString(scopedKey("RG_BannerImageVer_v1"), "") ?: ""
            set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerImageVer_v1"), v).apply()
        var bannerScale: Float
            get() = getFloatSafe(scopedKey("RG_BannerScale_v1"), 1.0f)
            set(v) = sharedPreferences.edit().putFloat(scopedKey("RG_BannerScale_v1"), v).apply()
        var bannerOffsetX: Float
            get() = getFloatSafe(scopedKey("RG_BannerOffsetX_v1"), 0.0f)
            set(v) = sharedPreferences.edit().putFloat(scopedKey("RG_BannerOffsetX_v1"), v).apply()
        var bannerOffsetY: Float
            get() = getFloatSafe(scopedKey("RG_BannerOffsetY_v1"), 0.0f)
            set(v) = sharedPreferences.edit().putFloat(scopedKey("RG_BannerOffsetY_v1"), v).apply()
    }

    private fun getFloatSafe(key: String, defaultValue: Float): Float {
        return try {
            sharedPreferences.getFloat(key, defaultValue)
        } catch (_: ClassCastException) {
            val raw = sharedPreferences.all[key]
            val parsed = when (raw) {
                is Number -> raw.toFloat()
                is String -> raw.toFloatOrNull() ?: defaultValue
                else -> defaultValue
            }
            sharedPreferences.edit().putFloat(key, parsed).apply()
            parsed
        }
    }

    @Volatile
    private var migratedBannerUid: Long = 0L
    @Volatile
    private var migratedBannerGen: Int = -1

    private fun migrateLegacyBannerKeysIfNeeded(uid: Long) {
        if (uid <= 0L) return
        val gen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
        if (migratedBannerUid == uid && migratedBannerGen == gen &&
            sharedPreferences.contains("RG_LegacyBannerOwnerUid_v1")) return
        migrateLegacyBannerKeysLocked(uid, gen)
    }

    @Synchronized
    private fun migrateLegacyBannerKeysLocked(uid: Long, gen: Int) {
        if (migratedBannerUid == uid && migratedBannerGen == gen &&
            sharedPreferences.contains("RG_LegacyBannerOwnerUid_v1")) return
        // The unscoped legacy set belongs to one historical account, not every
        // future occupant of slot 0. Persist the claim together with the copy.
        val ownerKey = "RG_LegacyBannerOwnerUid_v1"
        val flag = "RG_AcctScopedMigrated_v1_u$uid"
        val ownerMissing = !sharedPreferences.contains(ownerKey)
        val ownerUid = if (!ownerMissing) {
            sharedPreferences.getLong(ownerKey, -1L)
        } else {
            val historicalOwners = sharedPreferences.all.asSequence()
                .filter { (key, value) -> key.startsWith("RG_AcctScopedMigrated_v1_u") && value == true }
                .mapNotNull { (key, _) -> key.removePrefix("RG_AcctScopedMigrated_v1_u").toLongOrNull()?.takeIf { it > 0L } }
                .toSet()
            when (historicalOwners.size) {
                0 -> uid
                1 -> historicalOwners.first()
                else -> -1L // Ambiguous history: retain legacy bytes without copying.
            }
        }
        val needMigrate = ownerUid == uid && !sharedPreferences.getBoolean(flag, false)
        if (!ownerMissing && !needMigrate) {
            migratedBannerUid = uid
            migratedBannerGen = gen
            return
        }
        val writer = sharedPreferences.edit()
        if (ownerMissing) {
            writer.putLong(ownerKey, ownerUid)
        }
        if (!needMigrate) {
            writer.apply()
            migratedBannerUid = uid
            migratedBannerGen = gen
            return
        }
        writer.putBoolean(flag, true)
        val keys = arrayOf(
            "RG_WorkerTokUid_v1", "RG_WorkerToken_v1",
            "RG_BannerMode_v1", "RG_BannerGrad1_v1", "RG_BannerGrad2_v1",
            "RG_BannerTgDocId_v1", "RG_BannerTgHash_v1", "RG_BannerTgRef_v1",
            "RG_BannerTgDc_v1", "RG_BannerTgSize_v1", "RG_BannerPreviewB64_v1",
            "RG_BannerSvcMsgId_v1", "RG_BannerLocalPath_v1", "RG_BannerImageVer_v1",
            "RG_BannerScale_v1", "RG_BannerOffsetX_v1", "RG_BannerOffsetY_v1",
            "RG_SharePresence_v1", "RG_ShowOtherBanners_v1",
            "RG_PresenceVoice_v1", "RG_PresenceGames_v1", "RG_PresenceMusic_v1",
            "RG_PresenceExcludedGames_v1", "RG_PresenceExcludedMusic_v1"
        )
        for (k in keys) {
            val target = "${k}_u$uid"
            if (!sharedPreferences.contains(target) && sharedPreferences.contains(k)) {
                when (val v = sharedPreferences.all[k]) {
                    is String -> writer.putString(target, v)
                    is Int -> writer.putInt(target, v)
                    is Long -> writer.putLong(target, v)
                    is Float -> writer.putFloat(target, v)
                    is Boolean -> writer.putBoolean(target, v)
                }
            }
        }
        writer.apply()
        migratedBannerUid = uid
        migratedBannerGen = gen
    }

    /** Header start */
    var centerTitle: Boolean
        get() = sharedPreferences.getBoolean("AP_CenterTitle", !InterfaceStyle.isModern())
        set(value) = sharedPreferences.edit().putBoolean("AP_CenterTitle", value).apply()
    var hideSearchFiled by sharedPreferences.boolean("AP_HideSearchField", true)
    var drawSnowInActionBar by sharedPreferences.boolean("AP_DrawSnowInActionBar_v2", true)
    /** Header finish */

    /** Appearance start */
    var iconBasedSplash by sharedPreferences.boolean("RG_IconBasedSplash_v1", true)
    private const val LAUNCHER_ICON_KEY = "RG_LauncherIconKey_v1"
    var selectedLauncherIconKey by sharedPreferences.string(LAUNCHER_ICON_KEY, "")

    fun saveLauncherIconKey(key: String): Boolean {
        val previous = selectedLauncherIconKey
        if (key == previous) return true
        if (sharedPreferences.edit().putString(LAUNCHER_ICON_KEY, key).commit()) return true
        // A failed commit still updates SharedPreferences' in-memory map.
        sharedPreferences.edit().putString(LAUNCHER_ICON_KEY, previous).apply()
        return false
    }

    var appIconSeason by sharedPreferences.string("AP_AppIconSeason", "")
    var appIconBeforeSeason by sharedPreferences.string("AP_AppIconBeforeSeason", "")

    const val ICON_REPLACE_NONE = 0
    const val ICON_REPLACE_SOLAR = 1
    const val ICON_REPLACE_MATERIAL_ROUNDED = 2
    const val ICON_REPLACE_MATERIAL_FILLED = 3

    var iconReplacement by sharedPreferences.int("AP_Icon_Replacements1", ICON_REPLACE_SOLAR)
    fun getCurrentIconPack(): BaseIconReplace {
        return when (iconReplacement) {
            ICON_REPLACE_SOLAR -> SolarIconReplace()
            ICON_REPLACE_MATERIAL_ROUNDED -> IconPackResolver.material(filled = false)
            ICON_REPLACE_MATERIAL_FILLED -> IconPackResolver.material(filled = true)
            else -> NoIconReplace()
        }
    }

    var oneUI_SwitchStyle: Boolean
        get() = sharedPreferences.getBoolean("AP_OneUI_SwitchStyle_v2", InterfaceStyle.isMiuix())
        set(value) = sharedPreferences.edit().putBoolean("AP_OneUI_SwitchStyle_v2", value).apply()
    @Volatile private var cachedDisableDividers: Boolean = false
    @Volatile private var cachedDisableDividersGen: Int = -1
    @Volatile private var cachedDisableDividersStyle: Int = -1
    var disableDividers: Boolean
        get() {
            val gen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
            val style = InterfaceStyle.current()
            val cachedStyle = cachedDisableDividersStyle
            if (cachedDisableDividersGen == gen && (cachedStyle == -2 || cachedStyle == style)) {
                return cachedDisableDividers
            }
            val v = sharedPreferences.getBoolean("AP_DisableDividers_v2", InterfaceStyle.isMiuix())
            cachedDisableDividers = v
            cachedDisableDividersStyle = style
            cachedDisableDividersGen = gen
            return v
        }
        set(value) {
            cachedDisableDividers = value
            cachedDisableDividersStyle = -2
            cachedDisableDividersGen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
            sharedPreferences.edit().putBoolean("AP_DisableDividers_v2", value).apply()
        }

    const val GLARE_EFFECTS_DISABLE = 0
    const val GLARE_EFFECTS_DEFAULT = 1
    const val GLARE_EFFECTS_STROKE = 2
    @Volatile private var cachedGlareEffectsType: Int = GLARE_EFFECTS_DEFAULT
    @Volatile private var cachedGlareEffectsTypeGen: Int = -1
    @Volatile private var cachedGlareEffectsTypeStyle: Int = -1
    var glareEffectsType: Int
        get() {
            val gen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
            val style = InterfaceStyle.current()
            val cachedStyle = cachedGlareEffectsTypeStyle
            if (cachedGlareEffectsTypeGen == gen && (cachedStyle == -2 || cachedStyle == style)) {
                return cachedGlareEffectsType
            }
            val v = sharedPreferences.getInt("AP_GlareEffect",
                if (InterfaceStyle.isModern()) GLARE_EFFECTS_DISABLE else GLARE_EFFECTS_DEFAULT)
            cachedGlareEffectsType = v
            cachedGlareEffectsTypeStyle = style
            cachedGlareEffectsTypeGen = gen
            return v
        }
        set(value) {
            cachedGlareEffectsType = value
            cachedGlareEffectsTypeStyle = -2
            cachedGlareEffectsTypeGen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
            sharedPreferences.edit().putInt("AP_GlareEffect", value).apply()
        }

    const val UI_STYLE_DEFAULT = 0
    const val UI_STYLE_MIUIX = 1
    const val UI_STYLE_AIOS = 2
    const val UI_STYLE_MATERIAL3 = 3
    var uiStyle by sharedPreferences.int("RG_UiStyle_v2", UI_STYLE_AIOS)
    // Build 224 stored one global choice. Keep that choice as a read-only fallback for
    // each style until the user edits that style. A style switch never writes a palette.
    private val paletteStyle get() = when (val style = uiStyle) {
        UI_STYLE_DEFAULT, UI_STYLE_MIUIX, UI_STYLE_MATERIAL3 -> style
        else -> UI_STYLE_AIOS
    }
    val colorSchemeId: String get() {
        val style = paletteStyle
        sharedPreferences.getString("RG_Palette_v1_$style", null)?.let { return it }
        val legacy = sharedPreferences.getString("RG_ColorSchemeId_v2", null) ?: "rust_auto"
        return if (style == UI_STYLE_MATERIAL3 && legacy == "rust_auto" &&
            sharedPreferences.getBoolean("RG_MaterialMint", false) && customAccentArgb == 0
        ) "material_mint" else legacy
    }
    val customAccentArgb: Int get() = sharedPreferences.getInt("RG_PaletteAccent_v1_$paletteStyle",
        sharedPreferences.getInt("RG_CustomAccentArgb_v1", 0))

    // Selecting a Telegram theme suspends the overlay without deleting the style's choice.
    var paletteEnabled: Boolean
        get() = sharedPreferences.getBoolean("RG_PaletteEnabled_v1_$paletteStyle", colorSchemeId.isNotEmpty())
        set(value) = sharedPreferences.edit().putBoolean("RG_PaletteEnabled_v1_$paletteStyle", value).apply()
    val effectiveColorSchemeId: String get() = if (paletteEnabled) colorSchemeId else ""
    val effectiveCustomAccentArgb: Int get() = if (paletteEnabled) customAccentArgb else 0

    fun savePalette(id: String, accent: Int) {
        val style = paletteStyle
        sharedPreferences.edit().putString("RG_Palette_v1_$style", id)
            .putInt("RG_PaletteAccent_v1_$style", accent)
            .putBoolean("RG_PaletteEnabled_v1_$style", id.isNotEmpty()).apply()
    }
    @Volatile private var cachedCustomFont: Int = 0
    @Volatile private var cachedCustomFontGen: Int = -1
    var customFont: Int
        get() {
            val gen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
            if (cachedCustomFontGen == gen) return cachedCustomFont
            val v = sharedPreferences.getInt("RG_CustomFont_v3", RustFontController.FONT_UNBOUNDED)
            cachedCustomFont = v
            cachedCustomFontGen = gen
            return v
        }
        set(value) {
            cachedCustomFont = value
            cachedCustomFontGen = uz.unnarsx.cherrygram.preferences.SharedPrefsCache.generation
            sharedPreferences.edit().putInt("RG_CustomFont_v3", value).apply()
        }
    var switchColorPreset: Int
        get() = sharedPreferences.getInt("RG_SwitchColor_v1", 0)
        set(value) = sharedPreferences.edit().putInt("RG_SwitchColor_v1", value).apply()

    fun resolveSwitchColor(themeAccent: Int, dark: Boolean): Int = when (switchColorPreset) {
        1 -> 0xFF2196F3.toInt() // Blue
        2 -> 0xFF34C759.toInt() // Green
        3 -> 0xFFF48444.toInt() // Orange
        4 -> 0xFFAF52DE.toInt() // Purple
        5 -> 0xFFFF3B30.toInt() // Red
        6 -> 0xFFFF2D55.toInt() // Pink
        7 -> 0xFF00C7BE.toInt() // Teal
        8 -> if (dark) 0xFFFFFFFF.toInt() else 0xFF1C1C1E.toInt() // Monochrome
        else -> themeAccent
    }

    var emojiPack by sharedPreferences.string("RG_EmojiPack", "default")
    @Volatile
    var avatarShape = sharedPreferences.getInt("RG_AvatarShape_v2", 2)
        set(value) {
            if (field == value) return
            field = value
            sharedPreferences.edit().putInt("RG_AvatarShape_v2", value).apply()
        }
    var motionBlurType by sharedPreferences.int("RG_MotionBlurType", 0)
    var motionBlurIntensity by sharedPreferences.int("RG_MotionBlurIntensity", 45)

    const val CLAWD_MODE_OFF = 0
    const val CLAWD_MODE_EVERYWHERE = 1
    const val CLAWD_MODE_CHATS_ONLY = 2
    const val CLAWD_MODE_SETTINGS_ONLY = 3
    var clawdPetMode by sharedPreferences.int("RG_ClawdPetMode_v1", CLAWD_MODE_EVERYWHERE)

    const val CLAWD_SIZE_COMPACT = 0
    const val CLAWD_SIZE_MEDIUM = 1
    const val CLAWD_SIZE_LARGE = 2
    var clawdPetSize by sharedPreferences.int("RG_ClawdPetSize_v1", CLAWD_SIZE_MEDIUM)

    const val CLAWD_COLOR_CLASSIC = 0
    const val CLAWD_COLOR_RUST_ORANGE = 1
    const val CLAWD_COLOR_THEME_ACCENT = 2
    var clawdPetColor by sharedPreferences.int("RG_ClawdPetColor_v1", CLAWD_COLOR_CLASSIC)

    const val PARTICLE_STYLE_SNOW = 0
    const val PARTICLE_STYLE_SAKURA = 1
    const val PARTICLE_STYLE_LEAVES = 2
    const val PARTICLE_STYLE_RAIN = 3
    const val PARTICLE_STYLE_STARS = 4
    const val PARTICLE_STYLE_HEARTS = 5
    var fallingParticleStyle by sharedPreferences.int("RG_FallingParticleStyle_v1", PARTICLE_STYLE_SNOW)

    const val CLAWD_COMPANION_AUTO = 0
    const val CLAWD_COMPANION_DM_ALWAYS = 1
    const val CLAWD_COMPANION_OFF = 2
    var clawdCompanionMode by sharedPreferences.int("RG_ClawdCompanionMode_v3", CLAWD_COMPANION_AUTO)

    fun isCompanionEnabledForDialog(dialogId: Long): Boolean {
        return sharedPreferences.getBoolean("RG_ClawdCompanionDlg_$dialogId", false)
    }

    fun setCompanionEnabledForDialog(dialogId: Long, enabled: Boolean) {
        sharedPreferences.edit().putBoolean("RG_ClawdCompanionDlg_$dialogId", enabled).apply()
    }

    val petRealtimeSync: Boolean
        get() = activeAccountUid().let { it > 0L && forOwnerUid(it).petRealtimeSync }
    var petIdleOpacityPct by sharedPreferences.int("RG_PetIdleOpacity_v1", 100)

    // Local Pixel Pets display/animation/performance settings (never modify what peers see).
    var showPetsInProfile by sharedPreferences.boolean("RG_Pets_ShowProfile_v1", true)
    var showPetsInChats by sharedPreferences.boolean("RG_Pets_ShowChats_v1", true)
    var showPetsInDialogs by sharedPreferences.boolean("RG_Pets_ShowDialogs_v1", true)
    var showOtherUsersPets by sharedPreferences.boolean("RG_Pets_ShowOthers_v1", true)

    var petAnimationsEnabled by sharedPreferences.boolean("RG_Pets_AnimEnabled_v1", true)
    const val PET_SPEED_STANDARD = 0
    const val PET_SPEED_SLOW = 1
    const val PET_SPEED_FAST = 2
    var petAnimationSpeed by sharedPreferences.int("RG_Pets_AnimSpeed_v1", PET_SPEED_STANDARD)
    var petExtraAnimations by sharedPreferences.boolean("RG_Pets_ExtraAnims_v1", true)
    var petRespectReduceMotion by sharedPreferences.boolean("RG_Pets_ReduceMotion_v1", true)

    var petEcoMode by sharedPreferences.boolean("RG_Pets_EcoMode_v1", false)
    var petPauseOffscreen by sharedPreferences.boolean("RG_Pets_PauseOffscreen_v1", true)
    var petMaxConcurrentAnims by sharedPreferences.int("RG_Pets_MaxConcurrent_v1", 6)

    /** Profile Banner & Live Presence start (strictly scoped per active account UID) */
    const val BANNER_MODE_AUTO = 0
    const val BANNER_MODE_CUSTOM = 1
    const val BANNER_MODE_OFF = 2

    var rustgramWorkerUrl: String
        get() = sharedPreferences.getString("RG_WorkerUrl_v1", org.telegram.messenger.BuildVars.RUSTGRAM_WORKER_URL).orEmpty()
        set(value) = revokePublishingApprovals(newOrigin = value)

    var nicknameFontId: String
        get() = sharedPreferences.getString(scopedKey("RG_NickFont_v1"), "default") ?: "default"
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_NickFont_v1"), v).apply()

    var nicknameColor1: String
        get() = sharedPreferences.getString(scopedKey("RG_NickColor1_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_NickColor1_v1"), v).apply()

    var nicknameColor2: String
        get() = sharedPreferences.getString(scopedKey("RG_NickColor2_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_NickColor2_v1"), v).apply()

    var bannerParticleEffect: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerEffect_v1"), "none") ?: "none"
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerEffect_v1"), v).apply()

    var cachedWorkerTokenUid: String
        get() = sharedPreferences.getString(scopedKey("RG_WorkerTokUid_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_WorkerTokUid_v1"), v).apply()

    var cachedWorkerSessionToken: String
        get() = sharedPreferences.getString(scopedKey("RG_WorkerToken_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_WorkerToken_v1"), v).apply()

    var profileBannerMode: Int
        get() = sharedPreferences.getInt(scopedKey("RG_BannerMode_v1"), BANNER_MODE_AUTO)
        set(v) = sharedPreferences.edit().putInt(scopedKey("RG_BannerMode_v1"), v).apply()

    var bannerGradientHex1: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerGrad1_v1"), "#2C6FB8") ?: "#2C6FB8"
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerGrad1_v1"), v).apply()

    var bannerGradientHex2: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerGrad2_v1"), "#163B66") ?: "#163B66"
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerGrad2_v1"), v).apply()

    var bannerTgDocId: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerTgDocId_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerTgDocId_v1"), v).apply()

    var bannerTgAccessHash: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerTgHash_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerTgHash_v1"), v).apply()

    var bannerTgFileRefB64: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerTgRef_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerTgRef_v1"), v).apply()

    var bannerTgDcId: Int
        get() = sharedPreferences.getInt(scopedKey("RG_BannerTgDc_v1"), 0)
        set(v) = sharedPreferences.edit().putInt(scopedKey("RG_BannerTgDc_v1"), v).apply()

    var bannerTgDocSize: Long
        get() = sharedPreferences.getLong(scopedKey("RG_BannerTgSize_v1"), 0L)
        set(v) = sharedPreferences.edit().putLong(scopedKey("RG_BannerTgSize_v1"), v).apply()

    var bannerPreviewB64: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerPreviewB64_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerPreviewB64_v1"), v).apply()

    var bannerServiceMsgId: Int
        get() = sharedPreferences.getInt(scopedKey("RG_BannerSvcMsgId_v1"), 0)
        set(v) = sharedPreferences.edit().putInt(scopedKey("RG_BannerSvcMsgId_v1"), v).apply()

    var bannerLocalCachePath: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerLocalPath_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerLocalPath_v1"), v).apply()

    var bannerImageVersion: String
        get() = sharedPreferences.getString(scopedKey("RG_BannerImageVer_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_BannerImageVer_v1"), v).apply()

    var bannerScale: Float
        get() = getFloatSafe(scopedKey("RG_BannerScale_v1"), 1.0f)
        set(v) = sharedPreferences.edit().putFloat(scopedKey("RG_BannerScale_v1"), v).apply()

    var bannerOffsetX: Float
        get() = getFloatSafe(scopedKey("RG_BannerOffsetX_v1"), 0.0f)
        set(v) = sharedPreferences.edit().putFloat(scopedKey("RG_BannerOffsetX_v1"), v).apply()

    var bannerOffsetY: Float
        get() = getFloatSafe(scopedKey("RG_BannerOffsetY_v1"), 0.0f)
        set(v) = sharedPreferences.edit().putFloat(scopedKey("RG_BannerOffsetY_v1"), v).apply()

    val sharePresenceEnabled: Boolean
        get() = activeAccountUid().let { it > 0L && forOwnerUid(it).sharePresenceEnabled }

    var showOtherBannersEnabled: Boolean
        get() = sharedPreferences.getBoolean(scopedKey("RG_ShowOtherBanners_v1"), true)
        set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_ShowOtherBanners_v1"), v).apply()

    var presenceShareVoice: Boolean
        get() = sharedPreferences.getBoolean(scopedKey("RG_PresenceVoice_v1"), true)
        set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_PresenceVoice_v1"), v).apply()

    var presenceShareGames: Boolean
        get() = sharedPreferences.getBoolean(scopedKey("RG_PresenceGames_v1"), false)
        set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_PresenceGames_v1"), v).apply()

    var presenceShareMusic: Boolean
        get() = sharedPreferences.getBoolean(scopedKey("RG_PresenceMusic_v1"), false)
        set(v) = sharedPreferences.edit().putBoolean(scopedKey("RG_PresenceMusic_v1"), v).apply()

    var presenceExcludedGames: String
        get() = sharedPreferences.getString(scopedKey("RG_PresenceExcludedGames_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_PresenceExcludedGames_v1"), v).apply()

    var presenceExcludedMusic: String
        get() = sharedPreferences.getString(scopedKey("RG_PresenceExcludedMusic_v1"), "") ?: ""
        set(v) = sharedPreferences.edit().putString(scopedKey("RG_PresenceExcludedMusic_v1"), v).apply()
    /** Profile Banner & Live Presence finish */
    /** Appearance finish */

    /** Folders start */
    var tabsHideAllChats by sharedPreferences.boolean("CP_NewTabs_RemoveAllChats", false)
    var tabsNoUnread by sharedPreferences.boolean("CP_NewTabs_NoCounter", false)
    var tabsIncludeMutedInCounter by sharedPreferences.boolean("CP_TabsIncludeMutedInCounter", true)

    const val TAB_TYPE_MIX = 0
    const val TAB_TYPE_TEXT = 1
    const val TAB_TYPE_ICON = 2
    var tabMode by sharedPreferences.int("AP_TabMode", TAB_TYPE_MIX)

    var tabStyleStroke by sharedPreferences.boolean("AP_TabStyleAddStroke", false)
    var folderNameInHeader by sharedPreferences.boolean("AP_FolderNameInHeader", false)
    var foldersAtBottom by sharedPreferences.boolean("AP_FoldersAtBottom", false)
    /** Folders finish */

    /** Main tabs start */
    var showMainTabs by sharedPreferences.boolean("AP_ShowMainTabs", true)
    var openSettingsBySwipe by sharedPreferences.boolean("AP_OpenSettingsBySwipe", false)
    var mainTabsOrder by sharedPreferences.string("AP_MainTabsPosition_New", "CALLS,NEWS,CHATS,SETTINGS,!CONTACTS,!PROFILE,!SEARCH")
    var showSearchInTabs by sharedPreferences.boolean("AP_ShowSearchInTabs_New", true)
    var showMainTabsTitle by sharedPreferences.boolean("AP_ShowMainTabsTitle", true)
    var mainTabsForceOpenChats by sharedPreferences.boolean("AP_MainTabsForceOpenChats", false)
    /** Main tabs finish */

    /** Messages and profiles start */
    var msgForwardDate by sharedPreferences.boolean("CP_ForwardMsgDate", true)
    var showPencilIcon by sharedPreferences.boolean("AP_PencilIcon", true)
    var showSeconds by sharedPreferences.boolean("CP_ShowSeconds", false)
    var disablePremiumStatuses by sharedPreferences.boolean("CP_DisablePremiumStatuses", SharedConfig.getDevicePerformanceClass() == SharedConfig.PERFORMANCE_CLASS_LOW)
    var replyBackground by sharedPreferences.boolean("CP_ReplyBackground", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    var replyCustomColors by sharedPreferences.boolean("CP_ReplyCustomColors", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    var replyBackgroundEmoji by sharedPreferences.boolean("CP_ReplyBackgroundEmoji", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    var profileHidePhoneNumber by sharedPreferences.boolean("CP_ProfileHidePhoneNumber", true)
    var profileChannelPreview by sharedPreferences.boolean("CP_ProfileChannelPreview", true)
    var sharedMediaTabsOrder by sharedPreferences.string("AP_SharedMediaTabsOrder", "")

    const val ID_DC_NONE = 0
    const val ID_DC = 1
    var showIDDC_old by sharedPreferences.int("AP_ShowID_DC", ID_DC_NONE) // Not used anymore, use only for migration
    var showIDDC by sharedPreferences.boolean("AP_ShowID_DC_new", false)

    var profileBirthDatePreview by sharedPreferences.boolean("CP_ProfileBirthDatePreview", true)
    var profileBusinessPreview by sharedPreferences.boolean("CP_ProfileBusinessPreview", true)
    var profileBackgroundColor by sharedPreferences.boolean("CP_ProfileBackgroundColor", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    var profileBackgroundEmoji by sharedPreferences.boolean("CP_ProfileBackgroundEmoji", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    const val PROFILE_DESIGN_DISABLED = 0
    const val PROFILE_DESIGN_CHERRYGRAM = 1
    const val PROFILE_DESIGN_TELEGRAM = 2
    private var legacyProfileDesign by sharedPreferences.boolean("AP_NewProfileDesign", true)
    var profileDesign by sharedPreferences.int("AP_ProfileDesign", if (legacyProfileDesign) PROFILE_DESIGN_CHERRYGRAM else PROFILE_DESIGN_DISABLED)
    // Compatibility for RustGram profile hooks while callers adopt the three-way selector.
    var newProfileDesign: Boolean
        get() = profileDesign == PROFILE_DESIGN_CHERRYGRAM
        set(value) {
            legacyProfileDesign = value
            profileDesign = if (value) PROFILE_DESIGN_CHERRYGRAM else PROFILE_DESIGN_DISABLED
        }
    var roundProfileActions by sharedPreferences.boolean("AP_RoundProfileActions", profileDesign == PROFILE_DESIGN_CHERRYGRAM)
    /** Messages and profiles finish */

    /** Drawer items start */
    var showAccounts by sharedPreferences.boolean("AP_ShowAccounts", true)
    var marketPlaceDrawerButton by sharedPreferences.boolean("AP_MarketplaceDrawerButton", true)
    /** Drawer items finish */

    fun ola(): Boolean = true

    fun vI(userId: Long): Boolean = DonatesManager.didUserDonate(userId)

    fun aV(): Boolean = true

}
