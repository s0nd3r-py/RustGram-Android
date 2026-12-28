package me.s0nd3r.rustgram.design

import me.s0nd3r.rustgram.plugins.IconPacks

import android.content.Context
import android.util.SparseIntArray
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontFamily
import me.s0nd3r.rustgram.core.RustFontController
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.ui.styles.ColorSchemeMode
import me.s0nd3r.rustgram.ui.styles.MiuixThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme as miDark
import top.yukonga.miuix.kmp.theme.Colors as MiColors
import top.yukonga.miuix.kmp.theme.lightColorScheme as miLight
import me.s0nd3r.rustgram.core.RustThemeController
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.glass.GlassTabView
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig as Appearance
import uz.unnarsx.cherrygram.core.ui.mainTabs.MainTabsManager.TabType
import uz.unnarsx.cherrygram.core.icons.IconPackResolver
import java.util.function.IntConsumer

object InterfaceStyle {
    // Draw paths consult only a primitive. Reading preferences here for every bubble is expensive.
    @Volatile private var active = -1
    private val observers = LinkedHashSet<Runnable>()
    internal var revision by mutableIntStateOf(0)
        private set

    internal fun normalize(id: Int) = when (id) {
        Appearance.UI_STYLE_DEFAULT, Appearance.UI_STYLE_MIUIX,
        Appearance.UI_STYLE_AIOS, Appearance.UI_STYLE_MATERIAL3 -> id
        else -> Appearance.UI_STYLE_AIOS
    }

    @JvmStatic fun current(): Int {
        val cached = active
        if (cached != -1) return cached
        if (ApplicationLoader.applicationContext == null) return Appearance.UI_STYLE_AIOS
        return normalize(Appearance.uiStyle).also { active = it }
    }
    @JvmStatic fun isMiuix() = current() == Appearance.UI_STYLE_MIUIX
    @JvmStatic fun isIos() = current() == Appearance.UI_STYLE_AIOS
    @JvmStatic fun isMaterial() = current() == Appearance.UI_STYLE_MATERIAL3
    @JvmStatic fun isModern() = when (current()) {
        Appearance.UI_STYLE_MIUIX, Appearance.UI_STYLE_MATERIAL3 -> true
        else -> false
    }

    @JvmStatic fun messageAction(owner: View): View = ComposeView(owner.context).apply {
        setContent {
            RustDesign {
                ComposeAction(current(), getString(R.string.NewMessageTitle)) {
                    if (owner.isEnabled && owner.isClickable && owner.isShown) owner.performClick()
                }
            }
        }
    }

    private val themeObserver = NotificationCenter.NotificationCenterDelegate { _, _, _ -> refresh() }
    private fun refresh() {
        revision++
        observers.toList().forEach { it.run() }
    }
    @JvmStatic fun changed() {
        active = normalize(Appearance.uiStyle)
        palette = null
        refresh()
    }

    @JvmStatic fun observe(view: View, onChanged: Runnable) {
        val listener = object : View.OnAttachStateChangeListener {
            var lastRevision = revision
            override fun onViewAttachedToWindow(v: View) {
                if (observers.isEmpty()) NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewTheme)
                observers.add(onChanged)
                if (lastRevision != revision) onChanged.run()
            }
            override fun onViewDetachedFromWindow(v: View) {
                lastRevision = revision
                observers.remove(onChanged)
                if (observers.isEmpty()) NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewTheme)
            }
        }
        view.addOnAttachStateChangeListener(listener)
        if (view.isAttachedToWindow) listener.onViewAttachedToWindow(view)
        onChanged.run()
    }

    // Publish the same scheme to Compose hosts and the native theme table. Never cache an Activity.
    private data class Palette(val dark: Boolean, val custom: Boolean, val material: ColorScheme?, val miuix: MiColors? = null,
                               val dynamic: Boolean = false)
    @Volatile private var palette: Palette? = null

    private fun automaticMiuix(dark: Boolean, accent: Int = 0) = MiuixThemeController.resolve(
        if (dark) ColorSchemeMode.MonetDark else ColorSchemeMode.MonetLight, accent
    )

    @JvmStatic fun miuixSliderTrack(enabled: Boolean, fallback: Int): Int {
        val mi = palette?.miuix ?: return fallback
        return (if (enabled) mi.sliderBackground else mi.disabledSecondary).toArgb()
    }

    @JvmStatic fun miuixSliderFill(enabled: Boolean, fallback: Int): Int {
        val mi = palette?.miuix ?: return fallback
        return (if (enabled) mi.primary else mi.disabledPrimarySlider).toArgb()
    }

    @JvmStatic fun miuixSliderPoint(selected: Boolean, fallback: Int): Int {
        val mi = palette?.miuix ?: return fallback
        return (if (selected) mi.sliderKeyPointForeground else mi.sliderKeyPoint).toArgb()
    }

    @JvmStatic fun miuixDividerColor(fallback: Int): Int = palette?.miuix?.dividerLine?.toArgb() ?: fallback

    @JvmStatic fun miuixSwitchColor(checked: Boolean, thumb: Boolean, enabled: Boolean, fallback: Int): Int {
        val mi = palette?.miuix ?: return fallback
        return when {
            checked && thumb -> if (enabled) mi.onPrimary else mi.disabledOnPrimary
            checked -> if (enabled) mi.primary else mi.disabledPrimary
            thumb -> if (enabled) mi.onSecondary else mi.disabledOnSecondary
            else -> if (enabled) mi.secondary else mi.disabledSecondary
        }.toArgb()
    }

    @JvmStatic fun miuixDynamicSurface(dark: Boolean): Int =
        palette?.takeIf { it.dynamic && it.dark == dark }?.miuix?.surfaceContainerHigh?.toArgb() ?: 0

    @JvmStatic fun hasCustomColors() = palette?.custom == true

    internal fun miuixColors(dark: Boolean) = palette?.takeIf { it.dark == dark }?.miuix

    @JvmStatic fun materialPrimaryContainer(): Int = palette?.material?.primaryContainer?.toArgb()
        ?: Theme.getColor(Theme.key_chat_outBubble)
    @JvmStatic fun materialOnPrimaryContainer(): Int = palette?.material?.onPrimaryContainer?.toArgb()
        ?: Theme.getColor(Theme.key_chat_messageTextOut)

    @JvmStatic fun materialIndicator(): Int = palette?.material?.secondaryContainer?.toArgb()
        ?: Theme.getColor(Theme.key_chat_outBubble)
    @JvmStatic fun materialIndicatorContent(): Int = palette?.material?.onSecondaryContainer?.toArgb()
        ?: Theme.getColor(Theme.key_chat_messageTextOut)

    // Compute the Auto card independently of the selected preset, without publishing it.
    class AutoPreview(val canvas: Int, val surface: Int, val outgoing: Int, val accent: Int)

    @JvmStatic fun autoPreview(dark: Boolean): AutoPreview? {
        if (!isModern()) {
            val preset = me.s0nd3r.rustgram.core.RustEventDispatcher.themePreset(if (dark) "oled_black" else "github_light")
            if (preset != null) {
                return AutoPreview(preset.canvasArgb.toInt(), preset.surfaceArgb.toInt(), preset.bubbleOutArgb.toInt(), preset.accentArgb.toInt())
            }
            return if (dark) {
                AutoPreview(0xff000000.toInt(), 0xff0b0b0e.toInt(), 0xff9c3e10.toInt(), 0xfff48444.toInt())
            } else {
                AutoPreview(0xfff0f3f6.toInt(), 0xffffffff.toInt(), 0xffddeeff.toInt(), 0xff0969da.toInt())
            }
        }
        if (isMiuix()) {
            val colors = automaticMiuix(dark)
            return AutoPreview(colors.surface, colors.surfaceContainer, colors.tertiaryContainer, colors.primary)
        }
        return materialPreview(dark, false)
    }

    @JvmStatic fun materialPreview(dark: Boolean, dynamic: Boolean): AutoPreview {
        val colors = materialColors(ApplicationLoader.applicationContext, dark, dynamic)
        return AutoPreview(colors.surface.toArgb(), colors.surfaceContainer.toArgb(),
            colors.primaryContainer.toArgb(), colors.primary.toArgb())
    }

    internal fun composeColors(dark: Boolean): ColorScheme? {
        if (isMiuix()) return null
        val current = palette
        return current?.material?.takeIf { current.dark == dark }
            ?: materialColors(ApplicationLoader.applicationContext, dark, !hasCustomColors())
    }

    internal fun useCustomColors(colors: SparseIntArray, dark: Boolean) {
        val scheme = if (isMaterial()) {
            val defaults = materialColors(ApplicationLoader.applicationContext, dark, false)
            fun role(key: Int, fallback: Color) = Color(colors.get(key, fallback.toArgb()))
            val surface = role(Theme.key_windowBackgroundWhite, defaults.surface)
            val canvas = role(Theme.key_windowBackgroundGray, defaults.surface)
            val ink = role(Theme.key_windowBackgroundWhiteBlackText, defaults.onSurface).readableOn(surface)
            val accent = role(Theme.key_windowBackgroundWhiteBlueText, defaults.primary)
            val container = role(Theme.key_chat_outBubble, defaults.primaryContainer)
            fun tone(amount: Float) = Color(ColorUtils.blendARGB(surface.toArgb(), ink.toArgb(), amount))
            val raised = tone(.12f)
            val selected = Color(ColorUtils.blendARGB(surface.toArgb(), accent.toArgb(), .18f))
            val secondary = role(Theme.key_windowBackgroundWhiteGrayText, defaults.onSurfaceVariant).readableOn(surface)
            defaults.copy(primary = accent, onPrimary = defaults.onPrimary.readableOn(accent),
                primaryContainer = container,
                onPrimaryContainer = role(Theme.key_chat_messageTextOut, ink).readableOn(container),
                secondary = secondary, secondaryContainer = selected, onSecondaryContainer = ink.readableOn(selected),
                background = canvas, onBackground = ink.readableOn(canvas), outline = tone(.55f), outlineVariant = tone(.21f),
                surfaceTint = accent, surface = canvas,
                surfaceContainerLowest = Color(ColorUtils.blendARGB(canvas.toArgb(), surface.toArgb(), if (dark) 0.45f else 0.70f)),
                surfaceContainerLow = Color(ColorUtils.blendARGB(canvas.toArgb(), surface.toArgb(), if (dark) 0.75f else 0.85f)),
                surfaceContainer = surface,
                surfaceDim = Color(ColorUtils.blendARGB(canvas.toArgb(), ink.toArgb(), if (dark) 0.0f else 0.04f)),
                surfaceBright = tone(.18f),
                surfaceVariant = raised,
                surfaceContainerHigh = tone(if (dark) .09f else .05f),
                surfaceContainerHighest = tone(if (dark) .15f else .09f),
                onSurface = ink, onSurfaceVariant = secondary)
        } else null
        if (scheme != null) {
            applyMaterialRoles(colors, scheme, dark, colors.get(Theme.key_chat_inBubble, scheme.surfaceContainer.toArgb()))
        } else {
            val dlgBg = colors.get(Theme.key_dialogBackground, colors.get(Theme.key_windowBackgroundWhite, if (dark) 0xff1c1c1e.toInt() else -1))
            val dlgInk = colors.get(Theme.key_dialogTextBlack, if (dark) -1 else 0xff000000.toInt())
            colors.put(Theme.key_dialogTopBackground, ColorUtils.blendARGB(dlgBg, dlgInk, if (dark) 0.10f else 0.06f))
        }
        val mi = if (isMiuix()) {
            val defaults = if (dark) miDark() else miLight()
            fun role(key: Int, fallback: Color) = Color(colors.get(key, fallback.toArgb()))
            miuixCustomPalette(dark,
                role(Theme.key_windowBackgroundGray, defaults.surface),
                role(Theme.key_windowBackgroundWhite, defaults.surfaceContainer),
                role(Theme.key_dialogBackground, defaults.background),
                role(Theme.key_windowBackgroundWhiteInputField, defaults.surfaceContainerHigh),
                role(Theme.key_windowBackgroundWhiteBlackText, defaults.onSurfaceContainer),
                role(Theme.key_windowBackgroundWhiteGrayText, defaults.onSurfaceVariantSummary),
                role(Theme.key_windowBackgroundWhiteBlueText, defaults.primary),
                role(Theme.key_chat_outBubble, defaults.tertiaryContainer),
                role(Theme.key_chat_messageTextOut, defaults.onTertiaryContainer)
            ).also { applyMiuixChrome(colors, dark) }
        } else null
        palette = Palette(dark, true, scheme, mi)
    }

    // Glass owns contrast through capture + tint. Keep the chosen surface color;
    // darkening the palette to distinguish chrome turns frosted glass into a scrim.
    private fun applyMiuixChrome(colors: SparseIntArray, dark: Boolean, standardSurface: Int? = null) {
        val canvas = colors.get(Theme.key_windowBackgroundGray, if (dark) 0xff000000.toInt() else 0xfff7f7f7.toInt())
        val ink = colors.get(Theme.key_windowBackgroundWhiteBlackText, if (dark) -1 else 0xff000000.toInt())
        val chrome = standardSurface ?: colors.get(Theme.key_glass_targetMainTabs, canvas)
        for (key in intArrayOf(Theme.key_actionBarDefault, Theme.key_actionBarDefaultArchived,
            Theme.key_glass_targetMainTopPanel, Theme.key_glass_targetMainTabs,
            Theme.key_chat_topPanelBackground, Theme.key_chat_messagePanelBackground)) {
            colors.put(key, chrome)
        }
        for (key in intArrayOf(Theme.key_actionBarDefaultTitle, Theme.key_actionBarDefaultSubtitle,
            Theme.key_actionBarDefaultIcon, Theme.key_actionBarDefaultSearch, Theme.key_actionBarDefaultSearchPlaceholder,
            Theme.key_actionBarDefaultArchivedTitle, Theme.key_actionBarDefaultArchivedIcon,
            Theme.key_chat_messagePanelText, Theme.key_chat_messagePanelHint, Theme.key_chat_messagePanelIcons,
            Theme.key_chat_topPanelTitle, Theme.key_chat_topPanelMessage, Theme.key_chat_topPanelClose)) {
            colors.put(key, Color(colors.get(key, ink)).readableOn(Color(chrome)).toArgb())
        }
    }

    private fun applyMaterialRoles(colors: SparseIntArray, scheme: ColorScheme, dark: Boolean, incoming: Int) {
        applyNativePalette(colors, scheme.nativeRoles(dark, incoming), dark, Appearance.UI_STYLE_MATERIAL3)
        // Material top app bars use a raised tonal surface, shared with native headers.
        colors.put(Theme.key_glass_targetMainTopPanel, scheme.surfaceContainer.toArgb())
        val canvas = Color(colors.get(Theme.key_windowBackgroundGray, scheme.surface.toArgb()))
        colors.put(Theme.key_telegram_color_text, scheme.primary.readableOn(canvas).toArgb())
        colors.put(Theme.key_undo_background, scheme.inverseSurface.toArgb())
        colors.put(Theme.key_undo_infoColor, scheme.inverseOnSurface.toArgb())
        colors.put(Theme.key_undo_cancelColor, scheme.inversePrimary.readableOn(scheme.inverseSurface).toArgb())
        colors.put(Theme.key_chat_gifSaveHintBackground, scheme.inverseSurface.toArgb())
        colors.put(Theme.key_chat_gifSaveHintText, scheme.inverseOnSurface.toArgb())
    }

    internal fun autoMaterialRoles(dark: Boolean): StylePalettes.Roles {
        val scheme = materialColors(ApplicationLoader.applicationContext, dark, false)
        return scheme.nativeRoles(dark, scheme.surfaceContainer.toArgb())
    }

    @JvmStatic fun applyColors(colors: SparseIntArray, dark: Boolean, roles: StylePalettes.Roles? = null, accent: Int = 0) {
        palette = mapPalette(colors, dark, roles, accent, current())
    }

    // Building a color table must not change the active Compose palette.
    private fun mapPalette(colors: SparseIntArray, dark: Boolean, roles: StylePalettes.Roles?, accent: Int, style: Int): Palette {
        val base = when {
            style != Appearance.UI_STYLE_MATERIAL3 -> null
            roles != null -> materialPalette(roles, dark)
            else -> materialColors(ApplicationLoader.applicationContext, dark, true)
        }
        val autoMi = if (style == Appearance.UI_STYLE_MIUIX && roles == null) automaticMiuix(dark, accent) else null
        val custom = when {
            accent == 0 -> null
            roles != null -> Color(accent).readableOn(Color(roles.surface))
            base != null -> Color(accent).readableOn(base.surfaceContainerLow)
            else -> null
        }
        val onCustom = custom?.let { Color.White.readableOn(it) }
        val scheme = if (custom == null) base else base?.let {
            val container = Color(ColorUtils.blendARGB(
                (if (dark) it.surfaceContainerHigh else it.surfaceContainerLowest).toArgb(),
                custom.toArgb(),
                if (dark) 0.34f else 0.18f
            ))
            val onContainer = (if (dark) Color.White else Color(0xFF111111)).readableOn(container)
            val secContainer = Color(ColorUtils.blendARGB(
                it.surfaceContainerHighest.toArgb(),
                custom.toArgb(),
                if (dark) 0.24f else 0.14f
            ))
            it.copy(
                primary = custom,
                onPrimary = requireNotNull(onCustom),
                primaryContainer = container,
                onPrimaryContainer = onContainer,
                secondary = custom,
                secondaryContainer = secContainer,
                onSecondaryContainer = if (dark) Color.White.readableOn(secContainer) else custom.readableOn(secContainer),
                inversePrimary = container,
                surfaceTint = custom
            )
        }
        val mi by lazy(LazyThreadSafetyMode.NONE) {
            if (roles == null) autoMi?.toComposeColors() ?: if (dark) miDark() else miLight()
            else miuixPalette(roles, dark).let { base ->
                if (custom == null) base else base.copy(primary = custom.readableOn(Color.White),
                    onPrimary = Color.White, primaryVariant = custom, onPrimaryVariant = requireNotNull(onCustom))
            }
        }
        val canvas = roles?.background ?: (scheme?.surface ?: mi.surface).toArgb()
        val surface = roles?.container ?: (scheme?.surfaceContainer ?: mi.surfaceContainer).toArgb()
        val raised = roles?.surfaceVariant ?: (scheme?.surfaceContainerHighest ?: mi.surfaceContainerHighest).toArgb()
        val text = roles?.onSurface ?: (scheme?.onSurface ?: mi.onSurface).toArgb()
        val secondary = roles?.onSurfaceVariant ?: scheme?.onSurfaceVariant?.toArgb()
            ?: ColorUtils.compositeColors(mi.onSurfaceVariantSummary.toArgb(), surface)
        val primary = custom?.toArgb() ?: roles?.primary ?: (scheme?.primary ?: mi.primary).toArgb()
        val inverse = onCustom?.toArgb() ?: roles?.onPrimary ?: (scheme?.onPrimary ?: mi.onPrimary).toArgb()
        val outgoing = roles?.outgoing ?: (scheme?.primaryContainer ?: mi.tertiaryContainer).toArgb()
        val outgoingText = roles?.onOutgoing ?: scheme?.onPrimaryContainer?.toArgb() ?: text
        val accentText = Color(primary).readableOn(Color(surface)).toArgb()
        val outgoingAccent = when {
            roles == null || custom != null -> Color(primary).readableOn(Color(outgoing)).toArgb()
            ColorUtils.calculateContrast(primary, ColorUtils.setAlphaComponent(outgoing, 255)) >= 4.5 -> primary
            else -> roles.onOutgoing
        }
        val divider = roles?.outlineVariant ?: (scheme?.outlineVariant ?: mi.dividerLine).toArgb()
        fun put(color: Int, vararg keys: Int) = keys.forEach { colors.put(it, color) }
        put(canvas, Theme.key_windowBackgroundGray, Theme.key_actionBarDefault, Theme.key_glass_targetMainTopPanel,
            Theme.key_chat_topPanelBackground, Theme.key_actionBarDefaultArchived,
            Theme.key_graySection, Theme.key_dialogBackgroundGray, Theme.key_avatar_backgroundActionBarBlue,
            Theme.key_avatar_backgroundInProfileBlue, Theme.key_chat_compact_background)
        if (colors.get(Theme.key_chat_wallpaper, 0) == 0) {
            colors.put(Theme.key_chat_wallpaper, canvas)
        }
        put(scheme?.surfaceContainerLow?.toArgb() ?: roles?.surface ?: surface, Theme.key_windowBackgroundWhite)
        put(surface, Theme.key_chat_inBubble,
            Theme.key_glass_targetMainTabs, Theme.key_chats_menuBackground, Theme.key_actionBarActionModeDefault,
            Theme.key_chat_emojiPanelBackground, Theme.key_player_background)
        put(scheme?.surfaceContainerHigh?.toArgb() ?: ColorUtils.blendARGB(surface, text, if (dark) .06f else .03f),
            Theme.key_dialogBackground, Theme.key_profile_actionBackground, Theme.key_chat_serviceBackground)
        put(scheme?.surfaceContainerHighest?.toArgb() ?: ColorUtils.blendARGB(surface, text, if (dark) .11f else .06f),
            Theme.key_actionBarDefaultSubmenuBackground)
        put(scheme?.surfaceContainerHigh?.toArgb() ?: roles?.surfaceVariant ?: mi.surfaceContainerHigh.toArgb(),
            Theme.key_dialogSearchBackground, Theme.key_chat_messagePanelBackground)
        put(raised, Theme.key_windowBackgroundWhiteInputField, Theme.key_switchTrack, Theme.key_switch2Track)
        if (scheme != null) {
            put(scheme.error.toArgb(), Theme.key_chats_draft, Theme.key_text_RedRegular, Theme.key_text_RedBold)
            put(scheme.secondary.toArgb(), Theme.key_chats_unreadCounterMuted)
            put(ColorUtils.setAlphaComponent(primary, 15), Theme.key_chats_pinnedOverlay)
            put(ColorUtils.blendARGB(outgoing, outgoingText, .10f), Theme.key_chats_actionPressedBackground)
        }
        put(text, Theme.key_windowBackgroundWhiteBlackText, Theme.key_chats_menuItemText, Theme.key_chats_name,
            Theme.key_chat_messageTextIn, Theme.key_chat_messagePanelText, Theme.key_dialogTextBlack,
            Theme.key_actionBarDefaultTitle, Theme.key_actionBarDefaultIcon, Theme.key_actionBarDefaultSearch,
            Theme.key_actionBarDefaultSubmenuItem, Theme.key_dialogSearchText, Theme.key_chat_inReplyMessageText,
            Theme.key_profile_title, Theme.key_profile_actionIcon, Theme.key_glass_defaultText, Theme.key_glass_defaultIcon,
            Theme.key_chat_serviceText, Theme.key_actionBarDefaultArchivedTitle, Theme.key_actionBarDefaultArchivedIcon,
            Theme.key_actionBarDefaultArchivedSearch, Theme.key_actionBarActionModeDefaultIcon, Theme.key_chat_inTimeSelectedText)
        put(secondary, Theme.key_windowBackgroundWhiteGrayText, Theme.key_windowBackgroundWhiteGrayText2,
            Theme.key_windowBackgroundWhiteGrayIcon, Theme.key_actionBarDefaultSubtitle, Theme.key_actionBarDefaultSubmenuItemIcon,
            Theme.key_actionBarDefaultSearchPlaceholder, Theme.key_chat_messagePanelIcons, Theme.key_chat_messagePanelHint,
            Theme.key_dialogSearchHint, Theme.key_dialogSearchIcon, Theme.key_chats_message, Theme.key_chats_date,
            Theme.key_dialogTextGray, Theme.key_chats_message_threeLines, Theme.key_chat_inTimeText,
            Theme.key_actionBarTabUnactiveText, Theme.key_profile_tabText, Theme.key_chats_menuItemIcon,
            Theme.key_glass_tabUnselected, Theme.key_dialogTextGray2, Theme.key_dialogTextGray3, Theme.key_dialogIcon,
            Theme.key_windowBackgroundWhiteGrayText3, Theme.key_windowBackgroundWhiteGrayText4,
            Theme.key_windowBackgroundWhiteGrayText5, Theme.key_windowBackgroundWhiteGrayText6,
            Theme.key_windowBackgroundWhiteGrayText7, Theme.key_windowBackgroundWhiteGrayText8,
            Theme.key_windowBackgroundWhiteHintText, Theme.key_chat_emojiPanelIcon, Theme.key_graySectionText,
            Theme.key_chats_messageArchived, Theme.key_chats_nameArchived, Theme.key_chats_pinnedIcon,
            Theme.key_chats_muteIcon, Theme.key_avatar_subtitleInProfileBlue, Theme.key_chat_compact_inTimeText)
        put(accentText, Theme.key_windowBackgroundWhiteBlueText, Theme.key_windowBackgroundWhiteBlueText2,
            Theme.key_windowBackgroundWhiteBlueText3, Theme.key_windowBackgroundWhiteBlueText4,
            Theme.key_windowBackgroundWhiteBlueText5, Theme.key_windowBackgroundWhiteBlueText6,
            Theme.key_windowBackgroundWhiteBlueText7, Theme.key_windowBackgroundWhiteBlueHeader,
            Theme.key_windowBackgroundWhiteLinkText, Theme.key_windowBackgroundWhiteValueText, Theme.key_profile_status,
            Theme.key_dialogTextBlue, Theme.key_dialogTextBlue2, Theme.key_dialogTextLink, Theme.key_chat_messageLinkIn,
            Theme.key_chat_inReplyNameText, Theme.key_chat_inSiteNameText, Theme.key_actionBarTabActiveText,
            Theme.key_profile_tabSelectedText, Theme.key_chats_secretName)
        put(primary, Theme.key_windowBackgroundWhiteBlueIcon, Theme.key_switchTrackChecked,
            Theme.key_chat_messagePanelCursor, Theme.key_chat_messagePanelSend, Theme.key_windowBackgroundWhiteInputFieldActivated,
            Theme.key_chats_unreadCounter, Theme.key_chats_actionBackground, Theme.key_featuredStickers_addButton,
            Theme.key_chat_goDownButtonCounterBackground,
            Theme.key_checkbox, Theme.key_radioBackgroundChecked, Theme.key_actionBarTabLine, Theme.key_profile_tabSelectedLine,
            Theme.key_chat_inReplyLine, Theme.key_chat_inPreviewLine, Theme.key_chats_sentCheck, Theme.key_chats_sentReadCheck,
            Theme.key_chat_emojiPanelIconSelected, Theme.key_chat_inAudioSeekbarFill, Theme.key_chat_inVoiceSeekbarFill,
            Theme.key_chat_inLoader, Theme.key_dialogRadioBackgroundChecked, Theme.key_switch2TrackChecked,
            Theme.key_chats_verifiedBackground, Theme.key_profile_verifiedBackground, Theme.key_chat_recordedVoiceBackground)
        put(if (scheme != null) primary else Color(primary).readableOn(Color(inverse)).toArgb(), Theme.key_dialogButton)
        put(roles?.outline ?: (scheme?.outline ?: mi.outline).toArgb(), Theme.key_radioBackground, Theme.key_dialogRadioBackground)
        put(inverse, Theme.key_featuredStickers_buttonText, Theme.key_checkboxCheck, Theme.key_chats_actionIcon,
            Theme.key_chats_unreadCounterText, Theme.key_chats_verifiedCheck, Theme.key_profile_verifiedCheck,
            Theme.key_chat_goDownButtonCounter)
        put(ColorUtils.setAlphaComponent(text, 26), Theme.key_listSelector, Theme.key_settings_listSelector,
            Theme.key_actionBarDefaultSelector, Theme.key_actionBarTabSelector, Theme.key_dialogButtonSelector,
            Theme.key_profile_actionPressedBackground, Theme.key_windowBackgroundWhiteLinkSelection)
        put(divider, Theme.key_divider, Theme.key_sheet_scrollUp)
        put(outgoing, Theme.key_chat_outBubble, Theme.key_chat_compact_outBackground)
        put(outgoingText, Theme.key_chat_messageTextOut, Theme.key_chat_outReplyMessageText, Theme.key_chat_outTimeSelectedText,
            Theme.key_chat_compact_outReplyText)
        // Liquid Glass draws the selected label over a tinted surface, not a message bubble.
        put(scheme?.onSecondaryContainer?.toArgb() ?: accentText, Theme.key_glass_tabSelected, Theme.key_glass_tabSelectedText)
        put(outgoingAccent, Theme.key_chat_outReplyLine, Theme.key_chat_outReplyNameText, Theme.key_chat_outPreviewLine,
            Theme.key_chat_outSiteNameText, Theme.key_chat_messageLinkOut, Theme.key_chat_outSentCheck,
            Theme.key_chat_outSentCheckRead, Theme.key_chat_outSentCheckSelected, Theme.key_chat_outSentCheckReadSelected,
            Theme.key_chat_compact_outCheck, Theme.key_chat_outAudioSeekbarFill, Theme.key_chat_outVoiceSeekbarFill,
            Theme.key_chat_outLoader, Theme.key_chat_compact_outAccent)
        put(ColorUtils.blendARGB(outgoing, outgoingText, .78f), Theme.key_chat_outTimeText, Theme.key_chat_compact_outTimeText)
        put(ColorUtils.blendARGB(surface, primary, .16f), Theme.key_chat_inBubbleSelected)
        put(ColorUtils.blendARGB(outgoing, primary, .16f), Theme.key_chat_outBubbleSelected)
        val glassOutline = if (dark) 0x2EFFFFFF else 0x1F000000
        val glassHairline = if (dark) 0x1EFFFFFF else 0x14000000
        put(glassOutline, Theme.key_chat_compact_glassOutline, Theme.key_chat_compact_inputGlassOutline)
        put(glassHairline, Theme.key_chat_compact_glassHairline)
        put(0, Theme.key_chat_outBubbleGradient1, Theme.key_chat_outBubbleGradient2, Theme.key_chat_outBubbleGradient3,
            Theme.key_chat_compact_backgroundGradient)
        if (scheme != null) {
            applyMaterialRoles(colors, scheme, dark, roles?.incoming ?: surface)
        } else if (roles != null) {
            applyNativePalette(colors, roles, dark, style)
            if (custom != null) {
                val customOutgoing = ColorUtils.blendARGB(
                    surface,
                    primary,
                    if (dark) 0.30f else 0.16f
                )
                val customOutText = Color(if (dark) 0xFFFFFFFF.toInt() else 0xFF111111.toInt())
                    .readableOn(Color(customOutgoing)).toArgb()
                val customOutAccent = Color(primary).readableOn(Color(customOutgoing)).toArgb()
                put(accentText, Theme.key_windowBackgroundWhiteBlueText, Theme.key_windowBackgroundWhiteBlueText2,
                    Theme.key_windowBackgroundWhiteBlueText3, Theme.key_windowBackgroundWhiteBlueText4,
                    Theme.key_windowBackgroundWhiteBlueText5, Theme.key_windowBackgroundWhiteBlueText6,
                    Theme.key_windowBackgroundWhiteBlueText7, Theme.key_windowBackgroundWhiteBlueHeader,
                    Theme.key_windowBackgroundWhiteLinkText, Theme.key_windowBackgroundWhiteValueText,
                    Theme.key_profile_status, Theme.key_profile_tabSelectedText, Theme.key_actionBarTabActiveText,
                    Theme.key_dialogTextBlue, Theme.key_dialogTextBlue2, Theme.key_dialogTextLink,
                    Theme.key_chat_messageLinkIn, Theme.key_chat_inReplyNameText, Theme.key_chat_inSiteNameText,
                    Theme.key_chats_secretName, Theme.key_glass_tabSelected, Theme.key_glass_tabSelectedText)
                put(primary, Theme.key_windowBackgroundWhiteBlueIcon, Theme.key_chats_unreadCounter,
                    Theme.key_switchTrackChecked, Theme.key_switch2TrackChecked, Theme.key_checkbox,
                    Theme.key_checkboxSquareBackground, Theme.key_dialogCheckboxSquareBackground,
                    Theme.key_radioBackgroundChecked, Theme.key_dialogRadioBackgroundChecked,
                    Theme.key_chats_actionBackground, Theme.key_profile_tabSelectedLine,
                    Theme.key_actionBarTabLine, Theme.key_chat_messagePanelSend, Theme.key_chat_messagePanelCursor,
                    Theme.key_windowBackgroundWhiteInputFieldActivated, Theme.key_dialogButton,
                    Theme.key_dialogFloatingButton, Theme.key_chats_tabUnreadActiveBackground,
                    Theme.key_chats_sentCheck, Theme.key_chats_sentReadCheck, Theme.key_chats_verifiedBackground,
                    Theme.key_profile_verifiedBackground, Theme.key_chat_inReplyLine, Theme.key_chat_inPreviewLine,
                    Theme.key_featuredStickers_addButton, Theme.key_chat_emojiPanelIconSelected,
                    Theme.key_chat_inAudioSeekbarFill, Theme.key_chat_inVoiceSeekbarFill,
                    Theme.key_chat_inLoader, Theme.key_chat_recordedVoiceBackground,
                    Theme.key_progressCircle, Theme.key_player_progress, Theme.key_fastScrollActive)
                put(inverse, Theme.key_checkboxCheck, Theme.key_checkboxSquareCheck,
                    Theme.key_dialogCheckboxSquareCheck, Theme.key_chats_actionIcon,
                    Theme.key_chats_unreadCounterText, Theme.key_featuredStickers_buttonText,
                    Theme.key_chats_verifiedCheck, Theme.key_profile_verifiedCheck)
                put(customOutgoing, Theme.key_chat_outBubble, Theme.key_chat_compact_outBackground)
                put(customOutText, Theme.key_chat_messageTextOut, Theme.key_chat_outReplyMessageText,
                    Theme.key_chat_outTimeSelectedText, Theme.key_chat_compact_outReplyText)
                put(customOutAccent, Theme.key_chat_outReplyLine, Theme.key_chat_outReplyNameText,
                    Theme.key_chat_outPreviewLine, Theme.key_chat_outSiteNameText, Theme.key_chat_messageLinkOut,
                    Theme.key_chat_outSentCheck, Theme.key_chat_outSentCheckRead,
                    Theme.key_chat_outSentCheckSelected, Theme.key_chat_outSentCheckReadSelected,
                    Theme.key_chat_compact_outCheck, Theme.key_chat_outAudioSeekbarFill,
                    Theme.key_chat_outVoiceSeekbarFill, Theme.key_chat_outLoader, Theme.key_chat_compact_outAccent)
            }
        }
        if (Appearance.switchColorPreset != 0) {
            put(Appearance.resolveSwitchColor(primary, dark),
                Theme.key_switchTrackChecked, Theme.key_switch2TrackChecked)
        }
        if (isMiuix()) applyMiuixChrome(colors, dark, if (roles == null) mi.surface.toArgb() else null)
        // Always theme permission dialog icon header instead of keeping Telegram's blue fallback.
        if (roles == null) {
            val headerSurface = if (isMiuix()) {
                mi.surfaceContainerHigh.toArgb()
            } else {
                val dlgBg = colors.get(Theme.key_dialogBackground, colors.get(Theme.key_windowBackgroundWhite, if (dark) 0xff1c1c1e.toInt() else -1))
                val dlgInk = colors.get(Theme.key_dialogTextBlack, if (dark) -1 else 0xff000000.toInt())
                ColorUtils.blendARGB(dlgBg, dlgInk, if (dark) 0.10f else 0.06f)
            }
            put(headerSurface, Theme.key_dialogTopBackground)
        }
        // Native/Material overrides can change the bubble colors. Compare the final palette.
        fun link(key: Int, bubble: Int) = ThemeHairline.readableText(colors.get(key), colors.get(bubble))
        put(link(Theme.key_chat_messageLinkIn, Theme.key_chat_inBubble), Theme.key_chat_messageLinkIn)
        put(link(Theme.key_chat_messageLinkOut, Theme.key_chat_outBubble), Theme.key_chat_messageLinkOut)
        fun outline(key: Int) = ThemeHairline.onWallpaper(
            colors.get(key), colors.get(Theme.key_chat_wallpaper, canvas),
            colors.get(Theme.key_chat_wallpaper_gradient_to1), colors.get(Theme.key_chat_wallpaper_gradient_to2),
            colors.get(Theme.key_chat_wallpaper_gradient_to3)
        )
        put(outline(Theme.key_chat_inBubble), Theme.key_chat_inBubbleShadow)
        put(outline(Theme.key_chat_outBubble), Theme.key_chat_outBubbleShadow)
        return Palette(dark, roles != null || accent != 0, scheme,
            if (style == Appearance.UI_STYLE_MIUIX) mi else null, autoMi?.dynamic == true)
    }

    fun showPicker(fragment: BaseFragment, selected: Int, onSelect: (Int) -> Unit): Boolean {
        val ids = pickerIds
        return choices(fragment.context ?: return false, getString(R.string.RG_UiStyle),
            ids.map(RustThemeController::getUiStyleTitle), null, ids.indexOf(selected), true) { onSelect(ids[it]) }
    }

    internal val pickerIds = listOf(
        Appearance.UI_STYLE_DEFAULT, Appearance.UI_STYLE_AIOS,
        Appearance.UI_STYLE_MIUIX, Appearance.UI_STYLE_MATERIAL3
    )

    @JvmStatic fun choices(context: Context, title: String?, entries: List<CharSequence>, descriptions: List<String>?,
                           selected: Int, sheet: Boolean, choose: IntConsumer): Boolean {
        if (!isModern() || entries.any { it is android.text.Spanned }) return false
        val activity = AndroidUtilities.findActivity(context) as? ComponentActivity ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        val parent = activity.findViewById<ViewGroup>(android.R.id.content) ?: return false
        val host = ComposeView(activity)
        val labels = entries.map { it.toString() }
        fun close() { if (host.parent === parent) parent.removeView(host) }
        host.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        host.setContent {
            RustDesign {
                Choices(current(), sheet, title.orEmpty(), getString(R.string.Cancel), labels, descriptions, selected, ::close, getString(R.string.Search)) {
                    if (host.parent === parent) { close(); choose.accept(it) }
                }
            }
        }
        parent.addView(host, 1, 1)
        return true
    }
}

@Composable
internal fun RustDesign(content: @Composable () -> Unit) {
    // Also observe color-only changes while a sheet or a recycled preference row is mounted.
    InterfaceStyle.revision
    val style = InterfaceStyle.current()
    val dark = Theme.isCurrentThemeDark()
    val custom = InterfaceStyle.hasCustomColors()
    val primary = if (custom) Color(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText)) else null
    val surface = if (custom) Color(Theme.getColor(Theme.key_windowBackgroundWhite)) else null
    val scheme = InterfaceStyle.composeColors(dark)
    val font = Appearance.customFont
    val family = remember(font, InterfaceStyle.revision) {
        RustFontController.getRegularTypefaceOrNull()?.let { FontFamily(it) }
    }
    val pack = Appearance.iconReplacement
    val destinationIcons: (ImageVector) -> Int? = remember(pack, InterfaceStyle.revision) {
        { icon ->
            val original = when (icon) {
                DestinationChatIcon -> R.drawable.msg_msgbubble
                DestinationContactsIcon -> R.drawable.msg_contacts
                Icons.Default.Call -> R.drawable.msg_calls
                Icons.Default.Settings -> R.drawable.msg_settings
                Icons.Default.AccountCircle -> R.drawable.msg_openprofile
                Icons.Default.Search -> R.drawable.msg_search
                Icons.Default.Edit -> R.drawable.msg_edit
                Icons.Default.List -> R.drawable.tabs_news_24
                else -> null
            }
            if (IconPacks.hasCustom) original else original?.let(IconPackResolver::resolve)
        }
    }
    // MIUIX 0.8.7 remembers a copy of its text styles without observing replacements.
    // Recreate that provider on a font change; keep normal palette updates in place.
    if (InterfaceStyle.isMiuix()) key(font) {
        CompositionLocalProvider(LocalDestinationIconResource provides destinationIcons) {
            DesignTheme(style, dark, scheme, primary, surface, InterfaceStyle.miuixColors(dark),
                materialFamily = family, content = content)
        }
    } else if (InterfaceStyle.isMaterial()) {
        CompositionLocalProvider(LocalDestinationIconResource provides destinationIcons) {
            DesignTheme(style, dark, scheme, primary, surface, InterfaceStyle.miuixColors(dark),
                materialFamily = family, content = content)
        }
    } else {
        DesignTheme(style, dark, scheme, primary, surface, InterfaceStyle.miuixColors(dark),
            materialFamily = family, content = content)
    }
}

class StyleNavigation(context: Context, private val types: List<TabType>, private val account: Int,
                      click: IntConsumer, longPress: IntConsumer) {
    private var selected by mutableIntStateOf(0)
    private var pressed by mutableIntStateOf(-1)
    private var widths by mutableStateOf(emptyList<Int>())
    private val badges = mutableStateMapOf<Int, String>()
    private var avatars by mutableStateOf<Map<ImageVector, BackupImageView>>(emptyMap())
    private var touchHandler: View.OnTouchListener? = null
    private val compose = ComposeView(context).apply {
        setContent {
            RustDesign {
                val entries = remember(types, org.telegram.messenger.LocaleController.getInstance().currentLocale,
                    androidx.compose.ui.platform.LocalConfiguration.current.locales) {
                    types.map { type ->
                        when (type) {
                            TabType.CHATS -> Destination(getString(R.string.MainTabsChats), DestinationChatIcon)
                            TabType.NEWS -> Destination(getString(R.string.NewsTitle), Icons.Default.List)
                            TabType.CALLS -> Destination(getString(R.string.Calls), Icons.Default.Call)
                            TabType.CONTACTS -> Destination(getString(R.string.MainTabsContacts), DestinationContactsIcon)
                            TabType.SETTINGS -> Destination(getString(R.string.MainTabsSettings), Icons.Default.Settings)
                            TabType.PROFILE -> Destination(getString(R.string.MainTabsProfile), Icons.Default.AccountCircle)
                            TabType.SEARCH -> Destination(getString(R.string.Search), Icons.Default.Search)
                        }
                    }
                }
                val avatarContent: @Composable (ImageVector, Modifier) -> Boolean = { icon, modifier ->
                    val source = avatars[icon]
                    if (source == null) false else {
                        key(account, source) {
                            AndroidView(factory = { NativeAvatarProjection(it, source) }, modifier = modifier,
                                onReset = null, onRelease = { it.release() })
                        }
                        true
                    }
                }
                CompositionLocalProvider(LocalDestinationContent provides avatarContent) {
                    if (InterfaceStyle.isMiuix()) {
                        MiuixDestinationBar(entries, selected, badges, click::accept, longPress::accept,
                            Color(Theme.getColor(Theme.key_glass_targetMainTabs)), pressed, Appearance.showMainTabsTitle,
                            dynamic = InterfaceStyle.miuixDynamicSurface(Theme.isCurrentThemeDark()) != 0)
                    } else if (InterfaceStyle.isMaterial()) {
                        MaterialDestinationBar(entries, selected, badges, widths, Appearance.showMainTabsTitle, click::accept)
                    }
                }
            }
        }
    }
    // Intercept before AndroidComposeView can consume DOWN. A native delegate must
    // receive the entire gesture, including cancellation, rather than only a hold callback.
    val view = object : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean =
            touchHandler?.onTouch(this, event) ?: super.dispatchTouchEvent(event)

        override fun onDetachedFromWindow() {
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            touchHandler?.onTouch(this, cancel)
            cancel.recycle()
            super.onDetachedFromWindow()
        }
    }.apply {
        // The child is the actual capsule. Only its host owns system and corner insets.
        val height = if (InterfaceStyle.isMiuix()) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        addView(compose, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))
    }
    fun setTouchHandler(handler: View.OnTouchListener) { touchHandler = handler }
    fun syncAvatars(tabs: ViewGroup) {
        val next = buildMap {
            types.forEachIndexed { index, type ->
                val source = (tabs.getChildAt(index) as? GlassTabView)?.backupImageView ?: return@forEachIndexed
                val icon = when (type) {
                    TabType.PROFILE -> Icons.Default.AccountCircle
                    TabType.SETTINGS -> Icons.Default.Settings
                    else -> return@forEachIndexed
                }
                source.imageReceiver.setCurrentAccount(account)
                put(icon, source)
            }
        }
        if (avatars != next) avatars = next
    }
    fun syncSlots(tabs: ViewGroup) {
        syncAvatars(tabs)
        if (widths.size == tabs.childCount && widths.indices.all { widths[it] == tabs.getChildAt(it).width }) return
        widths = List(tabs.childCount) { tabs.getChildAt(it).width }
    }
    fun select(position: Int) { selected = position }
    fun press(position: Int) { pressed = position }
    fun badge(position: Int, text: String?) {
        if (text == null) badges.remove(position) else badges[position] = text
    }
}

/** Draw the already attached native avatar; keep its receiver, cache and lifecycle. */
private class NativeAvatarProjection(context: Context, private val source: BackupImageView) : View(context) {
    private val sourceLayout = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val receiver = source.imageReceiver
        // Image loads and animated avatars invalidate this visible projection. The
        // original BackupImageView still owns receiver attachment and account updates.
        receiver.setParentView(this)
        source.addOnLayoutChangeListener(sourceLayout)
    }

    fun release() {
        source.removeOnLayoutChangeListener(sourceLayout)
        // A font/style recreation can attach the new projection before releasing
        // the old one. Never restore another projection that may already be dead.
        if (source.imageReceiver.parentView === this) source.imageReceiver.setParentView(source)
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (source.width <= 0 || source.height <= 0) return
        val save = if (source.alpha < 1f) {
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (source.alpha * 255).toInt())
        } else canvas.save()
        canvas.scale(width.toFloat() / source.width, height.toFloat() / source.height)
        source.draw(canvas)
        canvas.restoreToCount(save)
    }
}
