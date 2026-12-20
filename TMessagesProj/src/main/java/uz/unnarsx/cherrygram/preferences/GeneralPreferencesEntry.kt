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

package uz.unnarsx.cherrygram.preferences

import android.content.Intent
import android.os.Build
import android.view.View
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.DialogObject
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationsService
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.UsersSelectActivity
import me.s0nd3r.rustgram.core.RustEventDispatcher
import uz.unnarsx.cherrygram.core.CherrygramLogger
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper
import uz.unnarsx.cherrygram.donates.DonatesManager
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.applyNewSpan

class GeneralPreferencesEntry : BaseCGPreferencesEntry() {

    private val animationsRow = 1
    private val actionbarCrossfadeRow = 2
    private val predictiveBackRow = 3

    private val silenceNonContactsRow = 4

    private val ignoreMentionsRow = 5
    private val ignoreMentionsExclusionsRow = 6
    private val ignoreMentionsAutoReadRow = 7

    private val defaultNotificationIconRow = 8
    private val residentNotificationRow = 9
    private val greetingNotificationRow = 29

    private val hideStoriesRow = 10
    private val archiveStoriesRow = 11
    private val archiveStoriesUsersRow = 12
    private val archiveStoriesChannelsRow = 13

    private val useSystemEmojiRow = 14
    private val useSystemFontsRow = 15
    private val tabledModeRow = 16

    private val downloadSpeedBoostRow = 17
    private val uploadSpeedBoostRow = 18
    private val slowNetworkMode = 19
    private val autoUpdateComponentsRow = 20

    private val rustPerfBoostRow = 21
    private val scrollThrottleBgRow = 22
    private val ftsIndexingRow = 23
    private val rustCryptoAccelRow = 24
    private val rustFlushCacheRow = 25
    private val filterZalgoRow = 26
    private val archiveOnPullRow = 27
    private val noRoundingRow = 28
    private val controlCenterRow = 30
    private val privacyRow = 31
    private val rustEngineRow = 32
    private val rustSectionRow = 33

    private var expandedArchiveStoriesSection = false
    private var expandedRustSection = false

    override fun getTitle(): CharSequence {
        FirebaseAnalyticsHelper.trackEventWithEmptyBundle("general_preferences_screen")
        return getString(R.string.AP_Header_General)
    }

    override fun getKey(): String {
        return DeeplinkHelper.DeepLinksRepo.CG_General
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asButton(controlCenterRow, R.drawable.msg_settings, getString(R.string.RG_ControlCenter_Title))
            .slug("rg_control_center"))
        items.add(UItem.asButton(privacyRow, R.drawable.msg_secret, getString(R.string.SettingsPrivacySecurity))
            .slug(DeeplinkHelper.DeepLinksRepo.CG_Privacy))
        items.add(UItem.asButton(rustEngineRow, R.drawable.msg2_data, getString(R.string.RG_Engine_Title)))
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.LiteMode)))
        items.add(
            UItem.asButton(animationsRow, getString(R.string.EP_NavigationAnimation), getAnimationValue())
                .slug("navigation")
        )
        if (CherrygramCoreConfig.navigationAnimation == CherrygramCoreConfig.ANIMATION_SPRING) {
            items.add(
                SettingsHelper.asSwitchCG(actionbarCrossfadeRow, getString(R.string.EP_NavigationAnimationCrossfading))
                    .setChecked(CherrygramCoreConfig.actionbarCrossfade)
                    .slug("actionbarCrossfade")
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            items.add(
                SettingsHelper.asSwitchCG(predictiveBackRow, getString(R.string.CG_PredictiveBackAnimation))
                    .setChecked(CherrygramCoreConfig.predictiveBack)
                    .slug("predictiveBack")
            )
        }
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.SettingsNotifications)))
        items.add(
            SettingsHelper.asSwitchCG(silenceNonContactsRow, getString(R.string.CP_SilenceNonContacts), getString(R.string.CP_SilenceNonContacts_Desc))
                .setChecked(CherrygramCoreConfig.silenceNonContacts)
                .slug("silenceNonContacts")
        )
        items.add(
            SettingsHelper.asSwitchCG(defaultNotificationIconRow, getString(R.string.AP_Old_Notification_Icon))
                .setChecked(CherrygramCoreConfig.oldNotificationIcon)
                .slug("oldNotifIcon")
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            items.add(
                SettingsHelper.asSwitchCG(residentNotificationRow, getString(R.string.CG_ResidentNotification), getString(R.string.NotificationsService))
                    .setChecked(CherrygramCoreConfig.residentNotification)
                    .slug("residentNotification")
            )
        }
        items.add(
            SettingsHelper.asSwitchCG(
                greetingNotificationRow,
                getString(R.string.RG_QuietNotification),
                getString(R.string.RG_QuietNotification_Desc)
            )
                .setChecked(me.s0nd3r.rustgram.features.GreetingNotification.isEnabled(ApplicationLoader.applicationContext))
                .slug("greetingNotification")
        )
        items.add(UItem.asShadow(null))

        items.add(
            SettingsHelper.asSwitchCG(
                ignoreMentionsRow,
                getString(R.string.CG_IgnoreMentions),
                getString(R.string.CG_IgnoreMentionsDesc)
            )
                .setChecked(CherrygramCoreConfig.ignoreMentions)
                .slug("ignoreMentions")
        )

        if (CherrygramCoreConfig.ignoreMentions) {
            items.add(
                UItem.asButton(
                    ignoreMentionsExclusionsRow,
                    R.drawable.msg_mention,
                    getString(R.string.CG_IgnoreMentionsIgnoredChats),
                    chatsNotificationHelper.getIgnoredChatsCount().toString()
                )
                    .slug("ignoreMentionsExclusions")
            )

            items.add(
                SettingsHelper.asSwitchCG(
                    ignoreMentionsAutoReadRow,
                    getString(R.string.CG_IgnoreMentionsAutoRead),
                    getString(R.string.CG_IgnoreMentionsAutoReadDesc)
                )
                    .setChecked(CherrygramCoreConfig.ignoreMentionsMarkAsRead)
                    .slug("ignoreMentionsAutoRead")
            )
        }

        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.FilterStories)))
        items.add(
            SettingsHelper.asSwitchCG(hideStoriesRow, getString(R.string.CP_HideStories), getString(R.string.CP_HideStories_Desc))
                .setChecked(CherrygramCoreConfig.hideStories)
                .slug("hideStories")
        )

        items.add(
            SettingsHelper.asExpandableSwitch(
                archiveStoriesRow,
                R.drawable.msg_archive,
                getString(R.string.CP_ArchiveStories),
                getArchiveStoriesCountText()
            )
                .setChecked(CherrygramCoreConfig.archiveStoriesFromUsers || CherrygramCoreConfig.archiveStoriesFromChannels)
                .setCollapsed(!expandedArchiveStoriesSection)
                .setClickCallback {
                    val newValue = !(CherrygramCoreConfig.archiveStoriesFromUsers || CherrygramCoreConfig.archiveStoriesFromChannels)
                    CherrygramCoreConfig.archiveStoriesFromUsers = newValue
                    CherrygramCoreConfig.archiveStoriesFromChannels = newValue
                    expandedArchiveStoriesSection = !expandedArchiveStoriesSection
                    updateRows(true)
                }
                .slug("archiveStories")
        )
        if (expandedArchiveStoriesSection) {
            items.add(
                UItem.asRoundCheckbox(archiveStoriesUsersRow, getString(R.string.FilterContacts))
                    .setChecked(CherrygramCoreConfig.archiveStoriesFromUsers)
                    .setPad(1)
            )
            items.add(
                UItem.asRoundCheckbox(archiveStoriesChannelsRow, getString(R.string.FilterChannels))
                    .setChecked(CherrygramCoreConfig.archiveStoriesFromChannels)
                    .setPad(1)
            )
        }

        items.add(UItem.asShadow(getString(R.string.CP_ArchiveStories_Desc)))

        items.add(UItem.asHeader(getString(R.string.AP_Header_General)))
        items.add(
            UItem.asButton(tabledModeRow, getString(R.string.AP_Tablet_Mode), getTabletModeValue())
                .slug("tabletMode")
        )
        items.add(
            SettingsHelper.asSwitchCG(filterZalgoRow, getString(R.string.RG_FilterZalgo), getString(R.string.RG_FilterZalgo_Desc))
                .setChecked(CherrygramCoreConfig.filterZalgo)
                .slug("filterZalgo")
        )
        items.add(
            SettingsHelper.asSwitchCG(noRoundingRow, getString(R.string.RG_NoRounding), "1.23K → 1,234")
                .setChecked(CherrygramCoreConfig.noRounding)
                .slug("noRounding")
        )
        items.add(
            SettingsHelper.asSwitchCG(archiveOnPullRow, getString(R.string.RG_ArchiveOnPull), getString(R.string.RG_ArchiveOnPull_Desc))
                .setChecked(CherrygramCoreConfig.archiveOnPull)
                .slug("archiveOnPull")
        )
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.EP_Network)))
        items.add(
            UItem.asButton(downloadSpeedBoostRow, getString(R.string.EP_DownloadSpeedBoost), getDownloadSpeedBoostText())
                .slug("downloadSpeedBoost")
        )
        items.add(
            SettingsHelper.asSwitchCG(uploadSpeedBoostRow, getString(R.string.EP_UploadloadSpeedBoost))
                .setChecked(CherrygramCoreConfig.uploadSpeedBoost)
                .slug("uploadSpeedBoost")
        )
        items.add(
            SettingsHelper.asSwitchCG(slowNetworkMode, getString(R.string.EP_SlowNetworkMode))
                .setChecked(CherrygramCoreConfig.slowNetworkMode)
                .slug("slowNetworkMode")
        )
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.UP_Category_Updates)))
        items.add(
            SettingsHelper.asSwitchCG(
                autoUpdateComponentsRow,
                getString(R.string.RG_AutoUpdateComponents),
                getString(R.string.RG_AutoUpdateComponents_Desc)
            )
                .setChecked(CherrygramCoreConfig.autoUpdateComponents)
                .slug("autoUpdateComponents")
        )
        items.add(UItem.asShadow(null))

        items.add(
            SettingsHelper.asExpandableSwitch(
                rustSectionRow,
                R.drawable.msg2_data,
                getString(R.string.RG_RustOptimizations),
                " "
            )
                .setCollapsed(!expandedRustSection)
                .setClickCallback {
                    expandedRustSection = !expandedRustSection
                    updateRows(true)
                }
                .hideCheckbox(true)
                .slug("rustOptimizations")
        )
        if (expandedRustSection) {
            items.add(
                SettingsHelper.asSwitchCG(
                    rustPerfBoostRow,
                    getString(R.string.RG_RustPerfBoost),
                    getString(R.string.RG_RustPerfBoost_Desc)
                )
                    .setChecked(CherrygramCoreConfig.rustPerformanceBoost)
                    .slug("rustPerfBoost")
            )
            items.add(
                SettingsHelper.asSwitchCG(
                    scrollThrottleBgRow,
                    getString(R.string.RG_ScrollThrottleBg),
                    getString(R.string.RG_ScrollThrottleBg_Desc)
                )
                    .setChecked(CherrygramCoreConfig.scrollThrottleBackground)
                    .slug("scrollThrottleBg")
            )
            items.add(
                SettingsHelper.asSwitchCG(
                    ftsIndexingRow,
                    getString(R.string.RG_FtsIndexing),
                    getString(R.string.RG_FtsIndexing_Desc)
                )
                    .setChecked(CherrygramCoreConfig.ftsSearchIndexing)
                    .slug("ftsIndexing")
            )
            items.add(
                SettingsHelper.asSwitchCG(
                    rustCryptoAccelRow,
                    getString(R.string.RG_RustCryptoAccel),
                    getString(R.string.RG_RustCryptoAccel_Desc)
                )
                    .setChecked(CherrygramCoreConfig.rustCryptoAccel)
                    .slug("rustCryptoAccel")
            )
            items.add(
                UItem.asButton(
                    rustFlushCacheRow,
                    R.drawable.msg2_data,
                    getString(R.string.RG_RustFlushCache),
                    getRustStatsSummary()
                ).slug("rustFlushCache")
            )
        }
        items.add(UItem.asShadow(null))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            controlCenterRow -> CherrygramPreferencesNavigator.createControlCenter(this)
            privacyRow -> CherrygramPreferencesNavigator.createPrivacy(this)
            rustEngineRow -> CherrygramPreferencesNavigator.createRustEngine(this)
            rustSectionRow -> {
                expandedRustSection = !expandedRustSection
                item.collapsed = !expandedRustSection
                updateRows(true)
            }
            animationsRow -> {
                val configStringKeys = ArrayList<CharSequence>().apply {
                    add(getString(R.string.AppName))
                    add(getString(R.string.EP_NavigationAnimationSpring))
                    add(getString(R.string.EP_NavigationAnimationPE))
                }
                val configValues = ArrayList<Int>().apply {
                    add(CherrygramCoreConfig.ANIMATION_CLASSIC)
                    add(CherrygramCoreConfig.ANIMATION_SPRING)
                    add(CherrygramCoreConfig.ANIMATION_PIXEL)
                }
                PopupHelper.show(
                    configStringKeys,
                    getString(R.string.EP_NavigationAnimation),
                    configValues.indexOf(CherrygramCoreConfig.navigationAnimation),
                    context
                ) { i ->
                    CherrygramCoreConfig.navigationAnimation = configValues[i]
                    SettingsHelper.updateButtonValue(view, getAnimationValue())
                    updateRows(true)
                    showRestartBulletin()
                }
            }
            actionbarCrossfadeRow -> {
                val next = !CherrygramCoreConfig.actionbarCrossfade
                CherrygramCoreConfig.actionbarCrossfade = next
                SettingsHelper.updateCheckState(view, next)
                if (next && CherrygramCoreConfig.predictiveBack) {
                    CherrygramCoreConfig.predictiveBack = false
                    updateRows(true)
                }
                showRestartBulletin()
            }
            predictiveBackRow -> {
                val next = !CherrygramCoreConfig.predictiveBack
                CherrygramCoreConfig.predictiveBack = next
                SettingsHelper.updateCheckState(view, next)
                if (next && CherrygramCoreConfig.actionbarCrossfade) {
                    CherrygramCoreConfig.actionbarCrossfade = false
                    updateRows(true)
                }
                showRestartBulletin()
            }
            silenceNonContactsRow -> {
                val next = !CherrygramCoreConfig.silenceNonContacts
                CherrygramCoreConfig.silenceNonContacts = next
                SettingsHelper.updateCheckState(view, next)
            }
            ignoreMentionsRow -> {
                val next = !CherrygramCoreConfig.ignoreMentions
                CherrygramCoreConfig.ignoreMentions = next
                SettingsHelper.updateCheckState(view, next)
                updateRows(true)
            }
            ignoreMentionsExclusionsRow -> createUsersSelectActivity(view)
            ignoreMentionsAutoReadRow -> {
                val next = !CherrygramCoreConfig.ignoreMentionsMarkAsRead
                CherrygramCoreConfig.ignoreMentionsMarkAsRead = next
                SettingsHelper.updateCheckState(view, next)
            }
            defaultNotificationIconRow -> {
                val next = !CherrygramCoreConfig.oldNotificationIcon
                CherrygramCoreConfig.oldNotificationIcon = next
                SettingsHelper.updateCheckState(view, next)
                showRestartBulletin()
            }
            residentNotificationRow -> {
                val next = !CherrygramCoreConfig.residentNotification
                CherrygramCoreConfig.residentNotification = next
                SettingsHelper.updateCheckState(view, next)
                ApplicationLoader.applicationContext.stopService(Intent(ApplicationLoader.applicationContext, NotificationsService::class.java))
                ApplicationLoader.startPushService()
                showRestartBulletin()
            }
            greetingNotificationRow -> {
                val ctx = ApplicationLoader.applicationContext
                val next = !me.s0nd3r.rustgram.features.GreetingNotification.isEnabled(ctx)
                me.s0nd3r.rustgram.features.GreetingNotification.setEnabled(ctx, next)
                SettingsHelper.updateCheckState(view, next)
            }
            hideStoriesRow -> {
                val next = !CherrygramCoreConfig.hideStories
                CherrygramCoreConfig.hideStories = next
                SettingsHelper.updateCheckState(view, next)
                showRestartBulletin()
            }
            archiveStoriesRow -> {
                expandedArchiveStoriesSection = !expandedArchiveStoriesSection
                item.collapsed = !item.collapsed
                updateRows(true)
            }
            archiveStoriesUsersRow -> {
                val next = !CherrygramCoreConfig.archiveStoriesFromUsers
                CherrygramCoreConfig.archiveStoriesFromUsers = next
                SettingsHelper.updateCheckState(view, next)
                updateRows(true)
            }
            archiveStoriesChannelsRow -> {
                val next = !CherrygramCoreConfig.archiveStoriesFromChannels
                CherrygramCoreConfig.archiveStoriesFromChannels = next
                SettingsHelper.updateCheckState(view, next)
                updateRows(true)
            }
            useSystemEmojiRow -> {
                val next = !CherrygramCoreConfig.systemEmoji
                CherrygramCoreConfig.systemEmoji = next
                SettingsHelper.updateCheckState(view, next)
            }
            useSystemFontsRow -> {
                val next = !CherrygramCoreConfig.systemFonts
                CherrygramCoreConfig.systemFonts = next
                SettingsHelper.updateCheckState(view, next)
                showRestartBulletin()
            }
            tabledModeRow -> {
                showTabletModeSelector {
                    SettingsHelper.updateButtonValue(view, getTabletModeValue())
                    showRestartBulletin()
                }
            }
            downloadSpeedBoostRow -> {
                val configStringKeys = ArrayList<String>().apply {
                    add(getString(R.string.LiteBatteryDisabled))
                    add(getString(R.string.LiteBatteryEnabled))
                    add(getString(R.string.EP_DownloadSpeedBoostExtreme))
                }
                val configValues = ArrayList<Int>().apply {
                    add(CherrygramCoreConfig.BOOST_NONE)
                    add(CherrygramCoreConfig.BOOST_AVERAGE)
                    add(CherrygramCoreConfig.BOOST_EXTREME)
                }
                PopupHelper.show(
                    configStringKeys,
                    getString(R.string.EP_DownloadSpeedBoost),
                    configValues.indexOf(CherrygramCoreConfig.downloadSpeedBoost),
                    context
                ) { i ->
                    CherrygramCoreConfig.downloadSpeedBoost = configValues[i]
                    SettingsHelper.updateButtonValue(view, getDownloadSpeedBoostText())
                    showRestartBulletin()
                }
            }
            uploadSpeedBoostRow -> {
                val next = !CherrygramCoreConfig.uploadSpeedBoost
                CherrygramCoreConfig.uploadSpeedBoost = next
                SettingsHelper.updateCheckState(view, next)
                showRestartBulletin()
            }
            slowNetworkMode -> {
                val next = !CherrygramCoreConfig.slowNetworkMode
                CherrygramCoreConfig.slowNetworkMode = next
                SettingsHelper.updateCheckState(view, next)
                showRestartBulletin()
            }
            autoUpdateComponentsRow -> {
                val next = !CherrygramCoreConfig.autoUpdateComponents
                CherrygramCoreConfig.autoUpdateComponents = next
                CherrygramCoreConfig.autoOTA = next
                SettingsHelper.updateCheckState(view, next)
                if (next) {
                    CherrygramCoreConfig.launch {
                        DonatesManager.startAutoRefresh(
                            ApplicationLoader.applicationContext,
                            force = false,
                            fromIntegrityChecker = false
                        )
                    }
                }
            }
            rustPerfBoostRow -> {
                val next = !CherrygramCoreConfig.rustPerformanceBoost
                CherrygramCoreConfig.rustPerformanceBoost = next
                SettingsHelper.updateCheckState(view, next)
            }
            scrollThrottleBgRow -> {
                val next = !CherrygramCoreConfig.scrollThrottleBackground
                CherrygramCoreConfig.scrollThrottleBackground = next
                SettingsHelper.updateCheckState(view, next)
                if (!next) {
                    RustEventDispatcher.setScrolling(false)
                }
            }
            ftsIndexingRow -> {
                val next = !CherrygramCoreConfig.ftsSearchIndexing
                CherrygramCoreConfig.ftsSearchIndexing = next
                SettingsHelper.updateCheckState(view, next)
            }
            rustCryptoAccelRow -> {
                val next = !CherrygramCoreConfig.rustCryptoAccel
                CherrygramCoreConfig.rustCryptoAccel = next
                SettingsHelper.updateCheckState(view, next)
            }
            rustFlushCacheRow -> {
                RustEventDispatcher.flushStorage(UserConfig.selectedAccount)
                SettingsHelper.updateButtonValue(view, getRustStatsSummary())
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_RustCacheFlushed)).show()
            }
            filterZalgoRow -> {
                val next = !CherrygramCoreConfig.filterZalgo
                CherrygramCoreConfig.filterZalgo = next
                SettingsHelper.updateCheckState(view, next)
                parentLayout?.rebuildAllFragmentViews(false, false)
            }
            noRoundingRow -> {
                val next = !CherrygramCoreConfig.noRounding
                CherrygramCoreConfig.noRounding = next
                SettingsHelper.updateCheckState(view, next)
                parentLayout?.rebuildAllFragmentViews(false, false)
            }
            archiveOnPullRow -> {
                val next = !CherrygramCoreConfig.archiveOnPull
                CherrygramCoreConfig.archiveOnPull = next
                SettingsHelper.updateCheckState(view, next)
            }
        }
    }

    private fun getRustStatsSummary(): String {
        val stats = RustEventDispatcher.getCachedStats(UserConfig.selectedAccount) ?: return "OK"
        return "${stats.cachedDialogs}d / L1:${stats.l1Hits}"
    }

    override fun scrollToRow(slug: String, unknown: Runnable?) {
        var needsExpand = false
        if (ARCHIVE_STORIES_SECTION_SLUGS.contains(slug) && !expandedArchiveStoriesSection) {
            expandedArchiveStoriesSection = true
            needsExpand = true
        }
        if (needsExpand) {
            updateRows(true)
        }
        super.scrollToRow(slug, unknown)
    }

    private fun getAnimationValue(): String {
        return when (CherrygramCoreConfig.navigationAnimation) {
            CherrygramCoreConfig.ANIMATION_SPRING -> getString(R.string.EP_NavigationAnimationSpring)
            CherrygramCoreConfig.ANIMATION_PIXEL -> getString(R.string.EP_NavigationAnimationPE)
            else -> getString(R.string.AppName)
        }
    }

    private fun getArchiveStoriesCountText(): String {
        var count = 0
        if (CherrygramCoreConfig.archiveStoriesFromUsers) count++
        if (CherrygramCoreConfig.archiveStoriesFromChannels) count++
        return "$count/2"
    }

    private fun getDownloadSpeedBoostText(): String {
        return when (CherrygramCoreConfig.downloadSpeedBoost) {
            CherrygramCoreConfig.BOOST_NONE -> getString(R.string.LiteBatteryDisabled)
            CherrygramCoreConfig.BOOST_AVERAGE -> getString(R.string.LiteBatteryEnabled)
            else -> getString(R.string.EP_DownloadSpeedBoostExtreme)
        }
    }

    private fun showTabletModeSelector(runnable: Runnable?) {
        val configStringKeys = ArrayList<String>().apply {
            add(getString(R.string.QualityAuto))
            add(getString(R.string.LiteBatteryEnabled))
            add(getString(R.string.LiteBatteryDisabled))
        }
        val configValues = ArrayList<Int>().apply {
            add(CherrygramCoreConfig.TABLET_MODE_AUTO)
            add(CherrygramCoreConfig.TABLET_MODE_ENABLE)
            add(CherrygramCoreConfig.TABLET_MODE_DISABLE)
        }
        PopupHelper.show(
            configStringKeys,
            getString(R.string.AP_Tablet_Mode),
            configValues.indexOf(CherrygramCoreConfig.tabletMode),
            context
        ) { i ->
            CherrygramCoreConfig.tabletMode = configValues[i]
            runnable?.run()
        }
    }

    private fun getTabletModeValue(): String {
        return when (CherrygramCoreConfig.tabletMode) {
            CherrygramCoreConfig.TABLET_MODE_ENABLE -> getString(R.string.LiteBatteryEnabled)
            CherrygramCoreConfig.TABLET_MODE_DISABLE -> getString(R.string.LiteBatteryDisabled)
            else -> getString(R.string.QualityAuto)
        }
    }

    private fun createUsersSelectActivity(view: View) {
        AndroidUtilities.runOnUIThread({
            val activity = getUsersSelectActivity()
            activity.setDelegate { ids, _ ->
                val chatIds = HashSet(ids)
                val ignoredChats = HashSet(chatsNotificationHelper.getArrayList(chatsNotificationHelper.getIgnoredArray()))
                CherrygramLogger.d { "old ignored chats array: $ignoredChats" }
                ignoredChats.clear()
                if (chatIds.isNotEmpty()) {
                    for (id in chatIds) {
                        if (DialogObject.isChatDialog(id)) {
                            ignoredChats.add(id.toString())
                        }
                    }
                }
                chatsNotificationHelper.saveArrayList(
                    ArrayList(ignoredChats),
                    chatsNotificationHelper.getIgnoredArray()
                )
                CherrygramLogger.d { "new ignored chats array: $ignoredChats" }
                SettingsHelper.updateButtonValue(view, chatsNotificationHelper.getIgnoredChatsCount().toString())
            }
            presentFragment(activity)
        }, 300)
    }

    private fun getUsersSelectActivity(): UsersSelectActivity {
        val chatsList = ArrayList<Long>()
        val ignoredChatsIds = chatsNotificationHelper.getArrayList(chatsNotificationHelper.getIgnoredArray())
        for (chatIdStr in ignoredChatsIds) {
            val chatId = chatIdStr.toLong()
            val chat = messagesController.getChat(-chatId)
            if (chat != null) {
                chatsList.add(-chat.id)
            }
        }
        val activity = UsersSelectActivity(true, chatsList, 0)
        activity.asIgnoredChats()
        return activity
    }

    companion object {
        private val ARCHIVE_STORIES_SECTION_SLUGS = setOf("")
    }
}
