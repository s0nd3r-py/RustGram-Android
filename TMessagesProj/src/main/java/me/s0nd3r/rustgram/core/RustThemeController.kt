package me.s0nd3r.rustgram.core

import android.content.res.Configuration
import android.os.Build
import android.util.SparseIntArray
import android.view.View
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LiteMode
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.INavigationLayout
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

data class PickerPresetItem(
    val id: String,
    val name: String,
    val dark: Boolean,
    val canvasArgb: Int,
    val surfaceArgb: Int,
    val actionBarArgb: Int,
    val bubbleInArgb: Int,
    val bubbleOutArgb: Int,
    val accentArgb: Int
)

object RustThemeController {

    const val UI_STYLE_DEFAULT = CherrygramAppearanceConfig.UI_STYLE_DEFAULT
    const val UI_STYLE_MUIUX = CherrygramAppearanceConfig.UI_STYLE_MUIUX
    const val UI_STYLE_AIOS = CherrygramAppearanceConfig.UI_STYLE_AIOS
    const val SCHEME_AUTO_RUST = "rust_auto"

    @JvmStatic
    fun isMiuix(): Boolean = CherrygramAppearanceConfig.uiStyle == UI_STYLE_MUIUX

    @JvmStatic
    fun isMaterialYou(): Boolean = CherrygramAppearanceConfig.uiStyle == UI_STYLE_DEFAULT

    @JvmStatic
    fun getUiStyleTitle(styleId: Int): String {
        return when (styleId) {
            UI_STYLE_MUIUX -> getString(R.string.RG_UiStyle_MUIUX)
            UI_STYLE_AIOS -> getString(R.string.RG_UiStyle_AIOS)
            else -> getString(R.string.Default)
        }
    }

    @JvmStatic
    fun getAvailablePresets(): List<RustThemePreset> {
        val fromRust = RustEventDispatcher.themePresets()
        if (fromRust.isNotEmpty()) {
            return fromRust
        }
        return emptyList()
    }

    @JvmStatic
    fun getPickerPresetItems(): List<PickerPresetItem> {
        return getAvailablePresets().map {
            PickerPresetItem(
                id = it.id,
                name = it.name,
                dark = it.dark,
                canvasArgb = it.canvasArgb.toInt(),
                surfaceArgb = it.surfaceArgb.toInt(),
                actionBarArgb = it.actionBarArgb.toInt(),
                bubbleInArgb = it.bubbleInArgb.toInt(),
                bubbleOutArgb = it.bubbleOutArgb.toInt(),
                accentArgb = it.accentArgb.toInt()
            )
        }
    }

    @JvmStatic
    fun getActiveSchemeName(): String {
        val id = CherrygramAppearanceConfig.colorSchemeId
        if (id == SCHEME_AUTO_RUST) {
            return if (Theme.isCurrentThemeDark()) "OLED Black (Auto)" else "Catppuccin Latte (Auto)"
        }
        if (id.isEmpty()) {
            return getString(R.string.Default)
        }
        val preset = RustEventDispatcher.themePreset(id)
        return preset?.name ?: getString(R.string.Default)
    }

    @JvmStatic
    fun applyUiStyle(styleId: Int, fragment: BaseFragment?) {
        CherrygramAppearanceConfig.uiStyle = styleId
        val sheet = RustEventDispatcher.compileStyleSheet(
            styleId,
            Theme.isCurrentThemeDark(),
            CherrygramAppearanceConfig.colorSchemeId,
            CherrygramAppearanceConfig.customAccentArgb
        )
        when (styleId) {
            UI_STYLE_MUIUX -> {
                CherrygramAppearanceConfig.centerTitle = false
                CherrygramAppearanceConfig.oneUI_SwitchStyle = true
                CherrygramAppearanceConfig.disableDividers = true
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DISABLE
                CherrygramChatsConfig.centerChatTitle = false
                CherrygramChatsConfig.unreadBadgeOnBackButton = false
                CherrygramChatsConfig.unreadBadgeOnBackButton_iOS = false
                CherrygramChatsConfig.iOSMessageInputField = false
                CherrygramCoreConfig.navigationAnimation = CherrygramCoreConfig.ANIMATION_SPRING
                LiteMode.toggleFlag(LiteMode.FLAG_CHAT_BLUR, true)
                LiteMode.toggleFlag(LiteMode.FLAG_LIQUID_GLASS, false)
                applyBubbleRadius(sheet?.bubbleRadiusDp?.toInt() ?: 16, false)
            }
            UI_STYLE_AIOS -> {
                CherrygramAppearanceConfig.centerTitle = true
                CherrygramAppearanceConfig.oneUI_SwitchStyle = false
                CherrygramAppearanceConfig.disableDividers = false
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DEFAULT
                CherrygramChatsConfig.centerChatTitle = true
                CherrygramChatsConfig.unreadBadgeOnBackButton = true
                CherrygramChatsConfig.unreadBadgeOnBackButton_iOS = true
                CherrygramChatsConfig.iOSMessageInputField = true
                CherrygramCoreConfig.navigationAnimation = CherrygramCoreConfig.ANIMATION_SPRING
                LiteMode.toggleFlag(LiteMode.FLAG_CHAT_BLUR, true)
                LiteMode.toggleFlag(LiteMode.FLAG_LIQUID_GLASS, true)
                applyBubbleRadius(sheet?.bubbleRadiusDp?.toInt() ?: 19, false)
            }
            else -> {
                CherrygramAppearanceConfig.centerTitle = false
                CherrygramAppearanceConfig.oneUI_SwitchStyle = false
                CherrygramAppearanceConfig.disableDividers = true
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DISABLE
                CherrygramChatsConfig.centerChatTitle = false
                CherrygramChatsConfig.unreadBadgeOnBackButton = false
                CherrygramChatsConfig.unreadBadgeOnBackButton_iOS = false
                CherrygramChatsConfig.iOSMessageInputField = false
                CherrygramCoreConfig.navigationAnimation = CherrygramCoreConfig.ANIMATION_PIXEL
                LiteMode.toggleFlag(LiteMode.FLAG_CHAT_BLUR, true)
                LiteMode.toggleFlag(LiteMode.FLAG_LIQUID_GLASS, false)
                applyBubbleRadius(sheet?.bubbleRadiusDp?.toInt() ?: 18, false)
            }
        }
        val activeTheme = Theme.getActiveTheme()
        animateSmoothCrossfade(fragment, activeTheme, Theme.isCurrentThemeNight())
    }

    @JvmStatic
    fun resolveStartupDarkOverride(): Int {
        val rawPresetId = CherrygramAppearanceConfig.colorSchemeId
        if (rawPresetId.isEmpty() || rawPresetId == SCHEME_AUTO_RUST) {
            return -1
        }
        val preset = RustEventDispatcher.themePreset(rawPresetId) ?: return -1
        return if (preset.dark) 1 else 0
    }

    @JvmStatic
    fun hasCustomRustScheme(): Boolean {
        return CherrygramAppearanceConfig.colorSchemeId.isNotEmpty()
    }

    @JvmStatic
    fun hasFixedRustScheme(): Boolean {
        val id = CherrygramAppearanceConfig.colorSchemeId
        return id.isNotEmpty() && id != SCHEME_AUTO_RUST
    }

    @JvmStatic
    fun clearCustomSchemeForStockTheme() {
        CherrygramAppearanceConfig.colorSchemeId = ""
        CherrygramAppearanceConfig.customAccentArgb = 0
    }

    @JvmStatic
    fun prepareForDayNightToggle() {
        val id = CherrygramAppearanceConfig.colorSchemeId
        if (id.isNotEmpty() && id != SCHEME_AUTO_RUST) {
            CherrygramAppearanceConfig.colorSchemeId = SCHEME_AUTO_RUST
        }
    }

    private fun isSystemDark(): Boolean {
        val cfg = ApplicationLoader.applicationContext?.resources?.configuration
        val mode = (cfg?.uiMode ?: 0) and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    @JvmStatic
    fun applyColorScheme(presetId: String, fragment: BaseFragment?) {
        applyColorScheme(presetId, fragment, null, false)
    }

    @JvmStatic
    @JvmOverloads
    fun applyColorScheme(presetId: String, fragment: BaseFragment?, anchorView: View?, useReveal: Boolean = true) {
        CherrygramAppearanceConfig.colorSchemeId = presetId
        val targetDark: Boolean
        val targetTheme: Theme.ThemeInfo?
        if (presetId.isEmpty()) {
            CherrygramAppearanceConfig.customAccentArgb = 0
            Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE
            Theme.saveAutoNightThemeConfig()
            targetDark = Theme.isCurrentThemeDark()
            targetTheme = if (targetDark) {
                Theme.getTheme("Dark Blue") ?: Theme.resolveTargetThemeForDark(true)
            } else {
                Theme.getTheme("Blue") ?: Theme.resolveTargetThemeForDark(false)
            }
        } else if (presetId == SCHEME_AUTO_RUST) {
            Theme.selectedAutoNightType = if (Build.VERSION.SDK_INT >= 29) {
                Theme.AUTO_NIGHT_TYPE_SYSTEM
            } else {
                Theme.AUTO_NIGHT_TYPE_NONE
            }
            Theme.saveAutoNightThemeConfig()
            targetDark = if (Theme.selectedAutoNightType == Theme.AUTO_NIGHT_TYPE_SYSTEM) isSystemDark() else false
            targetTheme = if (targetDark) {
                Theme.getTheme("Dark Blue") ?: Theme.resolveTargetThemeForDark(true)
            } else {
                Theme.getTheme("Blue") ?: Theme.resolveTargetThemeForDark(false)
            }
        } else {
            val preset = RustEventDispatcher.themePreset(presetId)
            Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE
            Theme.saveAutoNightThemeConfig()
            targetDark = preset?.dark ?: Theme.isCurrentThemeDark()
            targetTheme = if (targetDark) {
                Theme.getTheme("Dark Blue") ?: Theme.resolveTargetThemeForDark(true)
            } else {
                Theme.getTheme("Blue") ?: Theme.resolveTargetThemeForDark(false)
            }
            if (targetTheme != null && !targetDark) {
                Theme.setCurrentDayTheme(targetTheme)
            }
        }
        if (targetTheme != null) {
            ApplicationLoader.applicationContext
                ?.getSharedPreferences("themeconfig", android.content.Context.MODE_PRIVATE)
                ?.edit()
                ?.putString(if (targetDark) "lastDarkTheme" else "lastDayTheme", targetTheme.key)
                ?.apply()
        }
        if (targetTheme == null) {
            Theme.refreshThemeColors(true, false)
            return
        }
        org.telegram.ui.DialogsActivity.switchingTheme = false
        val launch = LaunchActivity.instance
        if (useReveal && anchorView != null && anchorView.isAttachedToWindow && launch != null) {
            Theme.switchThemeWithReveal(targetTheme, targetDark, -1, anchorView)
        } else {
            animateSmoothCrossfade(fragment, targetTheme, targetDark)
        }
    }

    @JvmStatic
    fun applyCustomAccent(accentArgb: Int, fragment: BaseFragment?) {
        CherrygramAppearanceConfig.customAccentArgb = accentArgb
        if (CherrygramAppearanceConfig.colorSchemeId.isEmpty()) {
            CherrygramAppearanceConfig.colorSchemeId = SCHEME_AUTO_RUST
        }
        val activeTheme = Theme.getActiveTheme() ?: Theme.resolveTargetThemeForDark(Theme.isCurrentThemeDark()) ?: return
        animateSmoothCrossfade(fragment, activeTheme, Theme.isCurrentThemeNight())
    }

    @JvmStatic
    fun toggleDayNightSmooth(fragment: BaseFragment?, toDark: Boolean, anchorView: View?) {
        prepareForDayNightToggle()
        val targetTheme = Theme.resolveTargetThemeForDark(toDark) ?: return
        if (fragment != null) {
            Theme.turnOffAutoNight(fragment)
        }
        if (anchorView != null && anchorView.isAttachedToWindow && LaunchActivity.instance != null) {
            val pos = IntArray(2)
            anchorView.getLocationInWindow(pos)
            pos[0] += anchorView.measuredWidth / 2
            pos[1] += anchorView.measuredHeight / 2
            val lottieAnchor = anchorView as? org.telegram.ui.Components.RLottieImageView
            NotificationCenter.getGlobalInstance().postNotificationName(
                NotificationCenter.needSetDayNightTheme,
                targetTheme, toDark, pos, -1, toDark, lottieAnchor
            )
        } else {
            animateSmoothCrossfade(fragment, targetTheme, toDark)
        }
    }

    private fun animateSmoothCrossfade(fragment: BaseFragment?, targetTheme: Theme.ThemeInfo?, nightTheme: Boolean) {
        val theme = targetTheme ?: Theme.getActiveTheme()
        val launch = LaunchActivity.instance
        val layout = fragment?.parentLayout ?: launch?.actionBarLayout
        if (layout == null || theme == null) {
            Theme.refreshThemeColors(true, false)
            return
        }
        val settings = INavigationLayout.ThemeAnimationSettings(theme, -1, nightTheme, false).apply {
            applyTheme = true
            applyTrulyTheme = true
            duration = 260L
            afterAnimationRunnable = Runnable {
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.themeAccentListUpdated)
                launch?.checkSystemBarColors(false, true, true)
            }
        }
        layout.animateThemedValues(settings) {
            launch?.checkSystemBarColors(false, true, true)
        }
        if (AndroidUtilities.isTablet() && launch != null) {
            launch.rightActionBarLayout?.let { right ->
                if (right !== layout) {
                    val s = INavigationLayout.ThemeAnimationSettings(theme, -1, nightTheme, false).apply {
                        applyTheme = true
                        applyTrulyTheme = true
                        duration = 260L
                    }
                    right.animateThemedValues(s, null)
                }
            }
            launch.layersActionBarLayout?.let { layers ->
                if (layers !== layout) {
                    val s = INavigationLayout.ThemeAnimationSettings(theme, -1, nightTheme, false).apply {
                        applyTheme = true
                        applyTrulyTheme = true
                        duration = 260L
                    }
                    layers.animateThemedValues(s, null)
                }
            }
        }
    }

    @JvmStatic
    fun showUiStyleDialog(fragment: BaseFragment, view: View?, onUpdated: Runnable?) {
        val context = fragment.context ?: return
        val keys = ArrayList<String>().apply {
            add(getString(R.string.Default))
            add(getString(R.string.RG_UiStyle_MUIUX))
            add(getString(R.string.RG_UiStyle_AIOS))
        }
        val values = arrayListOf(UI_STYLE_DEFAULT, UI_STYLE_MUIUX, UI_STYLE_AIOS)
        val idx = values.indexOf(CherrygramAppearanceConfig.uiStyle).coerceAtLeast(0)
        PopupHelper.show(keys, getString(R.string.RG_UiStyle), idx, context) { i ->
            val selectedStyle = values[i]
            applyUiStyle(selectedStyle, fragment)
            if (view != null) {
                SettingsHelper.updateButtonValue(view, getUiStyleTitle(selectedStyle))
            }
            onUpdated?.run()
        }
    }

    @JvmStatic
    fun showColorSchemeDialog(fragment: BaseFragment, view: View?, onUpdated: Runnable?) {
        fragment.presentFragment(RustThemePickerActivity())
    }

    @JvmStatic
    fun applyBubbleRadius(radiusDp: Int, rebuild: Boolean = true) {
        val clamped = radiusDp.coerceIn(4, 24)
        SharedConfig.bubbleRadius = clamped
        MessagesController.getGlobalMainSettings().edit().putInt("bubbleRadius", clamped).commit()
        if (rebuild) {
            Theme.applyCommonTheme()
        }
    }

    @JvmStatic
    fun applyActiveColorSchemeToSparseArray(colors: SparseIntArray) {
        val rawPresetId = CherrygramAppearanceConfig.colorSchemeId
        val uiStyle = CherrygramAppearanceConfig.uiStyle
        val customAccent = CherrygramAppearanceConfig.customAccentArgb
        val currentDark = Theme.isCurrentThemeDark()
        if (uiStyle == UI_STYLE_MUIUX && (rawPresetId.isEmpty() || rawPresetId == SCHEME_AUTO_RUST)) {
            applyMiuixColorSchemeToSparseArray(colors, currentDark, customAccent)
            return
        }
        if (uiStyle == UI_STYLE_DEFAULT && (rawPresetId.isEmpty() || rawPresetId == SCHEME_AUTO_RUST)) {
            applyMaterialExpressiveColorSchemeToSparseArray(colors, currentDark, customAccent)
            return
        }
        val presetId = if (rawPresetId == SCHEME_AUTO_RUST) {
            if (currentDark) "oled_black" else "catppuccin_latte"
        } else {
            rawPresetId
        }
        if (presetId.isEmpty() && customAccent == 0) {
            return
        }
        if (!RustEventDispatcher.ensureInitialized()) {
            return
        }
        val effectiveDark = if (rawPresetId != SCHEME_AUTO_RUST && presetId.isNotEmpty()) {
            RustEventDispatcher.themePreset(presetId)?.dark ?: currentDark
        } else {
            currentDark
        }
        val sheet = RustEventDispatcher.compileStyleSheet(
            uiStyle,
            effectiveDark,
            presetId,
            customAccent
        ) ?: return

        val canvas = sheet.canvasArgb.toInt()
        val surface = sheet.surfaceArgb.toInt()
        val card = sheet.cardArgb.toInt()
        val textPrimary = sheet.textPrimaryArgb.toInt()
        val textSecondary = sheet.textSecondaryArgb.toInt()
        val accent = sheet.accentArgb.toInt()
        val bubbleOut = sheet.bubbleOutArgb.toInt()
        val bubbleIn = sheet.bubbleInArgb.toInt()
        val actionBar = sheet.actionBarArgb.toInt()
        val divider = sheet.dividerArgb.toInt()
        val badgeText = sheet.badgeTextArgb.toInt()
        val wpTop = sheet.wallpaperTopArgb.toInt()
        val wpBottom = sheet.wallpaperBottomArgb.toInt()
        val inputBg = sheet.inputBgArgb.toInt()
        val selector = sheet.selectorArgb.toInt()
        val tabActive = sheet.tabActiveArgb.toInt()
        val tabInactive = sheet.tabInactiveArgb.toInt()

        if (presetId.isEmpty()) {
            colors.put(Theme.key_windowBackgroundWhite, surface)
            colors.put(Theme.key_windowBackgroundGray, canvas)
            colors.put(Theme.key_actionBarDefault, actionBar)
            colors.put(Theme.key_actionBarDefaultArchived, actionBar)
            colors.put(Theme.key_chat_topPanelBackground, actionBar)
            colors.put(Theme.key_glass_targetMainTabs, surface)
            colors.put(Theme.key_glass_targetMainTopPanel, actionBar)
            colors.put(Theme.key_divider, divider)
            colors.put(Theme.key_listSelector, selector)
            colors.put(Theme.key_chat_messagePanelBackground, surface)
            colors.put(Theme.key_chat_wallpaper, canvas)
            colors.put(Theme.key_chat_wallpaper_gradient_to1, wpTop)
            colors.put(Theme.key_chat_wallpaper_gradient_to2, wpBottom)
            colors.put(Theme.key_chat_wallpaper_gradient_to3, canvas)
            colors.put(Theme.key_graySection, canvas)
            colors.put(Theme.key_undo_background, card)
            colors.put(Theme.key_undo_infoColor, textPrimary)
            colors.put(Theme.key_undo_cancelColor, accent)
            colors.put(Theme.key_chat_gifSaveHintBackground, card)
            colors.put(Theme.key_chat_gifSaveHintText, textPrimary)
            colors.put(Theme.key_checkbox, accent)
            colors.put(Theme.key_checkboxCheck, badgeText)
            colors.put(Theme.key_checkboxSquareBackground, accent)
            colors.put(Theme.key_checkboxSquareUnchecked, textSecondary)
            colors.put(Theme.key_checkboxSquareCheck, badgeText)
            colors.put(Theme.key_checkboxSquareDisabled, divider)
            colors.put(Theme.key_dialogCheckboxSquareBackground, accent)
            colors.put(Theme.key_dialogCheckboxSquareUnchecked, textSecondary)
            colors.put(Theme.key_dialogCheckboxSquareCheck, badgeText)
            colors.put(Theme.key_dialogCheckboxSquareDisabled, divider)
            colors.put(Theme.key_radioBackground, textSecondary)
            colors.put(Theme.key_radioBackgroundChecked, accent)
            colors.put(Theme.key_dialogRadioBackground, textSecondary)
            colors.put(Theme.key_dialogRadioBackgroundChecked, accent)
            colors.put(Theme.key_dialogButton, accent)
            return
        }

        colors.put(Theme.key_chat_topPanelBackground, actionBar)
        colors.put(Theme.key_glass_targetMainTabs, surface)
        colors.put(Theme.key_glass_targetMainTopPanel, surface)
        colors.put(Theme.key_chat_compact_glassOutline, Theme.multAlpha(divider, 0.55f))
        colors.put(Theme.key_chat_compact_glassHairline, Theme.multAlpha(textPrimary, if (sheet.dark) 0.10f else 0.06f))
        colors.put(Theme.key_chat_compact_glassShadow, if (sheet.dark) 0x28000000 else 0x16000000)
        colors.put(Theme.key_chat_compact_inputGlassOutline, Theme.multAlpha(divider, 0.65f))

        colors.put(Theme.key_windowBackgroundWhite, surface)
        colors.put(Theme.key_windowBackgroundGray, canvas)
        colors.put(Theme.key_windowBackgroundGrayShadow, divider)
        colors.put(Theme.key_graySection, canvas)
        colors.put(Theme.key_graySectionText, textSecondary)
        colors.put(Theme.key_listSelector, selector)

        colors.put(Theme.key_windowBackgroundWhiteBlackText, textPrimary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText2, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText3, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText4, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText5, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText6, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText7, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText8, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText2, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText3, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText4, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText5, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText6, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText7, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueHeader, accent)
        colors.put(Theme.key_windowBackgroundWhiteLinkText, accent)
        colors.put(Theme.key_windowBackgroundWhiteLinkSelection, selector)
        colors.put(Theme.key_windowBackgroundWhiteValueText, accent)
        colors.put(Theme.key_windowBackgroundWhiteHintText, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteInputField, divider)
        colors.put(Theme.key_windowBackgroundWhiteInputFieldActivated, accent)
        colors.put(Theme.key_emptyListPlaceholder, textSecondary)

        val actionBarText = if (sheet.dark || !isLightColor(actionBar)) 0xFFFFFFFF.toInt() else 0xFF1C1C1E.toInt()
        val actionBarSubText = if (sheet.dark || !isLightColor(actionBar)) 0xB8FFFFFF.toInt() else textSecondary

        colors.put(Theme.key_actionBarDefault, actionBar)
        colors.put(Theme.key_actionBarDefaultArchived, actionBar)
        colors.put(Theme.key_actionBarDefaultTitle, actionBarText)
        colors.put(Theme.key_actionBarDefaultSubtitle, actionBarSubText)
        colors.put(Theme.key_actionBarDefaultIcon, actionBarText)
        colors.put(Theme.key_actionBarDefaultSelector, selector)
        colors.put(Theme.key_actionBarDefaultSearch, actionBarText)
        colors.put(Theme.key_actionBarDefaultSearchPlaceholder, actionBarSubText)
        colors.put(Theme.key_actionBarDefaultArchivedSearch, actionBarText)
        colors.put(Theme.key_actionBarDefaultArchivedTitle, actionBarText)
        colors.put(Theme.key_actionBarDefaultArchivedIcon, actionBarText)
        colors.put(Theme.key_actionBarDefaultSubmenuBackground, card)
        colors.put(Theme.key_actionBarDefaultSubmenuItem, textPrimary)
        colors.put(Theme.key_actionBarDefaultSubmenuItemIcon, accent)
        colors.put(Theme.key_actionBarTabActiveText, tabActive)
        colors.put(Theme.key_actionBarTabUnactiveText, tabInactive)
        colors.put(Theme.key_actionBarTabLine, tabActive)
        colors.put(Theme.key_actionBarActionModeDefault, surface)
        colors.put(Theme.key_actionBarActionModeDefaultTop, actionBar)
        colors.put(Theme.key_actionBarActionModeDefaultIcon, textPrimary)
        colors.put(Theme.key_actionBarActionModeDefaultSelector, selector)

        colors.put(Theme.key_divider, divider)
        colors.put(Theme.key_switchTrack, textSecondary)
        colors.put(Theme.key_switchTrackChecked, accent)
        colors.put(Theme.key_switch2Track, textSecondary)
        colors.put(Theme.key_switch2TrackChecked, accent)
        colors.put(Theme.key_switchTrackBlue, textSecondary)
        colors.put(Theme.key_switchTrackBlueChecked, accent)
        colors.put(Theme.key_switchTrackBlueThumb, surface)
        colors.put(Theme.key_switchTrackBlueThumbChecked, surface)
        colors.put(Theme.key_switchTrackBlueSelector, selector)
        colors.put(Theme.key_switchTrackBlueSelectorChecked, selector)
        colors.put(Theme.key_checkbox, accent)
        colors.put(Theme.key_checkboxCheck, badgeText)
        colors.put(Theme.key_checkboxSquareBackground, accent)
        colors.put(Theme.key_checkboxSquareUnchecked, textSecondary)
        colors.put(Theme.key_checkboxSquareCheck, badgeText)
        colors.put(Theme.key_checkboxSquareDisabled, divider)
        colors.put(Theme.key_dialogCheckboxSquareBackground, accent)
        colors.put(Theme.key_dialogCheckboxSquareUnchecked, textSecondary)
        colors.put(Theme.key_dialogCheckboxSquareCheck, badgeText)
        colors.put(Theme.key_dialogCheckboxSquareDisabled, divider)
        colors.put(Theme.key_undo_background, card)
        colors.put(Theme.key_undo_infoColor, textPrimary)
        colors.put(Theme.key_undo_cancelColor, accent)
        colors.put(Theme.key_chat_gifSaveHintBackground, card)
        colors.put(Theme.key_chat_gifSaveHintText, textPrimary)
        colors.put(Theme.key_radioBackground, textSecondary)
        colors.put(Theme.key_radioBackgroundChecked, accent)
        colors.put(Theme.key_dialogRadioBackground, textSecondary)
        colors.put(Theme.key_dialogRadioBackgroundChecked, accent)
        colors.put(Theme.key_dialogButton, accent)
        colors.put(Theme.key_dialogTextBlue2, accent)
        colors.put(Theme.key_windowBackgroundChecked, accent)
        colors.put(Theme.key_windowBackgroundCheckText, badgeText)

        colors.put(Theme.key_chats_name, textPrimary)
        colors.put(Theme.key_chats_secretName, accent)
        colors.put(Theme.key_chats_nameArchived, textSecondary)
        colors.put(Theme.key_chats_message, textSecondary)
        colors.put(Theme.key_chats_message_threeLines, textSecondary)
        colors.put(Theme.key_chats_messageArchived, textSecondary)
        colors.put(Theme.key_chats_date, textSecondary)
        colors.put(Theme.key_chats_pinnedOverlay, Theme.multAlpha(textPrimary, 0.04f))
        colors.put(Theme.key_chats_pinnedIcon, textSecondary)
        colors.put(Theme.key_chats_unreadCounter, accent)
        colors.put(Theme.key_chats_unreadCounterMuted, textSecondary)
        colors.put(Theme.key_chats_unreadCounterText, badgeText)
        colors.put(Theme.key_chats_actionBackground, accent)
        colors.put(Theme.key_chats_actionPressedBackground, Theme.multAlpha(accent, 0.8f))
        colors.put(Theme.key_chats_actionIcon, badgeText)
        colors.put(Theme.key_featuredStickers_addButton, accent)
        colors.put(Theme.key_featuredStickers_addButton2, accent)
        colors.put(Theme.key_featuredStickers_addButtonPressed, Theme.multAlpha(accent, 0.82f))
        colors.put(Theme.key_featuredStickers_buttonText, badgeText)
        colors.put(Theme.key_chats_sentCheck, accent)
        colors.put(Theme.key_chats_sentReadCheck, accent)
        colors.put(Theme.key_chats_sentClock, textSecondary)
        colors.put(Theme.key_chats_verifiedBackground, accent)
        colors.put(Theme.key_chats_verifiedCheck, badgeText)
        colors.put(Theme.key_profile_verifiedBackground, accent)
        colors.put(Theme.key_profile_verifiedCheck, badgeText)
        colors.put(Theme.key_windowBackgroundWhiteBlueButton, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueIcon, accent)
        colors.put(Theme.key_avatar_backgroundSaved, accent)
        colors.put(Theme.key_avatar_background2Saved, Theme.multAlpha(accent, 0.85f))
        colors.put(Theme.key_glass_defaultText, textPrimary)
        colors.put(Theme.key_glass_defaultIcon, textPrimary)
        colors.put(Theme.key_chats_menuBackground, surface)
        colors.put(Theme.key_chats_menuItemText, textPrimary)
        colors.put(Theme.key_chats_menuItemIcon, textSecondary)
        colors.put(Theme.key_chats_tabUnreadActiveBackground, accent)
        colors.put(Theme.key_chats_tabUnreadUnactiveBackground, textSecondary)
        colors.put(Theme.key_chats_onlineCircle, accent)
        colors.put(Theme.key_chats_muteIcon, textSecondary)
        colors.put(Theme.key_chats_mentionIcon, accent)
        colors.put(Theme.key_chats_secretIcon, accent)
        colors.put(Theme.key_chats_draft, accent)
        colors.put(Theme.key_windowBackgroundWhiteGrayIcon, textSecondary)
        colors.put(Theme.key_profile_title, textPrimary)
        colors.put(Theme.key_profile_status, accent)
        colors.put(Theme.key_profile_actionIcon, textPrimary)
        colors.put(Theme.key_profile_actionBackground, card)
        colors.put(Theme.key_profile_actionPressedBackground, selector)
        colors.put(Theme.key_profile_tabText, textSecondary)
        colors.put(Theme.key_profile_tabSelectedText, accent)
        colors.put(Theme.key_profile_tabSelectedLine, accent)
        colors.put(Theme.key_featuredStickers_buttonProgress, badgeText)
        colors.put(Theme.key_featuredStickers_unread, accent)
        colors.put(Theme.key_dialogFloatingButton, accent)
        colors.put(Theme.key_dialogFloatingButtonPressed, Theme.multAlpha(accent, 0.85f))
        colors.put(Theme.key_dialogFloatingIcon, badgeText)
        colors.put(Theme.key_switch2Track, textSecondary)
        colors.put(Theme.key_switch2TrackChecked, accent)
        colors.put(Theme.key_avatar_backgroundArchived, textSecondary)
        colors.put(Theme.key_chats_archiveBackground, accent)
        colors.put(Theme.key_chats_archivePinBackground, textSecondary)
        colors.put(Theme.key_chat_inAudioSeekbar, Theme.multAlpha(textSecondary, 0.35f))
        colors.put(Theme.key_chat_inAudioSeekbarFill, accent)
        colors.put(Theme.key_chat_outAudioSeekbar, Theme.multAlpha(if (sheet.dark) 0xFFFFFFFF.toInt() else accent, 0.35f))
        colors.put(Theme.key_chat_outAudioSeekbarFill, if (sheet.dark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_inVoiceSeekbar, Theme.multAlpha(textSecondary, 0.35f))
        colors.put(Theme.key_chat_inVoiceSeekbarFill, accent)
        colors.put(Theme.key_chat_outVoiceSeekbar, Theme.multAlpha(if (sheet.dark) 0xFFFFFFFF.toInt() else accent, 0.35f))
        colors.put(Theme.key_chat_outVoiceSeekbarFill, if (sheet.dark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_recordedVoiceBackground, accent)
        colors.put(Theme.key_chat_inLoader, accent)
        colors.put(Theme.key_chat_outLoader, if (sheet.dark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_serviceBackground, Theme.multAlpha(card, 0.82f))
        colors.put(Theme.key_chat_serviceText, textPrimary)
        colors.put(Theme.key_avatar_backgroundActionBarBlue, actionBar)
        colors.put(Theme.key_avatar_backgroundInProfileBlue, actionBar)
        colors.put(Theme.key_avatar_subtitleInProfileBlue, textSecondary)

        colors.put(Theme.key_chat_wallpaper, canvas)
        colors.put(Theme.key_chat_wallpaper_gradient_to1, wpTop)
        colors.put(Theme.key_chat_wallpaper_gradient_to2, wpBottom)
        colors.put(Theme.key_chat_wallpaper_gradient_to3, canvas)
        colors.put(Theme.key_chat_messagePanelBackground, surface)
        colors.put(Theme.key_chat_messagePanelShadow, divider)
        colors.put(Theme.key_chat_messagePanelText, textPrimary)
        colors.put(Theme.key_chat_messagePanelHint, textSecondary)
        colors.put(Theme.key_chat_messagePanelIcons, textSecondary)
        colors.put(Theme.key_chat_messagePanelSend, accent)
        colors.put(Theme.key_chat_emojiPanelBackground, surface)
        colors.put(Theme.key_chat_emojiPanelIcon, textSecondary)
        colors.put(Theme.key_chat_emojiPanelIconSelected, accent)
        colors.put(Theme.key_chat_inBubble, bubbleIn)
        colors.put(Theme.key_chat_inBubbleSelected, Theme.multAlpha(accent, 0.24f))
        colors.put(Theme.key_chat_inBubbleShadow, divider)
        colors.put(Theme.key_chat_outBubble, bubbleOut)
        colors.put(Theme.key_chat_outBubbleGradient1, bubbleOut)
        colors.put(Theme.key_chat_outBubbleGradient2, bubbleOut)
        colors.put(Theme.key_chat_outBubbleGradient3, 0)
        colors.put(Theme.key_chat_outBubbleGradientAnimated, 0)
        colors.put(Theme.key_chat_outBubbleSelected, Theme.multAlpha(accent, 0.36f))
        colors.put(Theme.key_chat_outBubbleGradientSelectedOverlay, Theme.multAlpha(accent, 0.24f))
        colors.put(Theme.key_chat_outBubbleShadow, divider)
        colors.put(Theme.key_chat_messageTextIn, textPrimary)
        colors.put(Theme.key_chat_messageTextOut, if (sheet.dark) 0xFFFFFFFF.toInt() else textPrimary)
        colors.put(Theme.key_chat_messageLinkIn, accent)
        colors.put(Theme.key_chat_messageLinkOut, if (sheet.dark) 0xFFFFD0B0.toInt() else accent)
        colors.put(Theme.key_chat_inTimeText, textSecondary)
        colors.put(Theme.key_chat_outTimeText, if (sheet.dark) 0xCCFFFFFF.toInt() else textSecondary)
        colors.put(Theme.key_chat_inTimeSelectedText, textPrimary)
        colors.put(Theme.key_chat_outTimeSelectedText, if (sheet.dark) 0xFFFFFFFF.toInt() else textPrimary)
        colors.put(Theme.key_chat_inReplyLine, accent)
        colors.put(Theme.key_chat_outReplyLine, accent)
        colors.put(Theme.key_chat_inReplyNameText, accent)
        colors.put(Theme.key_chat_outReplyNameText, if (sheet.dark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_inReplyMessageText, textPrimary)
        colors.put(Theme.key_chat_outReplyMessageText, if (sheet.dark) 0xFFE6E6E6.toInt() else textPrimary)
        colors.put(Theme.key_chat_inPreviewLine, accent)
        colors.put(Theme.key_chat_outPreviewLine, accent)
        colors.put(Theme.key_chat_outSentCheck, if (sheet.dark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_outSentCheckSelected, if (sheet.dark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_inSiteNameText, accent)
        colors.put(Theme.key_chat_outSiteNameText, if (sheet.dark) 0xFFFFD0B0.toInt() else accent)

        colors.put(Theme.key_dialogBackground, surface)
        colors.put(Theme.key_dialogBackgroundGray, canvas)
        colors.put(Theme.key_dialogTextBlack, textPrimary)
        colors.put(Theme.key_dialogTextLink, accent)
        colors.put(Theme.key_dialogTextGray, textSecondary)
        colors.put(Theme.key_dialogTextGray2, textSecondary)
        colors.put(Theme.key_dialogTextGray3, textSecondary)
        colors.put(Theme.key_dialogTextBlue, accent)
        colors.put(Theme.key_dialogTextBlue2, accent)
        colors.put(Theme.key_dialogButton, accent)
        colors.put(Theme.key_dialogButtonSelector, selector)
        colors.put(Theme.key_dialogIcon, textSecondary)
        colors.put(Theme.key_sheet_scrollUp, divider)
        colors.put(Theme.key_player_actionBarTitle, textPrimary)
        colors.put(Theme.key_player_actionBarSubtitle, textSecondary)
        colors.put(Theme.key_player_actionBarItems, textPrimary)
        colors.put(Theme.key_player_background, surface)
        colors.put(Theme.key_player_progress, accent)
        colors.put(Theme.key_player_progressBackground, divider)
        colors.put(Theme.key_player_progressCachedBackground, Theme.multAlpha(accent, 0.35f))
        colors.put(Theme.key_player_button, textPrimary)
        colors.put(Theme.key_profile_actionBackground, card)
    }

    private fun applyMiuixColorSchemeToSparseArray(colors: SparseIntArray, dark: Boolean, customAccent: Int) {
        // Exact upstream tokens from https://github.com/compose-miuix-ui/miuix Colors.kt
        val primary = if (customAccent != 0) customAccent else if (dark) 0xFF277AF7.toInt() else 0xFF3482FF.toInt()
        val onPrimary = 0xFFFFFFFF.toInt()
        val secondary = if (dark) 0xFF505050.toInt() else 0xFFE6E6E6.toInt()
        val secondaryContainer = if (dark) 0xFF434343.toInt() else 0xFFF0F0F0.toInt()
        val tertiaryContainer = if (dark) 0xFF2B3B54.toInt() else 0xFFEAF2FF.toInt()
        val surface = if (dark) 0xFF000000.toInt() else 0xFFF7F7F7.toInt()
        val surfaceContainer = if (dark) 0xFF242424.toInt() else 0xFFFFFFFF.toInt()
        val onSurface = if (dark) 0xFFF2F2F2.toInt() else 0xFF000000.toInt()
        val onSurfaceVariantSummary = if (dark) 0x80FFFFFF.toInt() else 0x99000000.toInt()
        val onSurfaceVariantActions = if (dark) 0x66FFFFFF.toInt() else 0x66000000.toInt()
        val dividerLine = if (dark) 0xFF393939.toInt() else 0xFFE0E0E0.toInt()
        val selector = if (dark) 0x1AFFFFFF else 0x0D000000
        val error = if (dark) 0xFFF12522.toInt() else 0xFFE94634.toInt()

        colors.put(Theme.key_windowBackgroundGray, surface)
        colors.put(Theme.key_windowBackgroundGrayShadow, dividerLine)
        colors.put(Theme.key_graySection, surface)
        colors.put(Theme.key_graySectionText, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhite, surfaceContainer)
        colors.put(Theme.key_windowBackgroundWhiteBlackText, onSurface)
        colors.put(Theme.key_windowBackgroundWhiteGrayText, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText2, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText3, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText4, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText5, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText6, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText7, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText8, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteGrayIcon, onSurfaceVariantActions)
        colors.put(Theme.key_windowBackgroundWhiteBlueText, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText2, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText3, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText4, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText5, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText6, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText7, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueHeader, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteLinkText, primary)
        colors.put(Theme.key_windowBackgroundWhiteValueText, onSurfaceVariantSummary)
        colors.put(Theme.key_windowBackgroundWhiteRedText, error)
        colors.put(Theme.key_windowBackgroundWhiteRedText2, error)
        colors.put(Theme.key_windowBackgroundWhiteRedText3, error)
        colors.put(Theme.key_windowBackgroundWhiteRedText4, error)
        colors.put(Theme.key_windowBackgroundWhiteRedText5, error)
        colors.put(Theme.key_listSelector, selector)
        colors.put(Theme.key_divider, dividerLine)

        colors.put(Theme.key_actionBarDefault, surface)
        colors.put(Theme.key_actionBarDefaultArchived, surface)
        colors.put(Theme.key_actionBarDefaultTitle, onSurface)
        colors.put(Theme.key_actionBarDefaultSubtitle, onSurfaceVariantSummary)
        colors.put(Theme.key_actionBarDefaultIcon, onSurface)
        colors.put(Theme.key_actionBarDefaultSelector, selector)
        colors.put(Theme.key_actionBarDefaultSearch, onSurface)
        colors.put(Theme.key_actionBarDefaultSearchPlaceholder, onSurfaceVariantSummary)
        colors.put(Theme.key_actionBarDefaultSubmenuBackground, surfaceContainer)
        colors.put(Theme.key_actionBarDefaultSubmenuItem, onSurface)
        colors.put(Theme.key_actionBarDefaultSubmenuItemIcon, onSurfaceVariantActions)
        colors.put(Theme.key_actionBarTabActiveText, primary)
        colors.put(Theme.key_actionBarTabUnactiveText, onSurfaceVariantSummary)
        colors.put(Theme.key_actionBarTabLine, primary)

        colors.put(Theme.key_switchTrack, secondary)
        colors.put(Theme.key_switchTrackChecked, primary)
        colors.put(Theme.key_switch2Track, secondary)
        colors.put(Theme.key_switch2TrackChecked, primary)
        colors.put(Theme.key_switchTrackBlue, secondary)
        colors.put(Theme.key_switchTrackBlueChecked, primary)
        colors.put(Theme.key_switchTrackBlueThumb, onPrimary)
        colors.put(Theme.key_switchTrackBlueThumbChecked, onPrimary)
        colors.put(Theme.key_checkbox, primary)
        colors.put(Theme.key_checkboxCheck, onPrimary)
        colors.put(Theme.key_checkboxSquareBackground, primary)
        colors.put(Theme.key_checkboxSquareUnchecked, onSurfaceVariantActions)
        colors.put(Theme.key_checkboxSquareCheck, onPrimary)
        colors.put(Theme.key_radioBackground, onSurfaceVariantActions)
        colors.put(Theme.key_radioBackgroundChecked, primary)

        colors.put(Theme.key_chats_name, onSurface)
        colors.put(Theme.key_chats_message, onSurfaceVariantSummary)
        colors.put(Theme.key_chats_message_threeLines, onSurfaceVariantSummary)
        colors.put(Theme.key_chats_date, onSurfaceVariantSummary)
        colors.put(Theme.key_chats_unreadCounter, primary)
        colors.put(Theme.key_chats_unreadCounterText, onPrimary)
        colors.put(Theme.key_chats_unreadCounterMuted, secondary)
        colors.put(Theme.key_chats_actionBackground, primary)
        colors.put(Theme.key_chats_actionIcon, onPrimary)
        colors.put(Theme.key_chats_sentCheck, primary)
        colors.put(Theme.key_chats_sentReadCheck, primary)
        colors.put(Theme.key_chats_menuBackground, surfaceContainer)
        colors.put(Theme.key_chats_menuItemText, onSurface)
        colors.put(Theme.key_chats_menuItemIcon, onSurfaceVariantActions)
        colors.put(Theme.key_chats_onlineCircle, primary)
        colors.put(Theme.key_chats_draft, error)

        colors.put(Theme.key_chat_topPanelBackground, surface)
        colors.put(Theme.key_chat_topPanelTitle, primary)
        colors.put(Theme.key_chat_topPanelMessage, onSurface)
        colors.put(Theme.key_chat_topPanelLine, primary)
        colors.put(Theme.key_chat_topPanelClose, onSurfaceVariantActions)
        colors.put(Theme.key_glass_targetMainTabs, surfaceContainer)
        colors.put(Theme.key_glass_targetMainTopPanel, surface)
        colors.put(Theme.key_chat_wallpaper, surface)
        colors.put(Theme.key_chat_wallpaper_gradient_to1, surface)
        colors.put(Theme.key_chat_wallpaper_gradient_to2, if (dark) 0xFF0A0A0D.toInt() else 0xFFF0F2F5.toInt())
        colors.put(Theme.key_chat_wallpaper_gradient_to3, surface)
        colors.put(Theme.key_chat_messagePanelBackground, surfaceContainer)
        colors.put(Theme.key_chat_messagePanelShadow, dividerLine)
        colors.put(Theme.key_chat_messagePanelText, onSurface)
        colors.put(Theme.key_chat_messagePanelHint, onSurfaceVariantSummary)
        colors.put(Theme.key_chat_messagePanelIcons, onSurfaceVariantActions)
        colors.put(Theme.key_chat_messagePanelSend, primary)
        colors.put(Theme.key_chat_inBubble, surfaceContainer)
        colors.put(Theme.key_chat_inBubbleShadow, dividerLine)
        colors.put(Theme.key_chat_outBubble, tertiaryContainer)
        colors.put(Theme.key_chat_outBubbleGradient1, tertiaryContainer)
        colors.put(Theme.key_chat_outBubbleGradient2, tertiaryContainer)
        colors.put(Theme.key_chat_outBubbleGradient3, 0)
        colors.put(Theme.key_chat_outBubbleGradientAnimated, 0)
        colors.put(Theme.key_chat_outBubbleShadow, dividerLine)
        colors.put(Theme.key_chat_messageTextIn, onSurface)
        colors.put(Theme.key_chat_messageTextOut, onSurface)
        colors.put(Theme.key_chat_messageLinkIn, primary)
        colors.put(Theme.key_chat_messageLinkOut, primary)
        colors.put(Theme.key_chat_inTimeText, onSurfaceVariantSummary)
        colors.put(Theme.key_chat_outTimeText, onSurfaceVariantSummary)
        colors.put(Theme.key_chat_inReplyLine, primary)
        colors.put(Theme.key_chat_outReplyLine, primary)
        colors.put(Theme.key_chat_inReplyNameText, primary)
        colors.put(Theme.key_chat_outReplyNameText, primary)
        colors.put(Theme.key_chat_outSentCheck, primary)
        colors.put(Theme.key_chat_outSentCheckSelected, primary)
        colors.put(Theme.key_chat_serviceBackground, secondaryContainer)
        colors.put(Theme.key_chat_serviceText, onSurface)

        colors.put(Theme.key_dialogBackground, surfaceContainer)
        colors.put(Theme.key_dialogBackgroundGray, surface)
        colors.put(Theme.key_dialogTextBlack, onSurface)
        colors.put(Theme.key_dialogTextGray, onSurfaceVariantSummary)
        colors.put(Theme.key_dialogTextGray2, onSurfaceVariantSummary)
        colors.put(Theme.key_dialogTextGray3, onSurfaceVariantSummary)
        colors.put(Theme.key_dialogTextLink, primary)
        colors.put(Theme.key_dialogTextBlue, primary)
        colors.put(Theme.key_dialogTextBlue2, primary)
        colors.put(Theme.key_dialogButton, primary)
        colors.put(Theme.key_dialogButtonSelector, selector)
        colors.put(Theme.key_dialogIcon, onSurfaceVariantActions)
        colors.put(Theme.key_sheet_scrollUp, dividerLine)
        colors.put(Theme.key_profile_title, onSurface)
        colors.put(Theme.key_profile_status, onSurfaceVariantSummary)
        colors.put(Theme.key_profile_actionIcon, onSurface)
        colors.put(Theme.key_profile_actionBackground, secondaryContainer)
        colors.put(Theme.key_profile_tabText, onSurfaceVariantSummary)
        colors.put(Theme.key_profile_tabSelectedText, primary)
        colors.put(Theme.key_profile_tabSelectedLine, primary)
        colors.put(Theme.key_dialogFloatingButton, primary)
        colors.put(Theme.key_dialogFloatingIcon, onPrimary)
    }

    private fun applyMaterialExpressiveColorSchemeToSparseArray(colors: SparseIntArray, dark: Boolean, customAccent: Int) {
        // Material 3 Expressive tonal surfaces with crisp high-contrast chat top panels & zero liquid glass
        val primary = if (customAccent != 0) customAccent else if (dark) 0xFFA8C7FA.toInt() else 0xFF0B57D0.toInt()
        val onPrimary = if (dark) 0xFF062E6F.toInt() else 0xFFFFFFFF.toInt()
        val primaryContainer = if (dark) 0xFF0842A0.toInt() else 0xFFD3E3FD.toInt()
        val onPrimaryContainer = if (dark) 0xFFD3E3FD.toInt() else 0xFF041E49.toInt()
        val surface = if (dark) 0xFF131314.toInt() else 0xFFF3F6FC.toInt()
        val surfaceContainer = if (dark) 0xFF1E1F20.toInt() else 0xFFFFFFFF.toInt()
        val surfaceContainerHigh = if (dark) 0xFF282A2C.toInt() else 0xFFE9EEF6.toInt()
        val onSurface = if (dark) 0xFFE3E3E3.toInt() else 0xFF1F1F1F.toInt()
        val onSurfaceVariant = if (dark) 0xFFC4C7C5.toInt() else 0xFF444746.toInt()
        val outlineVariant = if (dark) 0xFF444746.toInt() else 0xFFE0E2E0.toInt()
        val selector = (primary and 0x00FFFFFF) or 0x1F000000
        val error = if (dark) 0xFFF2B8B5.toInt() else 0xFFB3261E.toInt()

        colors.put(Theme.key_windowBackgroundGray, surface)
        colors.put(Theme.key_windowBackgroundGrayShadow, outlineVariant)
        colors.put(Theme.key_graySection, surface)
        colors.put(Theme.key_graySectionText, onSurfaceVariant)
        colors.put(Theme.key_windowBackgroundWhite, surfaceContainer)
        colors.put(Theme.key_windowBackgroundWhiteBlackText, onSurface)
        colors.put(Theme.key_windowBackgroundWhiteGrayText, onSurfaceVariant)
        colors.put(Theme.key_windowBackgroundWhiteGrayText2, onSurfaceVariant)
        colors.put(Theme.key_windowBackgroundWhiteGrayText3, onSurfaceVariant)
        colors.put(Theme.key_windowBackgroundWhiteGrayText4, onSurfaceVariant)
        colors.put(Theme.key_windowBackgroundWhiteGrayIcon, onSurfaceVariant)
        colors.put(Theme.key_windowBackgroundWhiteBlueText, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText2, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText4, primary)
        colors.put(Theme.key_windowBackgroundWhiteBlueHeader, primary)
        colors.put(Theme.key_windowBackgroundWhiteLinkText, primary)
        colors.put(Theme.key_windowBackgroundWhiteValueText, primary)
        colors.put(Theme.key_windowBackgroundWhiteRedText, error)
        colors.put(Theme.key_windowBackgroundWhiteRedText2, error)
        colors.put(Theme.key_listSelector, selector)
        colors.put(Theme.key_divider, outlineVariant)

        // Solid high-contrast top bars & chat top panels (never invisible/washed out)
        colors.put(Theme.key_actionBarDefault, surfaceContainerHigh)
        colors.put(Theme.key_actionBarDefaultArchived, surfaceContainerHigh)
        colors.put(Theme.key_actionBarDefaultTitle, onSurface)
        colors.put(Theme.key_actionBarDefaultSubtitle, onSurfaceVariant)
        colors.put(Theme.key_actionBarDefaultIcon, onSurface)
        colors.put(Theme.key_actionBarDefaultSelector, selector)
        colors.put(Theme.key_actionBarDefaultSubmenuBackground, surfaceContainerHigh)
        colors.put(Theme.key_actionBarDefaultSubmenuItem, onSurface)
        colors.put(Theme.key_actionBarDefaultSubmenuItemIcon, primary)
        colors.put(Theme.key_actionBarTabActiveText, primary)
        colors.put(Theme.key_actionBarTabUnactiveText, onSurfaceVariant)
        colors.put(Theme.key_actionBarTabLine, primary)

        colors.put(Theme.key_chat_topPanelBackground, surfaceContainerHigh)
        colors.put(Theme.key_chat_topPanelTitle, primary)
        colors.put(Theme.key_chat_topPanelMessage, onSurface)
        colors.put(Theme.key_chat_topPanelLine, primary)
        colors.put(Theme.key_chat_topPanelClose, onSurfaceVariant)
        colors.put(Theme.key_glass_targetMainTabs, surfaceContainerHigh)
        colors.put(Theme.key_glass_targetMainTopPanel, surfaceContainerHigh)

        colors.put(Theme.key_switchTrack, outlineVariant)
        colors.put(Theme.key_switchTrackChecked, primary)
        colors.put(Theme.key_switch2Track, outlineVariant)
        colors.put(Theme.key_switch2TrackChecked, primary)
        colors.put(Theme.key_switchTrackBlue, outlineVariant)
        colors.put(Theme.key_switchTrackBlueChecked, primary)
        colors.put(Theme.key_switchTrackBlueThumb, onPrimary)
        colors.put(Theme.key_switchTrackBlueThumbChecked, onPrimary)
        colors.put(Theme.key_checkbox, primary)
        colors.put(Theme.key_checkboxCheck, onPrimary)
        colors.put(Theme.key_chats_name, onSurface)
        colors.put(Theme.key_chats_message, onSurfaceVariant)
        colors.put(Theme.key_chats_date, onSurfaceVariant)
        colors.put(Theme.key_chats_unreadCounter, primary)
        colors.put(Theme.key_chats_unreadCounterText, onPrimary)
        colors.put(Theme.key_chats_actionBackground, primaryContainer)
        colors.put(Theme.key_chats_actionIcon, onPrimaryContainer)
        colors.put(Theme.key_chats_sentCheck, primary)
        colors.put(Theme.key_chats_sentReadCheck, primary)
        colors.put(Theme.key_chats_onlineCircle, primary)

        colors.put(Theme.key_chat_wallpaper, surface)
        colors.put(Theme.key_chat_wallpaper_gradient_to1, surface)
        colors.put(Theme.key_chat_wallpaper_gradient_to2, surfaceContainerHigh)
        colors.put(Theme.key_chat_wallpaper_gradient_to3, surface)
        colors.put(Theme.key_chat_messagePanelBackground, surfaceContainer)
        colors.put(Theme.key_chat_messagePanelShadow, outlineVariant)
        colors.put(Theme.key_chat_messagePanelText, onSurface)
        colors.put(Theme.key_chat_messagePanelHint, onSurfaceVariant)
        colors.put(Theme.key_chat_messagePanelIcons, onSurfaceVariant)
        colors.put(Theme.key_chat_messagePanelSend, primary)
        colors.put(Theme.key_chat_inBubble, surfaceContainer)
        colors.put(Theme.key_chat_inBubbleShadow, outlineVariant)
        colors.put(Theme.key_chat_outBubble, primaryContainer)
        colors.put(Theme.key_chat_outBubbleGradient1, primaryContainer)
        colors.put(Theme.key_chat_outBubbleGradient2, primaryContainer)
        colors.put(Theme.key_chat_outBubbleGradient3, 0)
        colors.put(Theme.key_chat_outBubbleGradientAnimated, 0)
        colors.put(Theme.key_chat_messageTextIn, onSurface)
        colors.put(Theme.key_chat_messageTextOut, onPrimaryContainer)
        colors.put(Theme.key_chat_inReplyLine, primary)
        colors.put(Theme.key_chat_outReplyLine, primary)
        colors.put(Theme.key_chat_serviceBackground, surfaceContainerHigh)
        colors.put(Theme.key_chat_serviceText, onSurface)

        colors.put(Theme.key_dialogBackground, surfaceContainerHigh)
        colors.put(Theme.key_dialogBackgroundGray, surface)
        colors.put(Theme.key_dialogTextBlack, onSurface)
        colors.put(Theme.key_dialogTextGray, onSurfaceVariant)
        colors.put(Theme.key_dialogTextLink, primary)
        colors.put(Theme.key_dialogButton, primary)
        colors.put(Theme.key_dialogButtonSelector, selector)
        colors.put(Theme.key_dialogFloatingButton, primaryContainer)
        colors.put(Theme.key_dialogFloatingIcon, onPrimaryContainer)
    }

    private fun isLightColor(color: Int): Boolean {
        val r = ((color shr 16) and 0xFF) / 255.0
        val g = ((color shr 8) and 0xFF) / 255.0
        val b = (color and 0xFF) / 255.0
        return (0.2126 * r + 0.7152 * g + 0.0722 * b) > 0.55
    }
}
