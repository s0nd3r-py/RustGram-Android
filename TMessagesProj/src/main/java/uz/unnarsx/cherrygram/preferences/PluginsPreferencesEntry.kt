package uz.unnarsx.cherrygram.preferences

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginInfo
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

class PluginsPreferencesEntry : BaseCGPreferencesEntry() {

    private val importPluginFileRow = 1
    private val pastePluginSourceRow = 2
    private var plugins: List<RustPluginInfo> = emptyList()

    companion object {
        private const val REQ_PICK_PLUGIN = 7419
    }

    override fun getTitle(): CharSequence = getString(R.string.RG_Plugins_Title)

    override fun getKey(): String = "rg_plugins"

    override fun onFragmentCreate(): Boolean {
        RustPluginController.ensureInitialized()
        plugins = RustPluginController.listAll()
        return super.onFragmentCreate()
    }

    override fun onResume() {
        super.onResume()
        plugins = RustPluginController.listAll()
        updateRows(false)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.RG_Plugins_Actions)))
        items.add(UItem.asButton(importPluginFileRow, R.drawable.msg_addfolder, getString(R.string.RG_Plugins_ImportFile)))
        items.add(UItem.asButton(pastePluginSourceRow, R.drawable.msg_edit, getString(R.string.RG_Plugins_PasteCode)))
        items.add(UItem.asShadow(getString(R.string.RG_Plugins_CompatDesc)))

        items.add(UItem.asHeader(getString(R.string.RG_Plugins_Installed)))
        if (plugins.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.RG_Plugins_Empty)))
            return
        }
        for (i in plugins.indices) {
            val p = plugins[i]
            val wsStatus = if (p.id == me.s0nd3r.rustgram.features.TgWsProxyEngine.PLUGIN_ID) {
                if (me.s0nd3r.rustgram.features.TgWsProxyEngine.isRunning()) {
                    " · Active 127.0.0.1:${me.s0nd3r.rustgram.features.TgWsProxyEngine.getActivePort()}"
                } else {
                    " · Stopped"
                }
            } else {
                ""
            }
            val sub = "${p.author} · v${p.version} · ${p.hookCount} hooks$wsStatus"
            items.add(
                SettingsHelper.asSwitchCG(100 + i, p.name, "${p.description}\n$sub")
                    .setChecked(p.enabled)
                    .setClickCallback {
                        RustPluginController.togglePlugin(p.id, !p.enabled)
                        plugins = RustPluginController.listAll()
                        updateRows(true)
                    }
            )
            items.add(UItem.asButton(500 + i, R.drawable.msg_settings, getString(R.string.RG_Plugins_Configure), p.id))
        }
        items.add(UItem.asShadow(null))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id == importPluginFileRow) {
            val act = parentActivity ?: return
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            act.startActivityForResult(intent, REQ_PICK_PLUGIN)
        } else if (item.id == pastePluginSourceRow) {
            showPastePluginDialog()
        } else if (item.id >= 100 && item.id < 100 + plugins.size) {
            val p = plugins[item.id - 100]
            RustPluginController.togglePlugin(p.id, !p.enabled)
            plugins = RustPluginController.listAll()
            updateRows(true)
        } else if (item.id >= 500 && item.id < 500 + plugins.size) {
            val p = plugins[item.id - 500]
            showPluginConfigDialog(p)
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_PICK_PLUGIN && resultCode == Activity.RESULT_OK && data?.data != null) {
            installFromUri(data.data!!)
        }
    }

    private fun installFromUri(uri: Uri) {
        val ctx = context ?: return
        try {
            val text = ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            if (text.isNullOrBlank()) {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Plugins_InstallError)).show()
                return
            }
            val name = uri.lastPathSegment ?: "imported.plugin"
            val installed = RustPluginController.installFromSource(name, text)
            if (installed != null) {
                plugins = RustPluginController.listAll()
                updateRows(true)
                BulletinFactory.of(this).createSuccessBulletin("${installed.name} v${installed.version}").show()
            } else {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Plugins_InstallError)).show()
            }
        } catch (_: Throwable) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Plugins_InstallError)).show()
        }
    }

    private fun showPastePluginDialog() {
        val act = parentActivity ?: return
        val input = EditText(act).apply {
            hint = "__id__ = \"custom_plugin\"\n__name__ = \"Custom\"\n..."
            minLines = 6
            maxLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
            setHintTextColor(Theme.getColor(Theme.key_dialogTextGray2))
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val pad = AndroidUtilities.dp(18f)
            setPadding(pad, AndroidUtilities.dp(8f), pad, 0)
            addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        }
        AlertDialog.Builder(act)
            .setTitle(getString(R.string.RG_Plugins_PasteCode))
            .setView(box)
            .setPositiveButton(getString(R.string.Add)) { _, _ ->
                val code = input.text?.toString() ?: ""
                val info = RustPluginController.installFromSource("pasted.plugin", code)
                if (info != null) {
                    plugins = RustPluginController.listAll()
                    updateRows(true)
                    BulletinFactory.of(this).createSuccessBulletin("${info.name} v${info.version}").show()
                } else {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Plugins_InstallError)).show()
                }
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .show()
    }

    private fun showPluginConfigDialog(plugin: RustPluginInfo) {
        val ctx = parentActivity ?: return
        val settings = RustPluginController.getSettings(plugin.id)
        val labels = ArrayList<String>()
        val actions = ArrayList<Runnable>()

        for (item in settings) {
            if (item.kind == "switch" && item.key.isNotEmpty()) {
                val cur = item.currentValue.equals("true", ignoreCase = true) || item.currentValue == "1"
                labels.add("${item.title}: ${if (cur) "ON" else "OFF"}")
                actions.add(Runnable {
                    RustPluginController.saveSetting(plugin.id, item.key, if (cur) "False" else "True")
                    BulletinFactory.of(this).createSuccessBulletin("${item.title}: ${if (cur) "OFF" else "ON"}").show()
                })
            } else if (item.kind == "input" && item.key.isNotEmpty()) {
                labels.add("${item.title}: ${item.currentValue}")
                actions.add(Runnable { showEditSettingInput(plugin.id, item.key, item.title, item.currentValue) })
            }
        }
        labels.add(getString(R.string.Delete))
        actions.add(Runnable {
            RustPluginController.deletePlugin(plugin.id)
            plugins = RustPluginController.listAll()
            updateRows(true)
        })

        PopupHelper.show(labels, plugin.name, -1, ctx) { idx ->
            if (idx in actions.indices) {
                actions[idx].run()
            }
        }
    }

    private fun showEditSettingInput(pluginId: String, key: String, title: String, currentValue: String) {
        val act = parentActivity ?: return
        val input = EditText(act).apply {
            setText(currentValue)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val pad = AndroidUtilities.dp(18f)
            setPadding(pad, AndroidUtilities.dp(8f), pad, 0)
            addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        }
        AlertDialog.Builder(act)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(getString(R.string.Save)) { _, _ ->
                RustPluginController.saveSetting(pluginId, key, input.text?.toString() ?: "")
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.Save)).show()
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .show()
    }
}
