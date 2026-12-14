package me.s0nd3r.rustgram.design

import android.content.Context
import android.util.SparseIntArray
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.core.RustThemeController
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig as Appearance
import uz.unnarsx.cherrygram.core.ui.mainTabs.MainTabsManager.TabType
import java.util.function.IntConsumer

object InterfaceStyle {
    // Draw paths consult only a primitive. Reading preferences here for every bubble is expensive.
    @Volatile private var active = -1
    private val observers = LinkedHashSet<Runnable>()
    internal var revision by mutableIntStateOf(0)
        private set

    @JvmStatic fun current(): Int {
        val cached = active
        if (cached != -1) return cached
        if (ApplicationLoader.applicationContext == null) return 2
        return Appearance.uiStyle.also { active = it }
    }
    @JvmStatic fun isModern() = current() == 1 || current() == 3

    @JvmStatic fun messageAction(owner: View): View = ComposeView(owner.context).apply {
        setContent {
            RustDesign {
                ComposeAction(current(), getString(R.string.NewMessageTitle)) {
                    if (owner.isEnabled && owner.isClickable && owner.isShown) owner.performClick()
                }
            }
        }
    }

    @JvmStatic fun linkMenu(row: View, action: Runnable): Boolean {
        if (current() != 3 || !row.isAttachedToWindow) return false
        val parent = AndroidUtilities.findActivity(row.context)?.findViewById<ViewGroup>(android.R.id.content) ?: return false
        val origin = IntArray(2).also(parent::getLocationInWindow)
        val position = IntArray(2).also(row::getLocationInWindow)
        val host = ComposeView(parent.context)
        host.x = (position[0] - origin[0]).toFloat()
        host.y = (position[1] - origin[1] + row.height).toFloat()
        fun close() { parent.removeView(host) }
        host.setContent {
            RustDesign {
                DropdownMenu(expanded = true, onDismissRequest = ::close) {
                    DropdownMenuItem(text = { Text(getString(R.string.CopyLink)) }, onClick = {
                        close()
                        action.run()
                    })
                }
            }
        }
        parent.addView(host, row.width, 1)
        return true
    }

    private val themeObserver = NotificationCenter.NotificationCenterDelegate { _, _, _ -> refresh() }
    private fun refresh() {
        revision++
        observers.toList().forEach { it.run() }
    }
    @JvmStatic fun changed() {
        active = Appearance.uiStyle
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

    internal fun custom() = Appearance.customAccentArgb != 0 ||
        Appearance.colorSchemeId.let { it.isNotEmpty() && it != RustThemeController.SCHEME_AUTO_RUST }

    @JvmStatic fun applyColors(colors: SparseIntArray, dark: Boolean) {
        if (custom()) return
        val scheme = if (current() == 3) materialColors(ApplicationLoader.applicationContext, dark, true) else null
        fun tone(light: Long, night: Long) = (if (dark) night else light).toInt()
        val canvas = scheme?.surface?.toArgb() ?: tone(0xfff3f4f6, 0xff000000)
        val surface = scheme?.surfaceContainer?.toArgb() ?: tone(0xffffffff, 0xff1c1c1e)
        val raised = scheme?.surfaceContainerHigh?.toArgb() ?: tone(0xffe9eaee, 0xff303032)
        val text = scheme?.onSurface?.toArgb() ?: tone(0xff151517, 0xfff3f3f3)
        val secondary = scheme?.onSurfaceVariant?.toArgb() ?: tone(0xff61636a, 0xffb2b2b7)
        val primary = scheme?.primary?.toArgb() ?: tone(0xff1665db, 0xff78adff)
        val inverse = scheme?.onPrimary?.toArgb() ?: tone(0xffffffff, 0xff002e65)
        val outgoing = scheme?.primaryContainer?.toArgb() ?: tone(0xffd6e8ff, 0xff123e73)
        val outgoingText = scheme?.onPrimaryContainer?.toArgb() ?: text
        fun put(color: Int, vararg keys: Int) = keys.forEach { colors.put(it, color) }
        put(canvas, Theme.key_windowBackgroundGray, Theme.key_actionBarDefault, Theme.key_glass_targetMainTopPanel,
            Theme.key_chat_topPanelBackground, Theme.key_chat_messagePanelBackground, Theme.key_chat_wallpaper,
            Theme.key_graySection, Theme.key_dialogBackgroundGray)
        put(surface, Theme.key_windowBackgroundWhite, Theme.key_dialogBackground, Theme.key_chat_inBubble,
            Theme.key_glass_targetMainTabs, Theme.key_chats_menuBackground, Theme.key_actionBarDefaultSubmenuBackground)
        put(raised, Theme.key_dialogSearchBackground, Theme.key_windowBackgroundWhiteInputField, Theme.key_switchTrack)
        put(text, Theme.key_windowBackgroundWhiteBlackText, Theme.key_chats_menuItemText, Theme.key_chats_name,
            Theme.key_chat_messageTextIn, Theme.key_chat_messagePanelText, Theme.key_dialogTextBlack,
            Theme.key_actionBarDefaultTitle, Theme.key_actionBarDefaultIcon, Theme.key_actionBarDefaultSearch,
            Theme.key_actionBarDefaultSubmenuItem, Theme.key_dialogSearchText, Theme.key_chat_inReplyMessageText)
        put(secondary, Theme.key_windowBackgroundWhiteGrayText, Theme.key_windowBackgroundWhiteGrayText2,
            Theme.key_windowBackgroundWhiteGrayIcon, Theme.key_actionBarDefaultSubtitle, Theme.key_actionBarDefaultSubmenuItemIcon,
            Theme.key_actionBarDefaultSearchPlaceholder, Theme.key_chat_messagePanelIcons, Theme.key_chat_messagePanelHint,
            Theme.key_dialogSearchHint, Theme.key_dialogSearchIcon, Theme.key_chats_message, Theme.key_chats_date,
            Theme.key_dialogTextGray, Theme.key_chats_message_threeLines, Theme.key_chat_inTimeText,
            Theme.key_actionBarTabUnactiveText, Theme.key_profile_tabText, Theme.key_chats_menuItemIcon)
        put(primary, Theme.key_windowBackgroundWhiteBlueText, Theme.key_windowBackgroundWhiteBlueText2,
            Theme.key_windowBackgroundWhiteBlueHeader, Theme.key_windowBackgroundWhiteBlueIcon, Theme.key_switchTrackChecked,
            Theme.key_windowBackgroundWhiteValueText, Theme.key_chat_messagePanelCursor, Theme.key_chat_messagePanelSend,
            Theme.key_chats_unreadCounter, Theme.key_chats_actionBackground, Theme.key_featuredStickers_addButton,
            Theme.key_dialogButton, Theme.key_dialogTextBlue, Theme.key_checkbox, Theme.key_radioBackgroundChecked,
            Theme.key_actionBarTabActiveText, Theme.key_actionBarTabLine, Theme.key_profile_tabSelectedText,
            Theme.key_profile_tabSelectedLine, Theme.key_chat_outSentCheck, Theme.key_chat_outSentCheckRead)
        put(inverse, Theme.key_featuredStickers_buttonText, Theme.key_checkboxCheck, Theme.key_chats_actionIcon,
            Theme.key_chats_unreadCounterText)
        put(ColorUtils.setAlphaComponent(text, 24), Theme.key_listSelector, Theme.key_settings_listSelector,
            Theme.key_actionBarDefaultSelector, Theme.key_actionBarTabSelector, Theme.key_divider)
        put(outgoing, Theme.key_chat_outBubble)
        put(outgoingText, Theme.key_chat_messageTextOut, Theme.key_chat_outReplyMessageText)
        put(ColorUtils.blendARGB(outgoing, outgoingText, .72f), Theme.key_chat_outTimeText)
        put(ColorUtils.blendARGB(surface, primary, .16f), Theme.key_chat_inBubbleSelected)
        put(ColorUtils.blendARGB(outgoing, primary, .16f), Theme.key_chat_outBubbleSelected)
        put(0, Theme.key_chat_outBubbleGradient1, Theme.key_chat_outBubbleGradient2, Theme.key_chat_outBubbleGradient3,
            Theme.key_chat_inBubbleShadow, Theme.key_chat_outBubbleShadow)
    }

    fun showPicker(fragment: BaseFragment, selected: Int, onSelect: (Int) -> Unit): Boolean {
        val ids = listOf(2, 1, 3)
        return choices(fragment.context ?: return false, getString(R.string.RG_UiStyle),
            ids.map(RustThemeController::getUiStyleTitle), null, ids.indexOf(selected), true) { onSelect(ids[it]) }
    }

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
    val context = LocalContext.current
    val revision = InterfaceStyle.revision
    val style = InterfaceStyle.current()
    val dark = Theme.isCurrentThemeDark()
    val custom = InterfaceStyle.custom()
    val primary = if (custom) Color(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText)) else null
    val surface = if (custom) Color(Theme.getColor(Theme.key_windowBackgroundWhite)) else null
    val scheme = remember(context, revision, dark, style, primary, surface) {
        if (style == 1) null else materialColors(context, dark, !custom).let {
            if (custom) it.copy(primary = primary!!, surface = surface!!, surfaceContainer = surface,
                onSurface = Color(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))) else it
        }
    }
    DesignTheme(style, dark, scheme, primary, surface, content)
}

class StyleNavigation(context: Context, types: List<TabType>, click: IntConsumer, longPress: IntConsumer) {
    private var selected by mutableIntStateOf(0)
    private val badges = mutableStateMapOf<Int, String>()
    val view = ComposeView(context).apply {
        setContent {
            RustDesign {
                val entries = types.map { type ->
                    when (type) {
                        TabType.CHATS -> Destination(getString(R.string.MainTabsChats), Icons.Default.ChatBubble)
                        TabType.CALLS -> Destination(getString(R.string.Calls), Icons.Default.Call)
                        TabType.CONTACTS -> Destination(getString(R.string.MainTabsContacts), Icons.Default.People)
                        TabType.SETTINGS -> Destination(getString(R.string.Settings), Icons.Default.Settings)
                        TabType.PROFILE -> Destination(getString(R.string.MainTabsProfile), Icons.Default.AccountCircle)
                        TabType.SEARCH -> Destination(getString(R.string.Search), Icons.Default.Search)
                    }
                }
                DestinationBar(InterfaceStyle.current(), entries, selected, badges, click::accept, longPress::accept,
                    getString(R.string.AccDescrOpenMenu))
            }
        }
    }
    fun select(position: Int) { selected = position }
    fun badge(position: Int, text: String?) {
        if (text == null) badges.remove(position) else badges[position] = text
    }
}
