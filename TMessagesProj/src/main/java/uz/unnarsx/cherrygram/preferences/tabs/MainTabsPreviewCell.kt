package uz.unnarsx.cherrygram.preferences.tabs

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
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
        val hasProfile = tabs.any { it.type == MainTabsManager.TabType.PROFILE && it.enabled }
        for (tab in tabs) {
            if (tab.type == MainTabsManager.TabType.SEARCH && !showSearch) {
                continue
            }
            val effectiveFromSettings = if (tab.type == MainTabsManager.TabType.SETTINGS && !hasProfile) false else fromSettings
            val tabView = MainTabsManager.createTabView(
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
            val lp = LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1.0f)
            lp.gravity = Gravity.CENTER_VERTICAL
            if (!showTitle) {
                tabView.setPadding(0, 0, 0, 0)
            }
            addView(tabView, lp)
        }
    }
}
