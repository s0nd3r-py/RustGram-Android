package uz.unnarsx.cherrygram.preferences.tabs

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import me.s0nd3r.rustgram.design.InterfaceStyle
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.glass.GlassTabView
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.ui.mainTabs.MainTabsManager

open class MainTabsPreviewCell(context: Context) : LinearLayout(context) {

    private var editMode = false
    private var onTabsChangedListener: Runnable? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun setEditMode(editMode: Boolean) {
        this.editMode = editMode
    }

    fun setOnTabsChangedListener(listener: Runnable?) {
        this.onTabsChangedListener = listener
    }

    fun setTabs(
        tabs: List<MainTabsManager.Tab>?,
        context: Context,
        resourcesProvider: Theme.ResourcesProvider?,
        currentAccount: Int,
        fromSettings: Boolean,
        showSearch: Boolean
    ) {
        removeAllViews()
        if (tabs == null) {
            return
        }
        val showTitle = CherrygramAppearanceConfig.showMainTabsTitle
        val material = InterfaceStyle.isMaterial()
        val guest = material && !UserConfig.getInstance(currentAccount).isClientActivated
        val hasProfile = tabs.any { it.type == MainTabsManager.TabType.PROFILE && it.enabled }
        for (tab in tabs) {
            if (tab.type == MainTabsManager.TabType.SEARCH && !showSearch) {
                continue
            }
            val effectiveFromSettings = if (tab.type == MainTabsManager.TabType.SETTINGS && !hasProfile) false else fromSettings
            val tabView = if (guest && tab.type == MainTabsManager.TabType.PROFILE) {
                GlassTabView.createStaticTab(context, resourcesProvider, R.drawable.msg_contacts, R.string.MainTabsProfile, showTitle)
            } else if (guest && tab.type == MainTabsManager.TabType.SETTINGS) {
                GlassTabView.createStaticTab(context, resourcesProvider, R.drawable.msg_settings, R.string.Settings, showTitle)
            } else MainTabsManager.createTabView(
                context,
                resourcesProvider,
                currentAccount,
                tab.type,
                effectiveFromSettings,
                showSearch
            )
            tabView.setSelected(tab.type == MainTabsManager.TabType.CHATS, false)
            tabView.alpha = if (tab.enabled) 1.0f else 0.42f
            tabView.setOnClickListener {
                if (!editMode || tab.type == MainTabsManager.TabType.CHATS) {
                    return@setOnClickListener
                }
                tab.enabled = !tab.enabled
                tabView.alpha = if (tab.enabled) 1.0f else 0.42f
                onTabsChangedListener?.run()
            }
            val weight = if (material && showTitle) {
                // Distribute extra space to long labels without truncating them on compact screens.
                val compact = resources.displayMetrics.widthPixels < 1000 && tabs.size >= 6
                tabView.setTextSizeDp(if (compact) 9f else 10f)
                (tabView.measureTextWidth() / resources.displayMetrics.density + 8f).coerceIn(40f, 72f)
            } else 1f
            val lp = LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, weight)
            lp.gravity = Gravity.CENTER_VERTICAL
            if (!showTitle) {
                tabView.setPadding(0, 0, 0, 0)
            }
            addView(tabView, lp)
        }
    }
}
