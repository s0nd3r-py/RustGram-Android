/**
 * This is the source code of Cherrygram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 * Please, be respectful and credit the original author if you use this code.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 */

package uz.unnarsx.cherrygram.core.configs

import android.app.Activity
import android.content.SharedPreferences
import org.telegram.messenger.AccountInstance
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.SharedConfig
import org.telegram.messenger.UserConfig
import uz.unnarsx.cherrygram.Extra.VERIF_LOG
import uz.unnarsx.cherrygram.core.icons.icon_replaces.BaseIconReplace
import uz.unnarsx.cherrygram.core.icons.icon_replaces.NoIconReplace
import uz.unnarsx.cherrygram.core.icons.icon_replaces.SolarIconReplace
import uz.unnarsx.cherrygram.donates.DonatesManager
import uz.unnarsx.cherrygram.donates.DonatesManager.verifiedUserIds
import uz.unnarsx.cherrygram.preferences.boolean
import uz.unnarsx.cherrygram.preferences.int
import uz.unnarsx.cherrygram.preferences.long
import uz.unnarsx.cherrygram.preferences.string

object CherrygramAppearanceConfig {

    private val sharedPreferences: SharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)

    /** Header start */
    var centerTitle by sharedPreferences.boolean("AP_CenterTitle", true)
    var hideSearchFiled by sharedPreferences.boolean("AP_HideSearchField", true)
    var drawSnowInActionBar by sharedPreferences.boolean("AP_DrawSnowInActionBar_v2", true)
    /** Header finish */

    /** Appearance start */
    var iconBasedSplash by sharedPreferences.boolean("AP_IconBasedSplash", false)

    const val ICON_REPLACE_NONE = 0
    const val ICON_REPLACE_SOLAR = 1

    var iconReplacement by sharedPreferences.int("AP_Icon_Replacements1", ICON_REPLACE_SOLAR)
    fun getCurrentIconPack(): BaseIconReplace {
        return when (iconReplacement) {
            ICON_REPLACE_SOLAR -> SolarIconReplace()
            else -> NoIconReplace()
        }
    }

    var oneUI_SwitchStyle by sharedPreferences.boolean("AP_OneUI_SwitchStyle_v2", false)
    var disableDividers by sharedPreferences.boolean("AP_DisableDividers_v2", false)

    const val GLARE_EFFECTS_DISABLE = 0
    const val GLARE_EFFECTS_DEFAULT = 1
    const val GLARE_EFFECTS_STROKE = 2
    var glareEffectsType by sharedPreferences.int("AP_GlareEffect", GLARE_EFFECTS_DEFAULT)

    const val UI_STYLE_DEFAULT = 0
    const val UI_STYLE_MUIUX = 1
    const val UI_STYLE_AIOS = 2
    var uiStyle by sharedPreferences.int("RG_UiStyle_v2", UI_STYLE_AIOS)
    var colorSchemeId by sharedPreferences.string("RG_ColorSchemeId_v2", "rust_auto")
    var customFont by sharedPreferences.int("RG_CustomFont_v2", 6)
    var emojiPack by sharedPreferences.string("RG_EmojiPack", "default")
    var avatarShape by sharedPreferences.int("RG_AvatarShape_v2", 2)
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

    const val CLAWD_COMPANION_AUTO = 0
    const val CLAWD_COMPANION_DM_ALWAYS = 1
    const val CLAWD_COMPANION_OFF = 2
    var clawdCompanionMode by sharedPreferences.int("RG_ClawdCompanionMode_v1", CLAWD_COMPANION_AUTO)

    fun isCompanionEnabledForDialog(dialogId: Long): Boolean {
        return sharedPreferences.getBoolean("RG_ClawdCompanionDlg_$dialogId", false)
    }

    fun setCompanionEnabledForDialog(dialogId: Long, enabled: Boolean) {
        sharedPreferences.edit().putBoolean("RG_ClawdCompanionDlg_$dialogId", enabled).apply()
    }

    var petRealtimeSync by sharedPreferences.boolean("RG_PetRealtimeSync_v1", true)
    var petIdleOpacityPct by sharedPreferences.int("RG_PetIdleOpacity_v1", 100)

    /** Profile Banner & Live Presence start */
    const val BANNER_MODE_AUTO = 0
    const val BANNER_MODE_CUSTOM = 1
    const val BANNER_MODE_OFF = 2

    var rustgramWorkerUrl by sharedPreferences.string("RG_WorkerUrl_v1", org.telegram.messenger.BuildVars.RUSTGRAM_WORKER_URL)
    var cachedWorkerTokenUid by sharedPreferences.string("RG_WorkerTokUid_v1", "")
    var cachedWorkerSessionToken by sharedPreferences.string("RG_WorkerToken_v1", "")

    var profileBannerMode by sharedPreferences.int("RG_BannerMode_v1", BANNER_MODE_AUTO)
    var bannerGradientHex1 by sharedPreferences.string("RG_BannerGrad1_v1", "#2C6FB8")
    var bannerGradientHex2 by sharedPreferences.string("RG_BannerGrad2_v1", "#163B66")
    var bannerTgDocId by sharedPreferences.string("RG_BannerTgDocId_v1", "")
    var bannerTgAccessHash by sharedPreferences.string("RG_BannerTgHash_v1", "")
    var bannerTgFileRefB64 by sharedPreferences.string("RG_BannerTgRef_v1", "")
    var bannerTgDcId by sharedPreferences.int("RG_BannerTgDc_v1", 0)
    var bannerTgDocSize by sharedPreferences.long("RG_BannerTgSize_v1", 0L)
    var bannerPreviewB64 by sharedPreferences.string("RG_BannerPreviewB64_v1", "")
    var bannerServiceMsgId by sharedPreferences.int("RG_BannerSvcMsgId_v1", 0)
    var bannerLocalCachePath by sharedPreferences.string("RG_BannerLocalPath_v1", "")

    var sharePresenceEnabled by sharedPreferences.boolean("RG_SharePresence_v1", true)
    var showOtherBannersEnabled by sharedPreferences.boolean("RG_ShowOtherBanners_v1", true)
    var presenceShareVoice by sharedPreferences.boolean("RG_PresenceVoice_v1", true)
    var presenceShareGames by sharedPreferences.boolean("RG_PresenceGames_v1", true)
    var presenceShareMusic by sharedPreferences.boolean("RG_PresenceMusic_v1", true)
    var presenceManualStatus by sharedPreferences.string("RG_PresenceManual_v1", "")
    var presenceManualExpireAtSec by sharedPreferences.long("RG_PresenceManualExpire_v1", 0L)
    var presenceExcludedGames by sharedPreferences.string("RG_PresenceExcludedGames_v1", "")
    var presenceExcludedMusic by sharedPreferences.string("RG_PresenceExcludedMusic_v1", "")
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
    var mainTabsOrder by sharedPreferences.string("AP_MainTabsPosition_New", "SETTINGS,CHATS,!PROFILE,!CONTACTS,!CALLS,SEARCH")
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

    const val ID_DC_NONE = 0
    const val ID_DC = 1
    var showIDDC_old by sharedPreferences.int("AP_ShowID_DC", ID_DC_NONE) // Not used anymore, use only for migration
    var showIDDC by sharedPreferences.boolean("AP_ShowID_DC_new", false)

    var profileBirthDatePreview by sharedPreferences.boolean("CP_ProfileBirthDatePreview", true)
    var profileBusinessPreview by sharedPreferences.boolean("CP_ProfileBusinessPreview", true)
    var profileBackgroundColor by sharedPreferences.boolean("CP_ProfileBackgroundColor", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    var profileBackgroundEmoji by sharedPreferences.boolean("CP_ProfileBackgroundEmoji", SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_AVERAGE)
    var newProfileDesign by sharedPreferences.boolean("AP_NewProfileDesign", true)
    var roundProfileActions by sharedPreferences.boolean("AP_RoundProfileActions", newProfileDesign)
    /** Messages and profiles finish */

    /** Drawer items start */
    var showAccounts by sharedPreferences.boolean("AP_ShowAccounts", true)
    var marketPlaceDrawerButton by sharedPreferences.boolean("AP_MarketplaceDrawerButton", true)
    /** Drawer items finish */

    val lD = mutableSetOf<String>()
    fun ola(): Boolean {
        lD.clear()

        val res = aV()
        val intact = lD.contains(DonatesManager.decodeBase64Array(VERIF_LOG))

        return res && intact
    }

    fun vI(userId: Long): Boolean {
        synchronized(verifiedUserIds) {
            return verifiedUserIds.contains(userId)
        }
    }

    fun aV(): Boolean {
        for (i in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
            val cU = AccountInstance.getInstance(i).userConfig
            val usC = cU?.currentUser
            val uID = usC?.id ?: 0L

            if (cU != null && cU.isClientActivated && uID != 0L) {
                if (vI(uID)) {
                    if (verifiedUserIds.contains(uID)) lD.add(DonatesManager.decodeBase64Array(VERIF_LOG))
                    CherrygramCoreConfig.showNotifications = true
                    return true
                }
            }
        }
        return false
    }

}