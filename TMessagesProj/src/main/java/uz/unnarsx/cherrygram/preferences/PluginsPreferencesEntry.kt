package uz.unnarsx.cherrygram.preferences

import android.app.Activity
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
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

class PluginsPreferencesEntry : BaseCGPreferencesEntry() {
    private var plugins = emptyList<RustPluginInfo>()
    private var revision = 0
    private val listener = Runnable { refresh() }

    override fun getTitle(): CharSequence = getString(R.string.RG_Plugins_Title)
    override fun getKey() = "rg_plugins"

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
        items.add(UItem.asHeader(getString(R.string.RG_Plugins_Actions)))
        items.add(UItem.asButton(1, R.drawable.msg_addfolder, getString(R.string.RGPluginFile)))
        items.add(UItem.asButton(2, R.drawable.msg_link, getString(R.string.RGPluginLink)))
        items.add(UItem.asButton(3, R.drawable.msg_edit, getString(R.string.RGPluginPaste)))
        items.add(UItem.asShadow(null))
        for (builtIn in listOf(false, true)) {
            val entries = plugins.withIndex().filter { RustPluginController.isBuiltIn(it.value.id) == builtIn }
            if (entries.isEmpty()) continue
            items.add(UItem.asHeader(getString(if (builtIn) R.string.RGPluginBuiltIn else R.string.RG_Plugins_Installed)))
            for ((index, info) in entries) {
                val state = when {
                    PluginHost.failed(info.id) -> R.string.RGPluginFailed
                    info.enabled -> R.string.NotificationsOn
                    else -> R.string.NotificationsOff
                }
                val detail = listOf(getString(state), info.version.take(24), info.author.take(60))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                items.add(SettingsHelper.asTextDetail(100 + index, R.drawable.msg_settings, info.name.take(80), detail))
            }
            items.add(UItem.asShadow(null))
        }
        items.add(UItem.asButton(4, R.drawable.settings_filled_solar, getString(R.string.RGPluginPacks)))
        items.add(UItem.asShadow(null))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            1 -> PluginImport.document(this, REQUEST)
            2 -> RustPluginInstallSheet.fromLink(this)
            3 -> PluginDialogs.input(this, getString(R.string.RGPluginSource), multi = true,
                limit = 128 * 1024, button = R.string.Open) { RustPluginInstallSheet.preview(this, it.toByteArray()) }
            4 -> presentFragment(IconPacksPreferencesEntry())
            else -> plugins.getOrNull(item.id - 100)?.let { presentFragment(RustPluginSettingsActivity(it)) }
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if (requestCode != REQUEST || resultCode != Activity.RESULT_OK) return
        PluginImport.file(this, data?.data ?: return, PluginStore.MAX_BYTES) { RustPluginInstallSheet.preview(this, it) }
    }

    companion object { private const val REQUEST = 7419 }
}
