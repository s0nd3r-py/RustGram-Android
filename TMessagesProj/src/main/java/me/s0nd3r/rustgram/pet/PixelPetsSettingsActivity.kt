package me.s0nd3r.rustgram.pet

import android.content.Context
import android.view.View
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry
import java.util.ArrayList

/**
 * Grouped Telegram settings screen for Pixel Pets.
 * Every switch and selector directly drives PixelPetView, ChatPetOverlayView, and PetSyncManager.
 */
class PixelPetsSettingsActivity : BaseCGPreferencesEntry(), NotificationCenter.NotificationCenterDelegate {

    private val enableRow = 1
    private val selectedPetRow = 2
    private val showProfileRow = 3
    private val showChatsRow = 4
    private val showDialogsRow = 5
    private val showOthersRow = 6
    private val sizeRow = 7
    private val colorRow = 8
    private val companionRow = 9

    private val animEnabledRow = 20
    private val animSpeedRow = 21
    private val extraAnimsRow = 22
    private val reduceMotionRow = 23

    private val ecoModeRow = 30
    private val pauseOffscreenRow = 31
    private val maxConcurrentRow = 32

    private val syncNowRow = 40
    private val resetClawdRow = 41

    override fun getTitle(): CharSequence = getString(R.string.RG_Pets_Settings)

    override fun getKey(): String = "rg_pixel_pets_settings"

    override fun onFragmentCreate(): Boolean {
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.rustGramPetsUpdated)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.rustGramPetsUpdated)
        super.onFragmentDestroy()
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.rustGramPetsUpdated) {
            updateRows(true)
        }
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val cfg = CherrygramAppearanceConfig
        val enabled = cfg.clawdPetMode != CherrygramAppearanceConfig.CLAWD_MODE_OFF
        val currentPet = PetSyncManager.getSelfPet(currentAccount)

        items.add(UItem.asHeader(getString(R.string.RG_Pets_Section_General)))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(enableRow, getString(R.string.RG_Pets_Enable)).setChecked(enabled).slug("petsEnabled"))
        items.add(
            UItem.asButton(
                selectedPetRow,
                R.drawable.msg_openprofile,
                getString(R.string.RG_Pets_Title),
                PetRegistry.localizedName(currentPet)
            ).slug("pixelPetsPicker")
        )
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(showProfileRow, getString(R.string.RG_Pets_ShowProfile)).setChecked(cfg.showPetsInProfile).slug("petsShowProfile"))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(showChatsRow, getString(R.string.RG_Pets_ShowChats)).setChecked(cfg.showPetsInChats).slug("petsShowChats"))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(showDialogsRow, getString(R.string.RG_Pets_ShowDialogs)).setChecked(cfg.showPetsInDialogs).slug("petsShowDialogs"))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(showOthersRow, getString(R.string.RG_Pets_ShowOthers)).setChecked(cfg.showOtherUsersPets).slug("petsShowOthers"))
        items.add(UItem.asButton(sizeRow, R.drawable.msg_zoomin, getString(R.string.RG_ClawdPet_Size), sizeText()).slug("clawdPetSize"))
        items.add(UItem.asButton(colorRow, R.drawable.msg_colors, getString(R.string.RG_ClawdPet_Color), colorText()).slug("clawdPetColor"))
        items.add(UItem.asButton(companionRow, R.drawable.msg_contact, getString(R.string.RG_ClawdPet_Companion), companionText()).slug("clawdCompanionMode"))
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.RG_Pets_Section_Animation)))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(animEnabledRow, getString(R.string.RG_Pets_AnimEnabled)).setChecked(cfg.petAnimationsEnabled).slug("petsAnimEnabled"))
        items.add(UItem.asButton(animSpeedRow, R.drawable.msg_speed, getString(R.string.RG_Pets_AnimSpeed), speedText()).slug("petsAnimSpeed"))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(extraAnimsRow, getString(R.string.RG_Pets_ExtraAnims)).setChecked(cfg.petExtraAnimations).slug("petsExtraAnims"))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(reduceMotionRow, getString(R.string.RG_Pets_ReduceMotion)).setChecked(cfg.petRespectReduceMotion).slug("petsReduceMotion"))
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.RG_Pets_Section_Performance)))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(ecoModeRow, getString(R.string.RG_Pets_EcoMode)).setChecked(cfg.petEcoMode).slug("petsEcoMode"))
        items.add(uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper.asSwitchCG(pauseOffscreenRow, getString(R.string.RG_Pets_PauseOffscreen)).setChecked(cfg.petPauseOffscreen).slug("petsPauseOffscreen"))
        items.add(UItem.asButton(maxConcurrentRow, R.drawable.msg_media, getString(R.string.RG_Pets_MaxConcurrent), cfg.petMaxConcurrentAnims.toString()).slug("petsMaxConcurrent"))
        items.add(UItem.asShadow(null))

        val pending = cfg.forOwnerUid(getUserConfig().clientUserId.coerceAtLeast(1L)).petSyncPending
        val syncState = PetSyncManager.getSyncState()
        if (pending || syncState == PetSyncState.ERROR || syncState == PetSyncState.OFFLINE) {
            items.add(UItem.asButton(syncNowRow, R.drawable.msg_retry_solar, getString(R.string.RG_Pets_SyncNow), syncStateText()).slug("petsSyncNow"))
        }
        items.add(UItem.asButton(resetClawdRow, R.drawable.msg_reset, getString(R.string.RG_Pets_ResetClawd), "").slug("petsResetClawd"))
        items.add(UItem.asShadow(getString(R.string.RG_Pets_Hint_Sync)))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val cfg = CherrygramAppearanceConfig
        val ctx: Context = context ?: return
        when (item.id) {
            enableRow -> {
                val enable = cfg.clawdPetMode == CherrygramAppearanceConfig.CLAWD_MODE_OFF
                cfg.clawdPetMode = if (enable) CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE else CherrygramAppearanceConfig.CLAWD_MODE_OFF
                if (!enable) {
                    stopPetSharing()
                }
                val uid = getUserConfig().clientUserId
                if (uid > 0L) {
                    PetSyncManager.selectPet(currentAccount, cfg.forOwnerUid(uid).selectedPetId, enable)
                }
                notifyChanged()
            }
            selectedPetRow -> presentFragment(PixelPetsActivity())
            showProfileRow -> { cfg.showPetsInProfile = !cfg.showPetsInProfile; notifyChanged() }
            showChatsRow -> { cfg.showPetsInChats = !cfg.showPetsInChats; notifyChanged() }
            showDialogsRow -> { cfg.showPetsInDialogs = !cfg.showPetsInDialogs; notifyChanged() }
            showOthersRow -> { cfg.showOtherUsersPets = !cfg.showOtherUsersPets; notifyChanged() }
            sizeRow -> {
                val titles = arrayListOf(
                    getString(R.string.RG_ClawdPet_Size_Compact),
                    getString(R.string.RG_ClawdPet_Size_Medium),
                    getString(R.string.RG_ClawdPet_Size_Large)
                )
                PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Size), cfg.clawdPetSize, ctx) { idx ->
                    cfg.clawdPetSize = idx
                    notifyChanged()
                }
            }
            colorRow -> {
                val titles = arrayListOf(
                    getString(R.string.RG_ClawdPet_Color_Classic),
                    getString(R.string.RG_ClawdPet_Color_RustOrange),
                    getString(R.string.RG_ClawdPet_Color_ThemeAccent)
                )
                PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Color), cfg.clawdPetColor, ctx) { idx ->
                    cfg.clawdPetColor = idx
                    notifyChanged()
                }
            }
            companionRow -> {
                val titles = arrayListOf(
                    getString(R.string.RG_ClawdPet_Companion_Auto),
                    getString(R.string.RG_ClawdPet_Companion_Always),
                    getString(R.string.RG_ClawdPet_Companion_Off)
                )
                PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Companion), cfg.clawdCompanionMode, ctx) { idx ->
                    cfg.clawdCompanionMode = idx
                    if (idx == CherrygramAppearanceConfig.CLAWD_COMPANION_OFF) {
                        stopPetSharing()
                    }
                    notifyChanged()
                }
            }
            animEnabledRow -> { cfg.petAnimationsEnabled = !cfg.petAnimationsEnabled; notifyChanged() }
            animSpeedRow -> {
                val titles = arrayListOf(
                    getString(R.string.RG_Pets_Speed_Standard),
                    getString(R.string.RG_Pets_Speed_Slow),
                    getString(R.string.RG_Pets_Speed_Fast)
                )
                PopupHelper.show(titles, getString(R.string.RG_Pets_AnimSpeed), cfg.petAnimationSpeed, ctx) { idx ->
                    cfg.petAnimationSpeed = idx
                    notifyChanged()
                }
            }
            extraAnimsRow -> { cfg.petExtraAnimations = !cfg.petExtraAnimations; notifyChanged() }
            reduceMotionRow -> { cfg.petRespectReduceMotion = !cfg.petRespectReduceMotion; notifyChanged() }
            ecoModeRow -> { cfg.petEcoMode = !cfg.petEcoMode; notifyChanged() }
            pauseOffscreenRow -> { cfg.petPauseOffscreen = !cfg.petPauseOffscreen; notifyChanged() }
            maxConcurrentRow -> {
                val values = intArrayOf(2, 4, 6, 12)
                val titles = ArrayList<String>(values.map { it.toString() })
                val cur = values.indexOf(cfg.petMaxConcurrentAnims).coerceAtLeast(0)
                PopupHelper.show(titles, getString(R.string.RG_Pets_MaxConcurrent), cur, ctx) { idx ->
                    cfg.petMaxConcurrentAnims = values[idx]
                    notifyChanged()
                }
            }
            syncNowRow -> {
                PetSyncManager.flushPendingSync(currentAccount)
                updateRows(true)
            }
            resetClawdRow -> {
                PetSyncManager.selectPet(currentAccount, PetRegistry.DEFAULT_PET_ID, true)
                notifyChanged()
            }
        }
    }

    private fun stopPetSharing() {
        CherrygramAppearanceConfig.revokePublishingApprovals(petsOnly = true)
        me.s0nd3r.rustgram.presence.RustPresenceSync.disconnectPetRoom(null)
    }

    private fun notifyChanged() {
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.rustGramPetsUpdated, emptySet<Long>())
        (parentActivity as? LaunchActivity)?.refreshGlobalPetOverlay()
    }

    private fun sizeText(): String = when (CherrygramAppearanceConfig.clawdPetSize) {
        CherrygramAppearanceConfig.CLAWD_SIZE_COMPACT -> getString(R.string.RG_ClawdPet_Size_Compact)
        CherrygramAppearanceConfig.CLAWD_SIZE_LARGE -> getString(R.string.RG_ClawdPet_Size_Large)
        else -> getString(R.string.RG_ClawdPet_Size_Medium)
    }

    private fun colorText(): String = when (CherrygramAppearanceConfig.clawdPetColor) {
        CherrygramAppearanceConfig.CLAWD_COLOR_RUST_ORANGE -> getString(R.string.RG_ClawdPet_Color_RustOrange)
        CherrygramAppearanceConfig.CLAWD_COLOR_THEME_ACCENT -> getString(R.string.RG_ClawdPet_Color_ThemeAccent)
        else -> getString(R.string.RG_ClawdPet_Color_Classic)
    }

    private fun companionText(): String = when (CherrygramAppearanceConfig.clawdCompanionMode) {
        CherrygramAppearanceConfig.CLAWD_COMPANION_DM_ALWAYS -> getString(R.string.RG_ClawdPet_Companion_Always)
        CherrygramAppearanceConfig.CLAWD_COMPANION_OFF -> getString(R.string.RG_ClawdPet_Companion_Off)
        else -> getString(R.string.RG_ClawdPet_Companion_Auto)
    }

    private fun speedText(): String = when (CherrygramAppearanceConfig.petAnimationSpeed) {
        CherrygramAppearanceConfig.PET_SPEED_SLOW -> getString(R.string.RG_Pets_Speed_Slow)
        CherrygramAppearanceConfig.PET_SPEED_FAST -> getString(R.string.RG_Pets_Speed_Fast)
        else -> getString(R.string.RG_Pets_Speed_Standard)
    }

    private fun syncStateText(): String = when (PetSyncManager.getSyncState()) {
        PetSyncState.LOADING -> getString(R.string.RG_Pets_Sync_Loading)
        PetSyncState.SAVING -> getString(R.string.RG_Pets_Sync_Saving)
        PetSyncState.SYNCING -> getString(R.string.RG_Pets_Sync_Syncing)
        PetSyncState.SYNCED -> getString(R.string.RG_Pets_Sync_Synced)
        PetSyncState.OFFLINE -> getString(R.string.RG_Pets_Sync_Offline)
        PetSyncState.ERROR -> getString(R.string.RG_Pets_Sync_Error)
        PetSyncState.IDLE -> getString(R.string.RG_Pets_Sync_Idle)
    }
}
