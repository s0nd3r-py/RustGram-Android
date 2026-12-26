package uz.unnarsx.cherrygram.preferences

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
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

class PluginsPreferencesEntry : BaseCGPreferencesEntry() {
    private var plugins = emptyList<RustPluginInfo>()
    private var revision = 0
    private val listener = Runnable { refresh() }

    override fun getTitle(): CharSequence = getString(R.string.RG_Plugins_Title)
    override fun getKey() = "rg_plugins"

    override fun createView(context: Context): View {
        val view = super.createView(context)
        val menu: SimpleActionBarMenu = simpleActionBar.createMenu()
        menu.addItem(MENU_ADD, R.drawable.msg_add)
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
        val installed = plugins.withIndex().filter { !RustPluginController.isBuiltIn(it.value.id) }
        val builtIn = plugins.withIndex().filter { RustPluginController.isBuiltIn(it.value.id) }

        items.add(UItem.asHeader(getString(R.string.RGPluginCatalog)))
        items.add(SettingsHelper.asTextDetail(2, R.drawable.msg_search, getString(R.string.RGPluginCatalog), getString(R.string.RGPluginCatalogSubtitle)))
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader(getString(R.string.RG_Plugins_Installed)))
        if (installed.isEmpty()) {
            items.add(UItem.asButton(1, R.drawable.msg_add, getString(R.string.RG_Plugins_Actions)))
        } else {
            for ((index, info) in installed) {
                val failed = PluginHost.failed(info.id)
                val risk = PluginHost.metadata(info.id)?.optString("risk", "low") ?: "low"
                val riskTag = if (risk != "low") me.s0nd3r.rustgram.core.RustPluginInstallSheet.riskLabel(risk) else ""
                val meta = listOf(info.version.take(24), info.author.take(60), riskTag)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                val detail = if (failed) {
                    listOf(getString(R.string.RGPluginFailed), meta).filter { it.isNotBlank() }.joinToString(" · ")
                } else meta.ifBlank { getString(if (info.enabled) R.string.NotificationsOn else R.string.NotificationsOff) }
                items.add(SettingsHelper.asTextDetail(100 + index, R.drawable.msg_settings, info.name.take(80), detail))
            }
        }
        items.add(UItem.asShadow(null))

        if (builtIn.isNotEmpty()) {
            items.add(UItem.asHeader(getString(R.string.RGPluginBuiltIn)))
            for ((index, info) in builtIn) {
                val failed = PluginHost.failed(info.id)
                val state = when {
                    failed -> R.string.RGPluginFailed
                    info.enabled -> R.string.NotificationsOn
                    else -> R.string.NotificationsOff
                }
                val detail = listOf(getString(state), info.version.take(24), info.author.take(60))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                items.add(SettingsHelper.asTextDetail(100 + index, R.drawable.msg_settings, info.name.take(80), detail))
            }
            items.add(UItem.asShadow(null))
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            1 -> showAddSheet()
            2 -> presentFragment(PluginCatalogActivity())
            else -> plugins.getOrNull(item.id - 100)?.let { presentFragment(RustPluginSettingsActivity(it)) }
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
    }
}
