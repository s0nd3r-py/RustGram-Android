package uz.unnarsx.cherrygram.preferences

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginInfo
import me.s0nd3r.rustgram.core.RustPluginInstallSheet
import me.s0nd3r.rustgram.features.TgWsProxyEngine
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.TextCheckCell
import org.telegram.ui.Cells.TextSettingsCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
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

    private fun isNativeRustPlugin(p: RustPluginInfo): Boolean {
        return p.id == TgWsProxyEngine.PLUGIN_ID || p.id.startsWith("rustgram.") || p.id.startsWith("rustgram_")
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.RG_Plugins_Actions)))
        items.add(UItem.asButton(importPluginFileRow, R.drawable.msg_addfolder, getString(R.string.RG_Plugins_ImportFile)))
        items.add(UItem.asButton(pastePluginSourceRow, R.drawable.msg_edit, getString(R.string.RG_Plugins_PasteCode)))
        val runtimeHint = if (RustPluginController.isPythonRuntimeAvailable()) {
            "CPython 3.11 активен — полная поддержка Python-скриптов, AppEvent и JVM-моста."
        } else {
            "Для выполнения Python-скриптов установите Python 3.11 модуль в Bot Studio. Нативные Rust-плагины работают сразу."
        }
        items.add(UItem.asShadow(runtimeHint))

        val rustPlugins = plugins.mapIndexedNotNull { idx, p -> if (isNativeRustPlugin(p)) idx to p else null }
        val pythonPlugins = plugins.mapIndexedNotNull { idx, p -> if (!isNativeRustPlugin(p)) idx to p else null }

        items.add(UItem.asHeader("RustGram · Нативные (Rust / CPython + PyO3) (${rustPlugins.size})"))
        if (rustPlugins.isEmpty()) {
            items.add(UItem.asShadow("Нативные плагины не установлены."))
        } else {
            for ((idx, p) in rustPlugins) {
                items.add(buildPluginItem(idx, p))
            }
            items.add(UItem.asShadow("Встроенные и нативные модули RustGram с изоляцией ошибок."))
        }

        items.add(UItem.asHeader("Python-плагины · Совместимость (.plugin) (${pythonPlugins.size})"))
        if (pythonPlugins.isEmpty()) {
            items.add(UItem.asShadow("Нажмите на файл .plugin или .py в чате либо импортируйте выше."))
        } else {
            for ((idx, p) in pythonPlugins) {
                items.add(buildPluginItem(idx, p))
            }
            items.add(UItem.asShadow("Нажмите на плагин, чтобы посмотреть автора, описание, включить/выключить или открыть настройки."))
        }
    }

    private fun buildPluginItem(index: Int, p: RustPluginInfo): UItem {
        val status = pluginStatusLabel(p)
        val subtitle = buildString {
            if (p.description.isNotBlank()) {
                append(p.description.trim())
                append('\n')
            }
            append("v${p.version} · ${p.author}")
            if (status.isNotEmpty()) {
                append(" · ")
                append(status)
            }
        }
        val icon = when {
            p.id == TgWsProxyEngine.PLUGIN_ID -> R.drawable.shield_network_solar
            isNativeRustPlugin(p) -> R.drawable.settings_filled_solar
            else -> R.drawable.msg_settings
        }
        return SettingsHelper.asTextDetail(100 + index, icon, p.name, subtitle)
    }

    private fun pluginStatusLabel(p: RustPluginInfo): String {
        if (p.id == TgWsProxyEngine.PLUGIN_ID) {
            return when {
                TgWsProxyEngine.isRunning() -> "Активен · 127.0.0.1:${TgWsProxyEngine.getActivePort()}"
                p.enabled -> "Включён (ожидание)"
                else -> "Выключен"
            }
        }
        return if (p.enabled) "Включён" else "Выключен"
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == importPluginFileRow -> {
                val act = parentActivity ?: return
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                act.startActivityForResult(intent, REQ_PICK_PLUGIN)
            }
            item.id == pastePluginSourceRow -> showPastePluginDialog()
            item.id in 100 until (100 + plugins.size) -> {
                presentFragment(RustPluginSettingsActivity(plugins[item.id - 100]))
            }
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
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null || bytes.isEmpty()) {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Plugins_InstallError)).show()
                return
            }
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "imported.plugin"
            val preview = RustPluginInstallSheet.parsePreview(name, bytes)
            RustPluginInstallSheet.showPreview(this, preview, null) {
                plugins = RustPluginController.listAll()
                updateRows(true)
            }
        } catch (_: Throwable) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Plugins_InstallError)).show()
        }
    }

    private fun showPastePluginDialog() {
        val act = parentActivity ?: return
        val rp = resourceProvider
        val input = EditTextBoldCursor(act).apply {
            hint = "__id__ = \"custom_plugin\"\n__name__ = \"Custom\"\n..."
            minLines = 6
            maxLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            setHintTextColor(Theme.getColor(Theme.key_dialogTextGray2, rp))
            setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f)
            setPadding(pad, dp(8f), pad, 0)
            addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        }
        AlertDialog.Builder(act, rp)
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

}
