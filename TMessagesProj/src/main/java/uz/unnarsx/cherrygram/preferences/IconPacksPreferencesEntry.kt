package uz.unnarsx.cherrygram.preferences

import android.app.Activity
import android.content.Intent
import android.view.View
import me.s0nd3r.rustgram.plugins.IconPacks
import me.s0nd3r.rustgram.plugins.IconPackSheet
import me.s0nd3r.rustgram.plugins.IconPackZip
import me.s0nd3r.rustgram.plugins.PluginDialogs
import me.s0nd3r.rustgram.plugins.PluginImport
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig as Appearance

class IconPacksPreferencesEntry : BaseCGPreferencesEntry() {
    private var packs = emptyList<IconPacks.Info>()
    private var revision = 0
    private var selecting = false

    override fun getTitle(): CharSequence = getString(R.string.RGPluginPacks)
    override fun getKey() = "rg_icons"

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onFragmentDestroy() {
        revision++
        super.onFragmentDestroy()
    }

    private fun refresh() {
        if (isFinished) return
        val ticket = ++revision
        IconPacks.list { result ->
            if (ticket != revision || isFinished) return@list
            if (result == null) PluginDialogs.error(this) else {
                packs = result
                updateRows(false)
            }
        }
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asButton(FILE, R.drawable.msg_addfolder, getString(R.string.RGPluginFile)))
        items.add(UItem.asButton(LINK, R.drawable.msg_link, getString(R.string.RGPluginLink)))
        items.add(UItem.asShadow(null))
        val active = IconPacks.activeId
        if (packs.isNotEmpty()) {
            items.add(UItem.asHeader(getString(R.string.RG_Plugins_Installed)))
            for ((index, pack) in packs.withIndex()) {
                val details = listOf(pack.author, pack.version).filter { it.isNotBlank() }.joinToString(" · ")
                items.add(UItem.asRadio(CUSTOM + index, pack.name, details).setChecked(active == pack.id))
            }
            items.add(UItem.asShadow(getString(R.string.RGIconPackRemoveHint)))
        }
        items.add(UItem.asHeader(getString(R.string.RGPluginBuiltIn)))
        val builtin = Appearance.iconReplacement
        fun row(value: Int, label: String) {
            items.add(UItem.asRadio(BUILTIN + value, label).setChecked(active == null && builtin == value))
        }
        row(Appearance.ICON_REPLACE_NONE, getString(R.string.Default))
        row(Appearance.ICON_REPLACE_SOLAR, getString(R.string.AP_IconReplacement_Solar))
        row(Appearance.ICON_REPLACE_MATERIAL_ROUNDED, "Material Rounded")
        row(Appearance.ICON_REPLACE_MATERIAL_FILLED, "Material Filled")
        items.add(UItem.asShadow(null))
    }

    private fun completed(success: Boolean?) {
        selecting = false
        if (isFinished) return
        if (success != true) PluginDialogs.error(this, R.string.RGIconPackError)
        refresh()
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (selecting) return
        when (item.id) {
            FILE -> PluginImport.document(this, REQUEST)
            LINK -> IconPackSheet.link(this, null, Runnable { refresh() })
            in BUILTIN..BUILTIN + 3 -> {
                val value = item.id - BUILTIN
                if (!IconPacks.hasCustom && value == Appearance.iconReplacement) return
                selecting = true
                IconPacks.select(null, value, ::completed)
            }
            else -> {
                val pack = packs.getOrNull(item.id - CUSTOM) ?: return
                if (IconPacks.activeId == pack.id) return
                selecting = true
                IconPacks.select(pack.id, null, ::completed)
            }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        val pack = packs.getOrNull(item.id - CUSTOM) ?: return false
        val context = parentActivity ?: return false
        if (selecting) return false
        showDialog(AlertDialog.Builder(context, resourceProvider)
            .setTitle(pack.name).setMessage(getString(R.string.RGIconPackRemove))
            .setNegativeButton(getString(R.string.Cancel), null)
            .setPositiveButton(getString(R.string.Delete)) { _, _ ->
                selecting = true
                IconPacks.remove(pack.id, ::completed)
            }.create())
        return true
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if (requestCode != REQUEST || resultCode != Activity.RESULT_OK) return
        PluginImport.file(this, data?.data ?: return, IconPackZip.MAX_BYTES) {
            IconPackSheet.preview(this, it, Runnable { refresh() })
        }
    }

    private companion object {
        const val REQUEST = 7420
        const val FILE = 1
        const val LINK = 2
        const val BUILTIN = 10
        const val CUSTOM = 100
    }
}
