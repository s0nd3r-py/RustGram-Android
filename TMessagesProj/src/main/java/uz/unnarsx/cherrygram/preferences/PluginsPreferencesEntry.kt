/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Modified for RustGram. See plugin-runtime/licenses/EXTERAGRAM_TERMS.md.
*/

package uz.unnarsx.cherrygram.preferences

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.ActionBarMenuItem
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.NotificationsCheckCell
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.UniversalRecyclerView
import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginInfo
import me.s0nd3r.rustgram.core.RustPluginInstallSheet
import me.s0nd3r.rustgram.plugins.PluginDialogs
import me.s0nd3r.rustgram.plugins.PluginHost
import me.s0nd3r.rustgram.plugins.PluginImport
import me.s0nd3r.rustgram.plugins.PluginStore
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.SimpleActionBarMenu
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper
import java.lang.ref.WeakReference

class PluginsPreferencesEntry : BaseCGPreferencesEntry() {
    private var plugins = emptyList<RustPluginInfo>()
    private var revision = 0
    private var query = ""
    private var searching = false
    private val pending = mutableSetOf<String>()
    private val listener = Runnable { refresh() }

    override fun getTitle(): CharSequence = getString(R.string.RG_Plugins_Title)
    override fun getKey() = "rg_plugins"

    override fun createView(context: Context): View {
        val view = super.createView(context)
        val menu: SimpleActionBarMenu = simpleActionBar.createMenu()
        val add = menu.addItem(MENU_ADD, R.drawable.msg_add)
        add.contentDescription = getString(R.string.RG_Plugins_Actions)
        searchItem = menu.addItem(MENU_SEARCH, R.drawable.msg_search)
            .setIsSearchField(true)
            .setActionBarMenuItemSearchListener(object : ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                override fun onSearchExpand() {
                    searching = true
                    add.visibility = View.GONE
                    updateFilter("")
                }

                override fun onSearchCollapse() {
                    searching = false
                    add.visibility = View.VISIBLE
                    updateFilter("")
                }

                override fun onTextChanged(editText: EditText) {
                    updateFilter(editText.text.toString().trim())
                }
            })
        searchItem.setSearchFieldHint(getString(R.string.Search))
        searchItem.contentDescription = getString(R.string.Search)
        simpleActionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                when (id) {
                    -1 -> finishFragment()
                    MENU_ADD -> showAddSheet()
                }
            }
        })
        return view
    }

    private fun updateFilter(value: String) {
        query = value
        updateRows(false)
        listView.scrollToPosition(0)
    }

    private fun showAddSheet() {
        val activity = parentActivity ?: return
        val titles = arrayOf(
            getString(R.string.RGPluginFile),
            getString(R.string.RGPluginLink),
            getString(R.string.RGPluginPaste)
        )
        val icons = intArrayOf(R.drawable.msg_addfolder, R.drawable.msg_link, R.drawable.msg_edit)
        showDialog(AlertDialog.Builder(activity, resourcesProvider)
            .setTitle(getString(R.string.RG_Plugins_Actions))
            .setItems(titles, icons) { _, which ->
                when (which) {
                    0 -> PluginImport.document(this, REQUEST)
                    1 -> RustPluginInstallSheet.fromLink(this)
                    2 -> PluginDialogs.input(this, getString(R.string.RGPluginSource), multi = true,
                        limit = 128 * 1024, button = R.string.Open) { RustPluginInstallSheet.preview(this, it.toByteArray()) }
                }
            }.create())
    }

    override fun onResume() {
        super.onResume()
        PluginHost.listen(listener, true)
        refresh()
    }

    override fun onPause() {
        PluginHost.listen(listener, false)
        revision++
        super.onPause()
    }

    override fun onFragmentDestroy() {
        PluginHost.listen(listener, false)
        revision++
        super.onFragmentDestroy()
    }

    private fun refresh() {
        val ticket = ++revision
        PluginHost.async({ PluginHost.list() }) { result ->
            if (ticket == revision && !isFinished && result != null) {
                plugins = result
                updateRows(false)
            }
        }
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        if (!searching) {
            items.add(SettingsHelper.asTextDetail(2, R.drawable.msg_search, getString(R.string.RGPluginCatalog),
                getString(R.string.RGPluginCatalogSubtitle)))
            items.add(UItem.asShadow(null))
        }
        val matches = plugins.filter {
            query.isEmpty() || it.name.contains(query, true) || it.author.contains(query, true) ||
                it.id.contains(query, true) || it.description.contains(query, true)
        }.sortedBy { it.name.lowercase() }
        val (builtIn, installed) = matches.partition { RustPluginController.isBuiltIn(it.id) }
        if (searching && matches.isEmpty()) items.add(UItem.asShadow(getString(R.string.RGPluginNoMatches)))
        if (installed.isNotEmpty() || !searching) {
            items.add(UItem.asHeader(getString(R.string.RG_Plugins_Installed)))
            if (installed.isEmpty()) items.add(UItem.asButton(1, R.drawable.msg_add, getString(R.string.RG_Plugins_Actions)))
            installed.forEach { items.add(PluginRow.asPlugin(it, this)) }
            items.add(UItem.asShadow(null))
        }
        if (builtIn.isNotEmpty()) {
            items.add(UItem.asHeader(getString(R.string.RGPluginBuiltIn)))
            builtIn.forEach { items.add(PluginRow.asPlugin(it, this)) }
            items.add(UItem.asShadow(null))
        }
        if (!searching) {
            items.add(UItem.asButton(3, R.drawable.msg_link, getString(R.string.RGPluginAttribution)))
            items.add(UItem.asShadow(null))
        }
    }

    private class PluginCell(context: Context, provider: Theme.ResourcesProvider?) :
        NotificationsCheckCell(context, 21, 70, true, provider) {
        var onAction: ((Boolean) -> Unit)? = null

        init {
            setDrawLine(true)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = android.widget.Button::class.java.name
            info.isCheckable = false
            info.isChecked = false
            info.isClickable = true
            val state = getString(if (isChecked) R.string.NotificationsOn else R.string.NotificationsOff)
            info.contentDescription = info.contentDescription.toString() + ", " + state
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, getString(R.string.Settings)))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.string.RGPluginEnable,
                getString(if (isChecked) R.string.Disable else R.string.Enable)))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfo.ACTION_CLICK || action == R.string.RGPluginEnable) {
                val callback = onAction ?: return false
                if (!isEnabled) return false
                callback(action == R.string.RGPluginEnable)
                return true
            }
            return super.performAccessibilityAction(action, arguments)
        }
    }

    private class PluginRow : UItem.UItemFactory<PluginCell>() {
        override fun createView(context: Context, listView: RecyclerListView?, currentAccount: Int,
                                classGuid: Int, resourcesProvider: Theme.ResourcesProvider?) =
            PluginCell(context, resourcesProvider)

        override fun bindView(view: View, item: UItem, divider: Boolean, adapter: UniversalAdapter,
                              listView: UniversalRecyclerView?) {
            val cell = view as PluginCell
            val plugin = item.`object` as RustPluginInfo
            val owner = item.object2 as WeakReference<*>
            cell.onAction = { toggle -> (owner.get() as? PluginsPreferencesEntry)?.performPluginAction(plugin, toggle) }
            cell.setAnimationsEnabled(cell.tag == plugin.id)
            cell.tag = plugin.id
            cell.setTextAndValueAndIconAndCheck(item.text, item.subtext, item.iconResId, item.checked, 0, true, divider, false)
        }

        override fun equals(a: UItem, b: UItem) =
            (a.`object` as? RustPluginInfo)?.id == (b.`object` as? RustPluginInfo)?.id

        override fun contentsEquals(a: UItem, b: UItem) =
            equals(a, b) && a.`object` == b.`object` && a.subtext == b.subtext && a.iconResId == b.iconResId

        companion object {
            init { setup(PluginRow()) }

            fun asPlugin(info: RustPluginInfo, owner: PluginsPreferencesEntry): UItem {
                val failed = PluginHost.failed(info.id)
                val risk = PluginHost.metadata(info.id)?.optString("risk", "low") ?: "low"
                val meta = listOf(
                    if (failed) getString(R.string.RGPluginFailed) else "",
                    info.version.take(24), info.author.take(60),
                    if (risk != "low") RustPluginInstallSheet.riskLabel(risk) else ""
                ).filter { it.isNotBlank() }.joinToString(" · ")
                return UItem.ofFactory(PluginRow::class.java).apply {
                    id = info.id.hashCode()
                    object2 = WeakReference(owner)
                    `object` = info
                    text = info.name.take(80)
                    subtext = meta.ifBlank { getString(if (info.enabled) R.string.NotificationsOn else R.string.NotificationsOff) }
                    iconResId = if (failed) R.drawable.msg_info else R.drawable.msg_settings
                    checked = info.enabled
                }
            }
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val info = item.`object` as? RustPluginInfo
        if (info != null) {
            val switchHit = if (LocaleController.isRTL) x in 0f..dp(76f).toFloat() else x >= view.width - dp(76f)
            performPluginAction(info, switchHit)
            return
        }
        when (item.id) {
            1 -> showAddSheet()
            2 -> presentFragment(PluginCatalogActivity())
            3 -> parentActivity?.let { Browser.openUrl(it, "https://github.com/exteraSquad/exteraGram") }
        }
    }

    private fun performPluginAction(info: RustPluginInfo, toggle: Boolean) {
        if (isFinished || info.id in pending || info !in plugins) return
        if (!toggle) {
            presentFragment(RustPluginSettingsActivity(info))
            return
        }
        PluginDialogs.confirmToggle(this, info) { digest ->
            if (!isFinished && info in plugins && pending.add(info.id)) {
                PluginHost.async({ PluginHost.toggle(info.id, !info.enabled, digest) }) { ok ->
                    pending.remove(info.id)
                    if (!isFinished && ok != true && !PluginHost.failed(info.id)) PluginDialogs.error(this)
                }
            }
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if (requestCode != REQUEST || resultCode != Activity.RESULT_OK) return
        PluginImport.file(this, data?.data ?: return, PluginStore.MAX_BYTES) { RustPluginInstallSheet.preview(this, it) }
    }

    companion object {
        private const val REQUEST = 7419
        private const val MENU_ADD = 10
        private const val MENU_SEARCH = 11
    }
}
