package me.s0nd3r.rustgram.core

import android.util.SparseIntArray
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LiteMode
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

object RustThemeController {

    const val UI_STYLE_DEFAULT = CherrygramAppearanceConfig.UI_STYLE_DEFAULT
    const val UI_STYLE_MUIUX = CherrygramAppearanceConfig.UI_STYLE_MUIUX
    const val UI_STYLE_AIOS = CherrygramAppearanceConfig.UI_STYLE_AIOS
    const val SCHEME_AUTO_RUST = "rust_auto"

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
    fun getActiveSchemeName(): String {
        val id = CherrygramAppearanceConfig.colorSchemeId
        if (id == SCHEME_AUTO_RUST) {
            return if (Theme.isCurrentThemeDark()) "OLED Black (Rust)" else "Catppuccin Latte (Auto)"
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
            0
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
                CherrygramCoreConfig.navigationAnimation = CherrygramCoreConfig.ANIMATION_PIXEL
                LiteMode.toggleFlag(LiteMode.FLAG_CHAT_BLUR, false)
                LiteMode.toggleFlag(LiteMode.FLAG_LIQUID_GLASS, false)
                applyBubbleRadius(sheet?.bubbleRadiusDp?.toInt() ?: 18, false)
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
                CherrygramAppearanceConfig.centerTitle = true
                CherrygramAppearanceConfig.oneUI_SwitchStyle = true
                CherrygramAppearanceConfig.disableDividers = true
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DISABLE
                CherrygramChatsConfig.centerChatTitle = false
                CherrygramChatsConfig.iOSMessageInputField = false
                LiteMode.toggleFlag(LiteMode.FLAG_LIQUID_GLASS, false)
                applyBubbleRadius(17, false)
            }
        }
        Theme.refreshThemeColors(true, false)
        AndroidUtilities.runOnUIThread {
            if (fragment != null) {
                fragment.getSimpleActionBar()?.updateColors()
            }
            fragment?.parentLayout?.rebuildAllFragmentViews(true, true)
        }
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
    fun applyColorScheme(presetId: String, fragment: BaseFragment?) {
        CherrygramAppearanceConfig.colorSchemeId = presetId
        if (presetId == SCHEME_AUTO_RUST) {
            Theme.selectedAutoNightType = if (android.os.Build.VERSION.SDK_INT >= 29) {
                Theme.AUTO_NIGHT_TYPE_SYSTEM
            } else {
                Theme.AUTO_NIGHT_TYPE_NONE
            }
            Theme.saveAutoNightThemeConfig()
            val systemDark = if (Theme.selectedAutoNightType == Theme.AUTO_NIGHT_TYPE_SYSTEM) {
                val cfg = org.telegram.messenger.ApplicationLoader.applicationContext?.resources?.configuration
                val mode = (cfg?.uiMode ?: 0) and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
            } else {
                false
            }
            Theme.applyRustPresetPolarity(systemDark, false)
        } else if (presetId.isNotEmpty()) {
            val preset = RustEventDispatcher.themePreset(presetId)
            if (preset != null) {
                Theme.selectedAutoNightType = Theme.AUTO_NIGHT_TYPE_NONE
                Theme.saveAutoNightThemeConfig()
                Theme.applyRustPresetPolarity(preset.dark, true)
            }
        } else {
            Theme.selectedAutoNightType = if (android.os.Build.VERSION.SDK_INT >= 29) {
                Theme.AUTO_NIGHT_TYPE_SYSTEM
            } else {
                Theme.AUTO_NIGHT_TYPE_NONE
            }
            Theme.saveAutoNightThemeConfig()
        }
        Theme.refreshThemeColors(true, false)
        AndroidUtilities.runOnUIThread {
            if (fragment != null) {
                fragment.getSimpleActionBar()?.updateColors()
            }
            fragment?.parentLayout?.rebuildAllFragmentViews(true, true)
        }
    }

    @JvmStatic
    fun showUiStyleDialog(fragment: BaseFragment, view: android.view.View?, onUpdated: Runnable?) {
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
    fun showColorSchemeDialog(fragment: BaseFragment, view: android.view.View?, onUpdated: Runnable?) {
        val context = fragment.context ?: return
        val resourcesProvider = fragment.resourceProvider
        val sheet = org.telegram.ui.ActionBar.BottomSheet(context, false, resourcesProvider)
        val container = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(8f))
        }
        val titleView = android.widget.TextView(context).apply {
            text = getString(R.string.RG_ColorScheme)
            textSize = 20f
            typeface = AndroidUtilities.bold()
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider))
            setPadding(AndroidUtilities.dp(22f), AndroidUtilities.dp(14f), AndroidUtilities.dp(22f), AndroidUtilities.dp(10f))
        }
        container.addView(titleView)

        val scrollView = android.widget.ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
        }
        val listLayout = android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, 0, 0, AndroidUtilities.dp(20f))
        }

        val presets = getAvailablePresets()
        val currentId = CherrygramAppearanceConfig.colorSchemeId

        fun addSchemeRow(id: String, name: String, subtitle: String?, canvasCol: Int, surfaceCol: Int, accentCol: Int) {
            val row = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                background = Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, resourcesProvider), Theme.RIPPLE_MASK_ALL)
                setPadding(AndroidUtilities.dp(20f), AndroidUtilities.dp(10f), AndroidUtilities.dp(20f), AndroidUtilities.dp(10f))
            }
            val swatch = object : android.view.View(context) {
                private val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                private val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = AndroidUtilities.dpf2(1.2f)
                }
                override fun onDraw(canvas: android.graphics.Canvas) {
                    val cx = width / 2f
                    val cy = height / 2f
                    val r = Math.min(cx, cy) - AndroidUtilities.dpf2(1.5f)
                    fillPaint.color = canvasCol
                    canvas.drawCircle(cx, cy, r, fillPaint)
                    fillPaint.color = surfaceCol
                    canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -45f, 180f, true, fillPaint)
                    fillPaint.color = accentCol
                    canvas.drawCircle(cx, cy, r * 0.44f, fillPaint)
                    strokePaint.color = Theme.multAlpha(Theme.getColor(Theme.key_divider, resourcesProvider), 0.9f)
                    canvas.drawCircle(cx, cy, r, strokePaint)
                }
            }
            row.addView(swatch, org.telegram.ui.Components.LayoutHelper.createLinear(32, 32, 0f, 0f, 14f, 0f))

            val textCol = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.VERTICAL
            }
            val nameTv = android.widget.TextView(context).apply {
                text = name
                textSize = 15.5f
                typeface = if (currentId == id) AndroidUtilities.bold() else AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
                setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider))
            }
            textCol.addView(nameTv)
            if (!subtitle.isNullOrEmpty()) {
                val subTv = android.widget.TextView(context).apply {
                    text = subtitle
                    textSize = 12.5f
                    setTextColor(Theme.getColor(Theme.key_dialogTextGray2, resourcesProvider))
                }
                textCol.addView(subTv)
            }
            row.addView(textCol, org.telegram.ui.Components.LayoutHelper.createLinear(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val selected = currentId == id
            val checkView = org.telegram.ui.Components.RadioButton(context).apply {
                setSize(AndroidUtilities.dp(20f))
                setColor(
                    Theme.getColor(Theme.key_radioBackground, resourcesProvider),
                    Theme.getColor(Theme.key_radioBackgroundChecked, resourcesProvider)
                )
                setChecked(selected, false)
            }
            row.addView(checkView, org.telegram.ui.Components.LayoutHelper.createLinear(22, 22, 12f, 0f, 0f, 0f))

            row.setOnClickListener {
                sheet.dismiss()
                applyColorScheme(id, fragment)
                if (view != null) {
                    SettingsHelper.updateButtonValue(view, getActiveSchemeName())
                }
                onUpdated?.run()
            }
            listLayout.addView(row, org.telegram.ui.Components.LayoutHelper.createLinear(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        fun addGroupLabel(label: String) {
            val tv = android.widget.TextView(context).apply {
                text = label
                textSize = 13f
                typeface = AndroidUtilities.bold()
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader, resourcesProvider))
                setPadding(AndroidUtilities.dp(22f), AndroidUtilities.dp(10f), AndroidUtilities.dp(22f), AndroidUtilities.dp(4f))
            }
            listLayout.addView(tv)
        }

        addSchemeRow(SCHEME_AUTO_RUST, "Rust Auto", "OLED Black / Catppuccin Latte", 0xFF000000.toInt(), 0xFFEFF1F5.toInt(), 0xFFF48444.toInt())
        addSchemeRow("", getString(R.string.Default), "Telegram System", 0xFF1D2733.toInt(), 0xFFFFFFFF.toInt(), 0xFF2481CC.toInt())

        addGroupLabel(getString(R.string.RG_Themes_Dark))
        for (preset in presets) {
            if (preset.dark) {
                addSchemeRow(preset.id, preset.name, null, preset.canvasArgb.toInt(), preset.surfaceArgb.toInt(), preset.accentArgb.toInt())
            }
        }
        addGroupLabel(getString(R.string.RG_Themes_Light))
        for (preset in presets) {
            if (!preset.dark) {
                addSchemeRow(preset.id, preset.name, null, preset.canvasArgb.toInt(), preset.surfaceArgb.toInt(), preset.accentArgb.toInt())
            }
        }

        scrollView.addView(listLayout)
        container.addView(scrollView, org.telegram.ui.Components.LayoutHelper.createLinear(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        sheet.setCustomView(container)
        fragment.showDialog(sheet)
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
        val currentDark = Theme.isCurrentThemeDark()
        val presetId = if (rawPresetId == SCHEME_AUTO_RUST) {
            if (currentDark) "oled_black" else "catppuccin_latte"
        } else {
            rawPresetId
        }
        if (presetId.isEmpty() && uiStyle == UI_STYLE_DEFAULT) {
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
            0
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
        colors.put(Theme.key_radioBackground, textSecondary)
        colors.put(Theme.key_radioBackgroundChecked, accent)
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

    private fun isLightColor(color: Int): Boolean {
        val r = ((color shr 16) and 0xFF) / 255.0
        val g = ((color shr 8) and 0xFF) / 255.0
        val b = (color and 0xFF) / 255.0
        return (0.2126 * r + 0.7152 * g + 0.0722 * b) > 0.55
    }
}
