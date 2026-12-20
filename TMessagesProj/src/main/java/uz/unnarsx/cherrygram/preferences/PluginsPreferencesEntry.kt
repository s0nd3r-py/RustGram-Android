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
                showPluginSheet(plugins[item.id - 100])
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

    private fun showPluginSheet(plugin: RustPluginInfo) {
        val act = parentActivity ?: return
        val rp = resourceProvider
        val sheet = BottomSheet(act, false, rp)
        sheet.fixNavigationBar()

        val bg = Theme.getColor(Theme.key_dialogBackground, rp)
        val textColor = Theme.getColor(Theme.key_dialogTextBlack, rp)
        val subColor = Theme.getColor(Theme.key_dialogTextGray2, rp)
        val accent = Theme.getColor(Theme.key_featuredStickers_addButton, rp)
        val isWs = plugin.id == TgWsProxyEngine.PLUGIN_ID

        val container = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16f), 0, dp(12f))
        }

        val header = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), 0, dp(20f), dp(12f))
        }
        val titleTv = TextView(act).apply {
            text = "${plugin.name}  v${plugin.version}"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19f)
            typeface = AndroidUtilities.bold()
            setTextColor(textColor)
        }
        header.addView(titleTv)
        if (plugin.author.isNotBlank() || plugin.description.isNotBlank()) {
            val descTv = TextView(act).apply {
                text = listOf(plugin.description.trim(), plugin.author.trim()).filter { it.isNotEmpty() }.joinToString("\n")
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
                setTextColor(subColor)
                setPadding(0, dp(4f), 0, 0)
            }
            header.addView(descTv)
        }

        val statusPill = TextView(act).apply {
            text = pluginStatusLabel(plugin)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
            typeface = AndroidUtilities.bold()
            val active = if (isWs) TgWsProxyEngine.isRunning() else plugin.enabled
            val pillColor = if (active) Color(0xFF22C55E) else subColor
            setTextColor(pillColor)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(ColorUtils.setAlphaComponent(pillColor, 32))
            }
        }
        header.addView(statusPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.START, 0, 8, 0, 0))
        container.addView(header)

        var currentEnabled = plugin.enabled
        val masterSwitch = TextCheckCell(act, rp).apply {
            setTextAndCheck("Включить плагин", currentEnabled, true)
            setOnClickListener {
                currentEnabled = !currentEnabled
                RustPluginController.togglePlugin(plugin.id, currentEnabled)
                setChecked(currentEnabled)
                plugins = RustPluginController.listAll()
                val refreshed = plugins.firstOrNull { it.id == plugin.id } ?: plugin.copy(enabled = currentEnabled)
                statusPill.text = pluginStatusLabel(refreshed)
                val active = if (isWs) TgWsProxyEngine.isRunning() else currentEnabled
                val pillColor = if (active) 0xFF22C55E.toInt() else subColor
                statusPill.setTextColor(pillColor)
                (statusPill.background as? GradientDrawable)?.setColor(ColorUtils.setAlphaComponent(pillColor, 32))
                updateRows(true)
            }
        }
        container.addView(masterSwitch, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val settings = RustPluginController.getSettings(plugin.id)
        for (setting in settings) {
            when (setting.kind) {
                "header" -> {
                    val h = TextView(act).apply {
                        text = setting.title
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                        typeface = AndroidUtilities.bold()
                        setTextColor(accent)
                        setPadding(dp(20f), dp(14f), dp(20f), dp(4f))
                    }
                    container.addView(h)
                }
                "switch" -> if (setting.key.isNotEmpty()) {
                    var checked = setting.currentValue.equals("true", ignoreCase = true) || setting.currentValue == "1"
                    val row = TextCheckCell(act, rp).apply {
                        if (setting.subtext.isNotBlank()) {
                            setTextAndValueAndCheck(setting.title, setting.subtext, checked, true, true)
                        } else {
                            setTextAndCheck(setting.title, checked, true)
                        }
                        setOnClickListener {
                            checked = !checked
                            RustPluginController.saveSetting(plugin.id, setting.key, if (checked) "True" else "False")
                            setChecked(checked)
                            updateRows(false)
                        }
                    }
                    container.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
                }
                "input" -> if (setting.key.isNotEmpty()) {
                    var value = setting.currentValue
                    val row = TextSettingsCell(act, rp).apply {
                        setTextAndValue(setting.title, value, true)
                        setOnClickListener {
                            showEditSettingInput(plugin.id, setting.key, setting.title, setting.subtext, value) { newVal ->
                                value = newVal
                                setTextAndValue(setting.title, value, true)
                                updateRows(false)
                            }
                        }
                    }
                    container.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
                }
            }
        }

        if (isWs) {
            val restartBtn = TextView(act).apply {
                text = "Перезапустить прокси"
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
                typeface = AndroidUtilities.bold()
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = Theme.createSimpleSelectorRoundRectDrawable(dp(12f), accent, ColorUtils.blendARGB(accent, Color.BLACK, 0.14f))
                setOnClickListener {
                    TgWsProxyEngine.stop(disableProxy = false)
                    TgWsProxyEngine.start()
                    BulletinFactory.of(this@PluginsPreferencesEntry).createSuccessBulletin("tg-ws перезапущен").show()
                    sheet.dismiss()
                    updateRows(true)
                }
            }
            container.addView(restartBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46, 20f, 14f, 20f, 6f))
        } else {
            val deleteBtn = TextView(act).apply {
                text = getString(R.string.Delete)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
                typeface = AndroidUtilities.bold()
                gravity = Gravity.CENTER
                val danger = Theme.getColor(Theme.key_text_RedRegular, rp)
                setTextColor(danger)
                background = Theme.createSimpleSelectorRoundRectDrawable(
                    dp(12f),
                    ColorUtils.setAlphaComponent(danger, 22),
                    ColorUtils.setAlphaComponent(danger, 44)
                )
                setOnClickListener {
                    sheet.dismiss()
                    RustPluginController.deletePlugin(plugin.id)
                    plugins = RustPluginController.listAll()
                    updateRows(true)
                }
            }
            container.addView(deleteBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 20f, 14f, 20f, 6f))
        }

        val scroll = ScrollView(act).apply {
            addView(container, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))
        }
        sheet.setCustomView(scroll)
        sheet.setBackgroundColor(bg)
        sheet.show()
    }

    private fun Color(argb: Long): Int = argb.toInt()

    private fun showEditSettingInput(
        pluginId: String,
        key: String,
        title: String,
        subtext: String,
        currentValue: String,
        onSaved: (String) -> Unit
    ) {
        val act = parentActivity ?: return
        val rp = resourceProvider
        val input = EditTextBoldCursor(act).apply {
            setText(currentValue)
            setSingleLine(true)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            background = Theme.createEditTextDrawable(act, true)
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f)
            setPadding(pad, dp(8f), pad, 0)
            if (subtext.isNotBlank()) {
                val hintTv = TextView(act).apply {
                    text = subtext
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
                    setTextColor(Theme.getColor(Theme.key_dialogTextGray2, rp))
                    setPadding(0, 0, 0, dp(8f))
                }
                addView(hintTv)
            }
            addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46))
        }
        AlertDialog.Builder(act, rp)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(getString(R.string.Save)) { _, _ ->
                val newVal = input.text?.toString()?.trim() ?: ""
                RustPluginController.saveSetting(pluginId, key, newVal)
                onSaved(newVal)
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.Save)).show()
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .show()
    }
}
