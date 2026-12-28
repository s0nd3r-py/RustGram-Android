package me.s0nd3r.rustgram.core

import android.os.Build
import android.util.SparseIntArray
import android.view.View
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.design.InterfaceStyle
import me.s0nd3r.rustgram.design.MaterialExpressiveTokens
import me.s0nd3r.rustgram.design.StylePalettes
import me.s0nd3r.rustgram.design.ThemeHairline
import org.telegram.messenger.LocaleController
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.INavigationLayout
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.LaunchActivity
import org.telegram.utils.glass.GlassEngine
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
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
    val accentArgb: Int,
    val wallpaperGradient1: Int = 0,
    val wallpaperGradient2: Int = 0,
    val wallpaperGradient3: Int = 0,
    val useBaseWallpaper: Boolean = false
)

object RustThemeController {

    const val UI_STYLE_DEFAULT = CherrygramAppearanceConfig.UI_STYLE_DEFAULT
    const val UI_STYLE_MIUIX = CherrygramAppearanceConfig.UI_STYLE_MIUIX
    const val UI_STYLE_AIOS = CherrygramAppearanceConfig.UI_STYLE_AIOS
    const val UI_STYLE_MATERIAL3 = CherrygramAppearanceConfig.UI_STYLE_MATERIAL3
    const val SCHEME_AUTO_RUST = "rust_auto"
    // Also resolves Build 224's Material-only Mint preference.
    const val SCHEME_MATERIAL_MINT = "material_mint"

    @JvmStatic
    fun selectedPickerId(): String = CherrygramAppearanceConfig.effectiveColorSchemeId

    private fun family(id: String) = StylePalettes.find(InterfaceStyle.current(), id)

    private fun displayName(preset: StylePalettes.Preset) =
        if (LocaleController.getInstance().currentLocale.language == "ru") preset.ruName else preset.name

    @JvmStatic
    fun getUiStyleTitle(styleId: Int): String {
        return when (styleId) {
            UI_STYLE_DEFAULT -> getString(R.string.Default)
            UI_STYLE_MIUIX -> getString(R.string.RG_UiStyle_MIUIX)
            UI_STYLE_MATERIAL3 -> getString(R.string.RG_UiStyle_Material3)
            else -> getString(R.string.RG_UiStyle_AIOS)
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

    private fun pairedItem(id: String, title: String, dark: Boolean, roles: StylePalettes.Roles) =
        PickerPresetItem(id, title, dark, roles.background, roles.surface, roles.background,
            roles.incoming, roles.outgoing, roles.primary, useBaseWallpaper = true)

    // Fixed Rust presets have no day/night counterpart. Use the same compiled sheet as the chat,
    // and keep one immutable copy instead of crossing JNI on every RecyclerView bind.
    @Volatile private var fixedPickerItems: List<PickerPresetItem>? = null

    private fun fixedItems(): List<PickerPresetItem> {
        fixedPickerItems?.let { return it }
        val source = getAvailablePresets()
        val items = source.mapNotNull { preset ->
            val sheet = RustEventDispatcher.compileStyleSheet(UI_STYLE_AIOS, preset.dark, preset.id, 0)
                ?: return@mapNotNull null
            PickerPresetItem(preset.id, preset.name, preset.dark, sheet.canvasArgb.toInt(),
                sheet.surfaceArgb.toInt(), sheet.actionBarArgb.toInt(), sheet.bubbleInArgb.toInt(),
                sheet.bubbleOutArgb.toInt(), sheet.accentArgb.toInt(), sheet.wallpaperTopArgb.toInt(),
                sheet.wallpaperBottomArgb.toInt(), sheet.canvasArgb.toInt())
        }
        // JNI may not be ready during cold startup. Don't cache a partial or empty result.
        if (items.isNotEmpty() && items.size == source.size) fixedPickerItems = items
        return items
    }

    @JvmStatic
    fun getPickerPresetItems(): List<PickerPresetItem> {
        val dark = Theme.isCurrentThemeDark()
        val paired = StylePalettes.forStyle(InterfaceStyle.current()).orEmpty().map {
            pairedItem(it.id, displayName(it), dark, it.colors(dark))
        }
        return paired + fixedItems().filter { it.dark == dark }
    }

    @JvmStatic
    fun getAutoPickerItem(): PickerPresetItem {
        val dark = Theme.isCurrentThemeDark()
        val title = getString(R.string.QualityAuto)
        if (InterfaceStyle.isMaterial()) {
            return pairedItem(SCHEME_AUTO_RUST, title, dark, InterfaceStyle.autoMaterialRoles(dark))
        }
        return fixedItems().firstOrNull { it.id == autoPresetId(dark) }
            ?.copy(id = SCHEME_AUTO_RUST, name = title) ?: PickerPresetItem(SCHEME_AUTO_RUST, title, dark,
                Theme.getColor(Theme.key_windowBackgroundGray), Theme.getColor(Theme.key_windowBackgroundWhite),
                Theme.getColor(Theme.key_actionBarDefault), Theme.getColor(Theme.key_chat_inBubble),
                Theme.getColor(Theme.key_chat_outBubble), Theme.getColor(Theme.key_windowBackgroundWhiteBlueText))
    }

    private fun autoPresetId(dark: Boolean) = if (dark) "oled_black" else "github_light"

    // Telegram deliberately skips palette overlays on imported .attheme files. Move to a stock
    // base of the same brightness when the user explicitly switches away from an imported file.
    private fun baseForPalette(): Theme.ThemeInfo? {
        val current = Theme.getActiveTheme()
        if (current != null && current.pathToFile.isNullOrEmpty()) return current
        val dark = Theme.isCurrentThemeDark()
        return Theme.getTheme(if (dark) "Dark Blue" else "Blue") ?: Theme.resolveTargetThemeForDark(dark)
    }

    @JvmStatic
    fun getActiveSchemeName(): String {
        val id = selectedPickerId()
        family(id)?.let { return displayName(it) }
        if (id == SCHEME_AUTO_RUST) {
            if (InterfaceStyle.isModern()) {
                val label = if (InterfaceStyle.isMaterial() && Build.VERSION.SDK_INT >= 31) R.string.RG_MaterialDynamic else R.string.QualityAuto
                return getUiStyleTitle(InterfaceStyle.current()) + " · " + getString(label)
            }
            return getString(R.string.QualityAuto)
        }
        if (id.isEmpty()) {
            return getString(R.string.Default)
        }
        val preset = RustEventDispatcher.themePreset(id)
        return preset?.name ?: getString(R.string.Default)
    }

    @JvmStatic
    fun applyUiStyle(styleId: Int, fragment: BaseFragment?) {
        val previousFont = CherrygramAppearanceConfig.customFont
        CherrygramAppearanceConfig.uiStyle = InterfaceStyle.normalize(styleId)
        InterfaceStyle.changed()
        if (previousFont != CherrygramAppearanceConfig.customFont) {
            // Style defaults can change the effective font without saving a font choice.
            // Match applyCustomFont's native cache/resource refresh; its own caches
            // already include the font ID, whereas AndroidUtilities caches by asset path.
            AndroidUtilities.clearTypefaceCache()
            ApplicationLoader.applicationContext?.let { Theme.reloadAllResources(it) }
        }
        GlassEngine.getCurrentGlassSettings()
        val activeTheme = Theme.getActiveTheme()
        val fixedPolarity = resolveStartupDarkOverride()
        if (fixedPolarity != -1) {
            val dark = fixedPolarity == 1
            val target = activeTheme?.takeIf { it.isDark() == dark } ?: Theme.resolveTargetThemeForDark(dark)
            // ActionBarLayout normally saves the theme during a crossfade. A restored
            // legacy palette only needs a matching base for this style.
            if (target != null) {
                Theme.applyTheme(target, false, dark)
                animateSmoothCrossfade(fragment, target, dark, alreadyApplied = true)
                return
            }
        }
        animateSmoothCrossfade(fragment, activeTheme, Theme.isCurrentThemeDark())
    }

    @JvmStatic
    fun resolveStartupDarkOverride(): Int {
        val rawPresetId = selectedPickerId()
        if (rawPresetId.isEmpty() || rawPresetId == SCHEME_AUTO_RUST || family(rawPresetId) != null) {
            return -1
        }
        val preset = RustEventDispatcher.themePreset(rawPresetId)
        if (preset != null) {
            return if (preset.dark) 1 else 0
        }
        return when (rawPresetId) {
            "oled_black" -> 1
            "github_light" -> 0
            else -> -1
        }
    }

    @JvmStatic
    fun hasCustomRustScheme(): Boolean {
        return selectedPickerId().isNotEmpty()
    }

    @JvmStatic
    fun hasFixedRustScheme(): Boolean {
        val id = selectedPickerId()
        return id.isNotEmpty() && id != SCHEME_AUTO_RUST
    }

    @JvmStatic
    fun clearCustomSchemeForStockTheme() {
        CherrygramAppearanceConfig.paletteEnabled = false
    }

    @JvmStatic
    fun prepareForDayNightToggle() {
        val id = selectedPickerId()
        if (id.isNotEmpty() && id != SCHEME_AUTO_RUST && family(id) == null) {
            CherrygramAppearanceConfig.savePalette(SCHEME_AUTO_RUST, CherrygramAppearanceConfig.effectiveCustomAccentArgb)
        }
    }

    @JvmStatic
    fun applyColorScheme(presetId: String, fragment: BaseFragment?) {
        applyColorScheme(presetId, fragment, null, false)
    }

    @JvmStatic
    @JvmOverloads
    fun applyColorScheme(presetId: String, fragment: BaseFragment?, anchorView: View?, useReveal: Boolean = true) {
        val paired = family(presetId) != null
        val keepDayNight = paired || presetId == SCHEME_AUTO_RUST
        if (!paired && presetId.isNotEmpty() && presetId != SCHEME_AUTO_RUST &&
            RustEventDispatcher.themePreset(presetId) == null) return
        val restoredAccent = if (!CherrygramAppearanceConfig.paletteEnabled &&
            presetId == CherrygramAppearanceConfig.colorSchemeId) CherrygramAppearanceConfig.customAccentArgb else 0
        CherrygramAppearanceConfig.savePalette(presetId, restoredAccent)
        val targetDark: Boolean
        val targetTheme: Theme.ThemeInfo?
        if (keepDayNight) {
            // Palette and day/night policy are independent. Preserve the current theme's
            // wallpaper, schedule and manual day/night choice when switching families.
            targetDark = Theme.isCurrentThemeDark()
            targetTheme = baseForPalette()
        } else if (presetId.isEmpty()) {
            Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE
            Theme.saveAutoNightThemeConfig()
            targetDark = Theme.isCurrentThemeDark()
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
        if (!keepDayNight && targetTheme != null) {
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
        CherrygramAppearanceConfig.savePalette(selectedPickerId().ifEmpty { SCHEME_AUTO_RUST }, accentArgb)
        val activeTheme = baseForPalette() ?: return
        animateSmoothCrossfade(fragment, activeTheme, Theme.isCurrentThemeDark())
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

    private fun animateSmoothCrossfade(fragment: BaseFragment?, targetTheme: Theme.ThemeInfo?, nightTheme: Boolean,
                                       alreadyApplied: Boolean = false) {
        val theme = targetTheme ?: Theme.getActiveTheme()
        val launch = LaunchActivity.instance
        val layout = fragment?.parentLayout ?: launch?.actionBarLayout
        if (layout == null || theme == null) {
            Theme.refreshThemeColors(true, false)
            return
        }
        val transitionDuration = when {
            !InterfaceStyle.isMaterial() -> 260L
            Build.VERSION.SDK_INT >= 26 && !android.animation.ValueAnimator.areAnimatorsEnabled() -> 0L
            else -> MaterialExpressiveTokens.STANDARD_MS.toLong()
        }
        val settings = INavigationLayout.ThemeAnimationSettings(theme, -1, nightTheme, false).apply {
            applyTheme = true
            applyTrulyTheme = !alreadyApplied
            duration = transitionDuration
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
                        applyTrulyTheme = !alreadyApplied
                        duration = transitionDuration
                    }
                    right.animateThemedValues(s, null)
                }
            }
            launch.layersActionBarLayout?.let { layers ->
                if (layers !== layout) {
                    val s = INavigationLayout.ThemeAnimationSettings(theme, -1, nightTheme, false).apply {
                        applyTheme = true
                        applyTrulyTheme = !alreadyApplied
                        duration = transitionDuration
                    }
                    layers.animateThemedValues(s, null)
                }
            }
        }
    }

    @JvmStatic
    fun showUiStyleDialog(fragment: BaseFragment, view: View?, onUpdated: Runnable?) {
        val context = fragment.context ?: return
        val selected = InterfaceStyle.current()
        fun select(selectedStyle: Int) {
            if (selectedStyle == selected) return
            applyUiStyle(selectedStyle, fragment)
            if (view != null) {
                SettingsHelper.updateButtonValue(view, getUiStyleTitle(selectedStyle))
            }
            onUpdated?.run()
        }
        if (InterfaceStyle.isModern() && InterfaceStyle.showPicker(fragment, selected, ::select)) return
        val values = InterfaceStyle.pickerIds
        val keys = values.mapTo(ArrayList(), ::getUiStyleTitle)
        PopupHelper.show(keys, getString(R.string.RG_UiStyle), values.indexOf(selected), context) { i ->
            select(values[i])
        }
    }

    @JvmStatic
    fun showColorSchemeDialog(fragment: BaseFragment, view: View?, onUpdated: Runnable?) {
        fragment.presentFragment(org.telegram.ui.ThemeActivity(org.telegram.ui.ThemeActivity.THEME_TYPE_BASIC))
    }

    @JvmStatic
    fun applyBubbleRadius(radiusDp: Int, rebuild: Boolean = true) {
        val clamped = radiusDp.coerceIn(0, 24)
        val changed = SharedConfig.bubbleRadius != clamped
        SharedConfig.bubbleRadius = clamped
        if (changed) {
            MessagesController.getGlobalMainSettings().edit().putInt("bubbleRadius", clamped).apply()
        }
        if (rebuild && changed) {
            Theme.applyCommonTheme()
        }
    }

    @JvmStatic
    fun applyActiveColorSchemeToSparseArray(colors: SparseIntArray) {
        val dark = Theme.isCurrentThemeDark()
        val id = selectedPickerId()
        val paired = family(id)
        if (paired != null) {
            InterfaceStyle.applyColors(colors, dark, paired.colors(dark), CherrygramAppearanceConfig.effectiveCustomAccentArgb)
        } else if (InterfaceStyle.isModern() && id == SCHEME_AUTO_RUST) {
            InterfaceStyle.applyColors(colors, dark, accent = CherrygramAppearanceConfig.effectiveCustomAccentArgb)
        } else {
            applyRustPalette(colors, dark)
            if (InterfaceStyle.isModern()) InterfaceStyle.useCustomColors(colors, dark)
        }
    }

    private fun applyRustPalette(colors: SparseIntArray, currentDark: Boolean) {
        mapRustPalette(colors, currentDark, selectedPickerId(), CherrygramAppearanceConfig.effectiveCustomAccentArgb)
    }

    private fun mapRustPalette(colors: SparseIntArray, currentDark: Boolean, rawPresetId: String, customAccent: Int) {
        if (InterfaceStyle.current() == UI_STYLE_DEFAULT && rawPresetId == SCHEME_AUTO_RUST && customAccent == 0) return
        val presetId = if (rawPresetId == SCHEME_AUTO_RUST) {
            autoPresetId(currentDark)
        } else {
            rawPresetId
        }
        if (presetId.isEmpty() && customAccent == 0) {
            return
        }
        val sheet = if (RustEventDispatcher.ensureInitialized()) {
            val effectiveDark = if (rawPresetId != SCHEME_AUTO_RUST && presetId.isNotEmpty()) {
                RustEventDispatcher.themePreset(presetId)?.dark ?: currentDark
            } else {
                currentDark
            }
            // Explicit schemes and accents retain the same palette across interface styles.
            val explicitPalette = customAccent != 0 || (rawPresetId.isNotEmpty() && rawPresetId != SCHEME_AUTO_RUST)
            RustEventDispatcher.compileStyleSheet(
                if (explicitPalette) UI_STYLE_AIOS else InterfaceStyle.current(),
                effectiveDark,
                presetId,
                customAccent
            )
        } else {
            null
        }

        val isDark = sheet?.dark ?: currentDark
        val canvas: Int
        val surface: Int
        val card: Int
        val textPrimary: Int
        val textSecondary: Int
        val accent: Int
        val bubbleOut: Int
        val bubbleIn: Int
        val actionBar: Int
        val divider: Int
        val badgeText: Int
        val wpTop: Int
        val wpBottom: Int
        val inputBg: Int
        val selector: Int
        val tabActive: Int
        val tabInactive: Int
        if (sheet != null) {
            canvas = sheet.canvasArgb.toInt()
            surface = sheet.surfaceArgb.toInt()
            card = sheet.cardArgb.toInt()
            textPrimary = ThemeHairline.readableText(sheet.textPrimaryArgb.toInt(), surface)
            textSecondary = ThemeHairline.readableText(sheet.textSecondaryArgb.toInt(), surface)
            accent = sheet.accentArgb.toInt()
            bubbleOut = sheet.bubbleOutArgb.toInt()
            bubbleIn = sheet.bubbleInArgb.toInt()
            actionBar = sheet.actionBarArgb.toInt()
            divider = sheet.dividerArgb.toInt()
            badgeText = sheet.badgeTextArgb.toInt()
            wpTop = sheet.wallpaperTopArgb.toInt()
            wpBottom = sheet.wallpaperBottomArgb.toInt()
            inputBg = sheet.inputBgArgb.toInt()
            selector = sheet.selectorArgb.toInt()
            tabActive = sheet.tabActiveArgb.toInt()
            tabInactive = sheet.tabInactiveArgb.toInt()
        } else if (currentDark) {
            canvas = 0xFF000000.toInt()
            surface = 0xFF000000.toInt()
            card = 0xFF121215.toInt()
            textPrimary = 0xFFFFFFFF.toInt()
            textSecondary = 0xFF9A9AA0.toInt()
            accent = if (customAccent != 0) customAccent else 0xFFF48444.toInt()
            bubbleOut = 0xFF9C3E10.toInt()
            bubbleIn = 0xFF1E1E23.toInt()
            actionBar = 0xFF000000.toInt()
            divider = 0xFF26262B.toInt()
            badgeText = 0xFF000000.toInt()
            wpTop = 0xFF060608.toInt()
            wpBottom = 0xFF000000.toInt()
            inputBg = 0xFF121215.toInt()
            selector = 0x1AFFFFFF
            tabActive = accent
            tabInactive = 0xFF9A9AA0.toInt()
        } else {
            canvas = 0xFFF0F3F6.toInt()
            surface = 0xFFFFFFFF.toInt()
            card = 0xFFFFFFFF.toInt()
            textPrimary = 0xFF1F2328.toInt()
            textSecondary = 0xFF57606A.toInt()
            accent = if (customAccent != 0) customAccent else 0xFF0969DA.toInt()
            bubbleOut = 0xFFDDEEFF.toInt()
            bubbleIn = 0xFFFFFFFF.toInt()
            actionBar = 0xFFF6F8FA.toInt()
            divider = 0xFFD0D7DE.toInt()
            badgeText = 0xFFFFFFFF.toInt()
            wpTop = 0xFFF6F8FA.toInt()
            wpBottom = 0xFFEAF0F6.toInt()
            inputBg = 0xFFEEF1F4.toInt()
            selector = 0x14000000
            tabActive = accent
            tabInactive = 0xFF57606A.toInt()
        }
        val accentText = ThemeHairline.readableText(accent, surface)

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
            colors.put(Theme.key_dialogButton, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText2, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText3, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText4, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText5, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText6, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueText7, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueHeader, accentText)
            colors.put(Theme.key_windowBackgroundWhiteLinkText, accentText)
            colors.put(Theme.key_windowBackgroundWhiteValueText, accentText)
            colors.put(Theme.key_windowBackgroundWhiteBlueIcon, accent)
            colors.put(Theme.key_dialogTextBlue, accentText)
            colors.put(Theme.key_dialogTextBlue2, accentText)
            colors.put(Theme.key_dialogTextLink, accentText)
            colors.put(Theme.key_dialogFloatingButton, accent)
            val switchColor = CherrygramAppearanceConfig.resolveSwitchColor(accent, currentDark)
            colors.put(Theme.key_switchTrackChecked, switchColor)
            colors.put(Theme.key_switch2TrackChecked, switchColor)
            colors.put(Theme.key_actionBarTabActiveText, tabActive)
            colors.put(Theme.key_actionBarTabUnactiveText, tabInactive)
            colors.put(Theme.key_actionBarTabLine, accent)
            colors.put(Theme.key_profile_tabSelectedText, tabActive)
            colors.put(Theme.key_profile_tabSelectedLine, accent)
            colors.put(Theme.key_profile_tabText, tabInactive)
            colors.put(Theme.key_profile_status, accentText)
            colors.put(Theme.key_chats_unreadCounter, accent)
            colors.put(Theme.key_chats_unreadCounterText, badgeText)
            colors.put(Theme.key_chats_tabUnreadActiveBackground, accent)
            colors.put(Theme.key_chats_actionBackground, accent)
            colors.put(Theme.key_chats_actionIcon, badgeText)
            colors.put(Theme.key_chats_sentCheck, accent)
            colors.put(Theme.key_chats_sentReadCheck, accent)
            colors.put(Theme.key_chats_verifiedBackground, accent)
            colors.put(Theme.key_profile_verifiedBackground, accent)
            colors.put(Theme.key_chat_messagePanelSend, accent)
            colors.put(Theme.key_chat_messagePanelCursor, accent)
            colors.put(Theme.key_chat_inBubble, bubbleIn)
            colors.put(Theme.key_chat_inReplyLine, accent)
            colors.put(Theme.key_chat_inReplyNameText, accentText)
            colors.put(Theme.key_chat_messageLinkIn, accentText)
            colors.put(Theme.key_featuredStickers_addButton, accent)
            colors.put(Theme.key_featuredStickers_buttonText, badgeText)
            colors.put(Theme.key_progressCircle, accent)
            colors.put(Theme.key_player_progress, accent)
            colors.put(Theme.key_fastScrollActive, accent)
            colors.put(Theme.key_glass_tabSelected, accentText)
            colors.put(Theme.key_glass_tabSelectedText, accentText)
            return
        }

        colors.put(Theme.key_chat_topPanelBackground, actionBar)
        colors.put(Theme.key_glass_targetMainTabs, surface)
        colors.put(Theme.key_glass_targetMainTopPanel, surface)
        val glassHairline = if (isDark) 0x2EFFFFFF else 0x1F000000
        val glassSubtle = if (isDark) 0x1EFFFFFF else 0x14000000
        val glassInputOutline = if (isDark) 0x2CFFFFFF else 0x1E000000
        colors.put(Theme.key_chat_compact_glassOutline, glassHairline)
        colors.put(Theme.key_chat_compact_glassHairline, glassSubtle)
        colors.put(Theme.key_chat_compact_glassShadow, if (isDark) 0x28000000 else 0x16000000)
        colors.put(Theme.key_chat_compact_inputGlassOutline, glassInputOutline)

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
        colors.put(Theme.key_windowBackgroundWhiteBlueText, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueText2, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueText3, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueText4, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueText5, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueText6, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueText7, accentText)
        colors.put(Theme.key_windowBackgroundWhiteBlueHeader, accentText)
        colors.put(Theme.key_windowBackgroundWhiteLinkText, accentText)
        colors.put(Theme.key_windowBackgroundWhiteLinkSelection, selector)
        colors.put(Theme.key_windowBackgroundWhiteValueText, accentText)
        colors.put(Theme.key_windowBackgroundWhiteHintText, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteInputField, divider)
        colors.put(Theme.key_windowBackgroundWhiteInputFieldActivated, accent)
        colors.put(Theme.key_emptyListPlaceholder, textSecondary)

        val actionBarText = ThemeHairline.readableText(if (isDark) -1 else 0xFF1C1C1E.toInt(), actionBar)
        val actionBarSubText = ThemeHairline.readableText(if (isDark) 0xB8FFFFFF.toInt() else textSecondary, actionBar)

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
        colors.put(Theme.key_actionBarDefaultSubmenuItemIcon, accentText)
        val tabActiveReadable = ThemeHairline.readableText(tabActive, actionBar)
        val tabInactiveReadable = ThemeHairline.readableText(tabInactive, actionBar)
        colors.put(Theme.key_actionBarTabActiveText, tabActiveReadable)
        colors.put(Theme.key_actionBarTabUnactiveText, tabInactiveReadable)
        colors.put(Theme.key_actionBarTabLine, tabActiveReadable)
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
        colors.put(Theme.key_windowBackgroundChecked, accent)
        colors.put(Theme.key_windowBackgroundCheckText, badgeText)

        val mutedBadgeBg = textSecondary
        val draftColor = if (isDark) 0xFFFF6961.toInt() else 0xFFC62828.toInt()
        colors.put(Theme.key_chats_name, textPrimary)
        colors.put(Theme.key_chats_secretName, accentText)
        colors.put(Theme.key_chats_nameArchived, textSecondary)
        colors.put(Theme.key_chats_message, textSecondary)
        colors.put(Theme.key_chats_message_threeLines, textSecondary)
        colors.put(Theme.key_chats_messageArchived, textSecondary)
        colors.put(Theme.key_chats_date, textSecondary)
        colors.put(Theme.key_chats_pinnedOverlay, Theme.multAlpha(textPrimary, 0.04f))
        colors.put(Theme.key_chats_pinnedIcon, textSecondary)
        colors.put(Theme.key_chats_unreadCounter, accent)
        colors.put(Theme.key_chats_unreadCounterMuted, mutedBadgeBg)
        colors.put(Theme.key_chats_unreadCounterText, badgeText)
        colors.put(Theme.key_chat_goDownButtonCounterBackground, accent)
        colors.put(Theme.key_chat_goDownButtonCounter, badgeText)
        colors.put(Theme.key_chats_actionBackground, accent)
        colors.put(Theme.key_chats_actionPressedBackground, Theme.multAlpha(accent, 0.8f))
        colors.put(Theme.key_chats_actionIcon, badgeText)
        colors.put(Theme.key_featuredStickers_addButton, accent)
        colors.put(Theme.key_featuredStickers_addButton2, accent)
        colors.put(Theme.key_featuredStickers_addButtonPressed, Theme.multAlpha(accent, 0.82f))
        colors.put(Theme.key_featuredStickers_buttonText, badgeText)
        colors.put(Theme.key_chats_sentCheck, accentText)
        colors.put(Theme.key_chats_sentReadCheck, accentText)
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
        colors.put(Theme.key_chats_tabUnreadUnactiveBackground, mutedBadgeBg)
        colors.put(Theme.key_chats_onlineCircle, accent)
        colors.put(Theme.key_chats_muteIcon, textSecondary)
        colors.put(Theme.key_chats_mentionIcon, accent)
        colors.put(Theme.key_chats_secretIcon, accent)
        colors.put(Theme.key_chats_draft, draftColor)
        colors.put(Theme.key_windowBackgroundWhiteGrayIcon, textSecondary)
        colors.put(Theme.key_profile_title, textPrimary)
        colors.put(Theme.key_profile_status, accentText)
        colors.put(Theme.key_profile_actionIcon, textPrimary)
        colors.put(Theme.key_profile_actionBackground, card)
        colors.put(Theme.key_profile_actionPressedBackground, selector)
        colors.put(Theme.key_profile_tabText, textSecondary)
        colors.put(Theme.key_profile_tabSelectedText, accentText)
        colors.put(Theme.key_profile_tabSelectedLine, accentText)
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
        colors.put(Theme.key_chat_outAudioSeekbar, Theme.multAlpha(if (isDark) 0xFFFFFFFF.toInt() else accent, 0.35f))
        colors.put(Theme.key_chat_outAudioSeekbarFill, if (isDark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_inVoiceSeekbar, Theme.multAlpha(textSecondary, 0.35f))
        colors.put(Theme.key_chat_inVoiceSeekbarFill, accent)
        colors.put(Theme.key_chat_outVoiceSeekbar, Theme.multAlpha(if (isDark) 0xFFFFFFFF.toInt() else accent, 0.35f))
        colors.put(Theme.key_chat_outVoiceSeekbarFill, if (isDark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_recordedVoiceBackground, accent)
        colors.put(Theme.key_chat_inLoader, accent)
        colors.put(Theme.key_chat_outLoader, if (isDark) 0xFFFFFFFF.toInt() else accent)
        colors.put(Theme.key_chat_serviceBackground, Theme.multAlpha(card, 0.82f))
        colors.put(Theme.key_chat_serviceText, textPrimary)
        colors.put(Theme.key_avatar_backgroundActionBarBlue, actionBar)
        colors.put(Theme.key_avatar_backgroundInProfileBlue, actionBar)
        colors.put(Theme.key_avatar_subtitleInProfileBlue, textSecondary)

        val inTextColor = ThemeHairline.readableText(textPrimary, bubbleIn)
        val outTextColor = ThemeHairline.readableText(if (isDark) -1 else textPrimary, bubbleOut)
        val inLinkColor = ThemeHairline.readableText(accent, bubbleIn)
        val outLinkColor = ThemeHairline.readableText(accent, bubbleOut)
        val inSubTextColor = ThemeHairline.readableText(textSecondary, bubbleIn)
        val outSubTextColor = ThemeHairline.readableText(if (isDark) 0xCCFFFFFF.toInt() else textSecondary, bubbleOut)

        colors.put(Theme.key_chat_wallpaper, canvas)
        colors.put(Theme.key_chat_wallpaper_gradient_to1, wpTop)
        colors.put(Theme.key_chat_wallpaper_gradient_to2, wpBottom)
        colors.put(Theme.key_chat_wallpaper_gradient_to3, canvas)
        colors.put(Theme.key_chat_messagePanelBackground, surface)
        colors.put(Theme.key_chat_messagePanelShadow, ThemeHairline.between(surface, canvas))
        colors.put(Theme.key_chat_messagePanelText, textPrimary)
        colors.put(Theme.key_chat_messagePanelHint, textSecondary)
        colors.put(Theme.key_chat_messagePanelIcons, textSecondary)
        colors.put(Theme.key_chat_messagePanelSend, accent)
        colors.put(Theme.key_chat_emojiPanelBackground, surface)
        colors.put(Theme.key_chat_emojiPanelIcon, textSecondary)
        colors.put(Theme.key_chat_emojiPanelIconSelected, accent)
        colors.put(Theme.key_chat_inBubble, bubbleIn)
        colors.put(Theme.key_chat_inBubbleSelected, ThemeHairline.selectedBubble(bubbleIn, accent, inTextColor))
        colors.put(Theme.key_chat_inBubbleShadow, ThemeHairline.onWallpaper(bubbleIn, canvas, wpTop, wpBottom, canvas))
        colors.put(Theme.key_chat_outBubble, bubbleOut)
        colors.put(Theme.key_chat_outBubbleGradient1, 0)
        colors.put(Theme.key_chat_outBubbleGradient2, 0)
        colors.put(Theme.key_chat_outBubbleGradient3, 0)
        colors.put(Theme.key_chat_outBubbleGradientAnimated, 0)
        colors.put(Theme.key_chat_outBubbleSelected, ThemeHairline.selectedBubble(bubbleOut, accent, outTextColor))
        colors.put(Theme.key_chat_outBubbleGradientSelectedOverlay, Theme.multAlpha(accent, 0.24f))
        colors.put(Theme.key_chat_outBubbleShadow, ThemeHairline.onWallpaper(bubbleOut, canvas, wpTop, wpBottom, canvas))
        colors.put(Theme.key_chat_messageTextIn, inTextColor)
        colors.put(Theme.key_chat_messageTextOut, outTextColor)
        colors.put(Theme.key_chat_messageLinkIn, inLinkColor)
        colors.put(Theme.key_chat_messageLinkOut, outLinkColor)
        colors.put(Theme.key_chat_inTimeText, inSubTextColor)
        colors.put(Theme.key_chat_outTimeText, outSubTextColor)
        colors.put(Theme.key_chat_inTimeSelectedText, inTextColor)
        colors.put(Theme.key_chat_outTimeSelectedText, outTextColor)
        colors.put(Theme.key_chat_inReplyLine, accent)
        colors.put(Theme.key_chat_outReplyLine, outLinkColor)
        colors.put(Theme.key_chat_inReplyNameText, inLinkColor)
        colors.put(Theme.key_chat_outReplyNameText, outTextColor)
        colors.put(Theme.key_chat_inReplyMessageText, inTextColor)
        colors.put(Theme.key_chat_outReplyMessageText, outTextColor)
        colors.put(Theme.key_chat_inPreviewLine, accent)
        colors.put(Theme.key_chat_outPreviewLine, outLinkColor)
        colors.put(Theme.key_chat_outSentCheck, outTextColor)
        colors.put(Theme.key_chat_outSentCheckSelected, outTextColor)
        colors.put(Theme.key_chat_outSentCheckRead, outTextColor)
        colors.put(Theme.key_chat_outSentCheckReadSelected, outTextColor)
        colors.put(Theme.key_chat_inSiteNameText, inLinkColor)
        colors.put(Theme.key_chat_outSiteNameText, outLinkColor)

        val elevatedDialog = if (card != surface) card else ColorUtils.blendARGB(surface, textPrimary, if (isDark) 0.06f else 0.03f)
        val elevatedPopup = ColorUtils.blendARGB(elevatedDialog, textPrimary, if (isDark) 0.06f else 0.04f)
        colors.put(Theme.key_dialogBackground, elevatedDialog)
        colors.put(Theme.key_actionBarDefaultSubmenuBackground, elevatedPopup)
        colors.put(Theme.key_actionBarDefaultSubmenuSeparator, divider)
        colors.put(Theme.key_dialogGrayLine, divider)
        colors.put(Theme.key_dialogBackgroundGray, canvas)
        colors.put(Theme.key_chats_listBackground, canvas)
        colors.put(Theme.key_glass_tabSelected, accentText)
        colors.put(Theme.key_glass_tabSelectedText, accentText)
        colors.put(Theme.key_glass_tabUnselected, textSecondary)
        colors.put(Theme.key_dialogTextBlack, textPrimary)
        colors.put(Theme.key_dialogTextLink, accentText)
        colors.put(Theme.key_dialogTextGray, textSecondary)
        colors.put(Theme.key_dialogTextGray2, textSecondary)
        colors.put(Theme.key_dialogTextGray3, textSecondary)
        colors.put(Theme.key_dialogTextBlue, accentText)
        colors.put(Theme.key_dialogTextBlue2, accentText)
        colors.put(Theme.key_dialogButton, accentText)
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

}
