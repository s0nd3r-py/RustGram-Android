package me.s0nd3r.rustgram.core

import android.util.SparseIntArray
import org.telegram.messenger.AndroidUtilities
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
                CherrygramAppearanceConfig.centerTitle = sheet?.centerTitle ?: false
                CherrygramAppearanceConfig.oneUI_SwitchStyle = sheet?.oneUiSwitches ?: true
                CherrygramAppearanceConfig.disableDividers = sheet?.disableDividers ?: true
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DISABLE
                CherrygramChatsConfig.centerChatTitle = false
                CherrygramChatsConfig.iOSMessageInputField = false
                CherrygramCoreConfig.navigationAnimation = CherrygramCoreConfig.ANIMATION_PIXEL
                applyBubbleRadius(18, false)
            }
            UI_STYLE_AIOS -> {
                CherrygramAppearanceConfig.centerTitle = sheet?.centerTitle ?: true
                CherrygramAppearanceConfig.oneUI_SwitchStyle = sheet?.oneUiSwitches ?: false
                CherrygramAppearanceConfig.disableDividers = sheet?.disableDividers ?: false
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DEFAULT
                CherrygramChatsConfig.centerChatTitle = true
                CherrygramChatsConfig.unreadBadgeOnBackButton = true
                CherrygramChatsConfig.unreadBadgeOnBackButton_iOS = true
                CherrygramChatsConfig.iOSMessageInputField = true
                CherrygramCoreConfig.navigationAnimation = CherrygramCoreConfig.ANIMATION_SPRING
                applyBubbleRadius(19, false)
            }
            else -> {
                CherrygramAppearanceConfig.centerTitle = true
                CherrygramAppearanceConfig.oneUI_SwitchStyle = true
                CherrygramAppearanceConfig.disableDividers = true
                CherrygramAppearanceConfig.glareEffectsType = CherrygramAppearanceConfig.GLARE_EFFECTS_DEFAULT
                CherrygramChatsConfig.centerChatTitle = true
                CherrygramChatsConfig.iOSMessageInputField = true
                applyBubbleRadius(17, false)
            }
        }
        Theme.refreshThemeColors(false, false)
        fragment?.parentLayout?.rebuildAllFragmentViews(false, false)
    }

    @JvmStatic
    fun applyColorScheme(presetId: String, fragment: BaseFragment?) {
        CherrygramAppearanceConfig.colorSchemeId = presetId
        if (presetId.isNotEmpty()) {
            val preset = RustEventDispatcher.themePreset(presetId)
            if (preset != null) {
                Theme.applyRustPresetPolarity(preset.dark)
            }
        }
        Theme.refreshThemeColors(true, false)
        AndroidUtilities.runOnUIThread {
            fragment?.parentLayout?.rebuildAllFragmentViews(false, false)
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
        val titles = ArrayList<String>().apply {
            add(getString(R.string.Default))
        }
        val ids = ArrayList<String>().apply {
            add("")
        }
        for (preset in getAvailablePresets()) {
            titles.add((if (preset.dark) "[Dark] " else "[Light] ") + preset.name)
            ids.add(preset.id)
        }
        val currentIdx = ids.indexOf(CherrygramAppearanceConfig.colorSchemeId).coerceAtLeast(0)
        PopupHelper.show(titles, getString(R.string.RG_ColorScheme), currentIdx, context) { i ->
            val chosenId = ids[i]
            applyColorScheme(chosenId, fragment)
            if (view != null) {
                SettingsHelper.updateButtonValue(view, getActiveSchemeName())
            }
            onUpdated?.run()
        }
    }

    @JvmStatic
    fun applyBubbleRadius(radiusDp: Int, rebuild: Boolean = true) {
        val clamped = radiusDp.coerceIn(4, 24)
        SharedConfig.bubbleRadius = clamped
        MessagesController.getGlobalMainSettings().edit().putInt("bubbleRadius", clamped).apply()
        if (rebuild) {
            Theme.applyCommonTheme()
        }
    }

    @JvmStatic
    fun applyActiveColorSchemeToSparseArray(colors: SparseIntArray) {
        val presetId = CherrygramAppearanceConfig.colorSchemeId
        if (presetId.isEmpty() || !RustEventDispatcher.isReady()) {
            return
        }
        val sheet = RustEventDispatcher.compileStyleSheet(
            CherrygramAppearanceConfig.uiStyle,
            Theme.isCurrentThemeDark(),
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

        colors.put(Theme.key_windowBackgroundWhite, surface)
        colors.put(Theme.key_windowBackgroundGray, canvas)
        colors.put(Theme.key_windowBackgroundWhiteBlackText, textPrimary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteGrayText2, textSecondary)
        colors.put(Theme.key_windowBackgroundWhiteBlueText, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText2, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueText4, accent)
        colors.put(Theme.key_windowBackgroundWhiteBlueHeader, accent)
        colors.put(Theme.key_actionBarDefault, actionBar)
        colors.put(Theme.key_actionBarDefaultTitle, textPrimary)
        colors.put(Theme.key_actionBarDefaultIcon, textPrimary)
        colors.put(Theme.key_actionBarDefaultSubmenuBackground, card)
        colors.put(Theme.key_actionBarDefaultSubmenuItem, textPrimary)
        colors.put(Theme.key_actionBarDefaultSubmenuItemIcon, accent)
        colors.put(Theme.key_divider, divider)
        colors.put(Theme.key_chats_name, textPrimary)
        colors.put(Theme.key_chats_nameArchived, textSecondary)
        colors.put(Theme.key_chats_message, textSecondary)
        colors.put(Theme.key_chats_date, textSecondary)
        colors.put(Theme.key_chats_actionBackground, accent)
        colors.put(Theme.key_chats_unreadCounter, accent)
        colors.put(Theme.key_chat_messagePanelBackground, surface)
        colors.put(Theme.key_chat_messagePanelText, textPrimary)
        colors.put(Theme.key_chat_messagePanelHint, textSecondary)
        colors.put(Theme.key_chat_messagePanelIcons, textSecondary)
        colors.put(Theme.key_chat_messagePanelSend, accent)
        colors.put(Theme.key_chat_inBubble, bubbleIn)
        colors.put(Theme.key_chat_inBubbleSelected, Theme.multAlpha(accent, 0.28f))
        colors.put(Theme.key_chat_outBubble, bubbleOut)
        colors.put(Theme.key_chat_outBubbleSelected, Theme.multAlpha(accent, 0.42f))
        colors.put(Theme.key_chat_messageTextIn, textPrimary)
        colors.put(Theme.key_chat_messageTextOut, textPrimary)
        colors.put(Theme.key_chat_inTimeText, textSecondary)
        colors.put(Theme.key_chat_outTimeText, textSecondary)
        colors.put(Theme.key_switchTrackChecked, accent)
        colors.put(Theme.key_checkboxCheck, sheet.badgeTextArgb.toInt())
        colors.put(Theme.key_dialogBackground, surface)
        colors.put(Theme.key_dialogTextBlack, textPrimary)
        colors.put(Theme.key_dialogTextGray2, textSecondary)
        colors.put(Theme.key_dialogTextBlue2, accent)
    }
}
