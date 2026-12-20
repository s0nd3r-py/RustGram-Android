package uz.unnarsx.cherrygram.preferences

import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginInfo
import me.s0nd3r.rustgram.features.TgWsProxyEngine
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

class RustPluginSettingsActivity(
    private var plugin: RustPluginInfo
) : BaseCGPreferencesEntry() {

    private var dynamicItems: List<RustPluginController.DynamicPluginSetting> = emptyList()
    private var loading = false

    private val enableRow = 1
    private val restartWsRow = 2
    private val deleteRow = 3
    private val dynamicBaseId = 1000

    private val MENU_RESET = 1

    override fun getTitle(): CharSequence = plugin.name

    override fun getKey(): String = "rg_plugin_${plugin.id}"

    override fun onFragmentCreate(): Boolean {
        reloadSettingsAsync()
        return super.onFragmentCreate()
    }

    override fun createView(context: Context): View {
        val view = super.createView(context)
        val menu = simpleActionBar.createMenu()
        menu.addItem(MENU_RESET, R.drawable.msg_reset_solar).apply {
            contentDescription = getString(R.string.Reset)
        }
        simpleActionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) {
                    finishFragment()
                } else if (id == MENU_RESET) {
                    confirmResetSettings()
                }
            }
        })
        return view
    }

    private fun reloadSettingsAsync() {
        loading = true
        Utilities.globalQueue.postRunnable {
            val loaded = RustPluginController.getDynamicSettings(plugin.id)
            val refreshed = RustPluginController.listAll().firstOrNull { it.id == plugin.id }
            AndroidUtilities.runOnUIThread {
                loading = false
                if (refreshed != null) {
                    plugin = refreshed
                }
                dynamicItems = loaded
                updateRows(true)
            }
        }
    }

    private fun isWsPlugin(): Boolean = plugin.id == TgWsProxyEngine.PLUGIN_ID

    private fun statusLabel(): String {
        if (isWsPlugin()) {
            return when {
                TgWsProxyEngine.isRunning() -> "Активен · 127.0.0.1:${TgWsProxyEngine.getActivePort()}"
                plugin.enabled -> "Включён (ожидание)"
                else -> "Выключен"
            }
        }
        return if (plugin.enabled) "Включён" else "Выключен"
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val infoSummary = buildString {
            if (plugin.description.isNotBlank()) {
                append(plugin.description.trim())
                append('\n')
            }
            append("v${plugin.version} · Автор: ${plugin.author} · ${statusLabel()}")
        }
        items.add(
            UItem.asRippleCheck(enableRow, "Включить плагин")
                .setChecked(plugin.enabled)
        )
        items.add(UItem.asShadow(infoSummary))

        if (loading && dynamicItems.isEmpty()) {
            items.add(UItem.asShadow("Загрузка настроек плагина…"))
        } else {
            for ((idx, s) in dynamicItems.withIndex()) {
                val id = dynamicBaseId + idx
                when (s.kind) {
                    "header" -> if (s.title.isNotBlank()) {
                        items.add(UItem.asHeader(s.title))
                    }
                    "divider" -> {
                        items.add(UItem.asShadow(s.title.ifBlank { null }))
                    }
                    "switch" -> if (s.key.isNotEmpty()) {
                        val checked = s.currentValue.equals("true", ignoreCase = true) || s.currentValue == "1"
                        val u = if (s.subtext.isNotBlank()) {
                            SettingsHelper.asSwitchCG(id, s.title, s.subtext)
                        } else {
                            SettingsHelper.asSwitchCG(id, s.title)
                        }.setChecked(checked)
                        items.add(u)
                    }
                    "input", "edit_text" -> if (s.key.isNotEmpty()) {
                        val label = s.title.ifBlank { s.hint.ifBlank { s.key } }
                        items.add(UItem.asButton(id, label, s.currentValue))
                    }
                    "selector" -> if (s.key.isNotEmpty() && s.items.isNotEmpty()) {
                        val selectedIdx = (s.currentValue.toIntOrNull() ?: s.defaultValue.toIntOrNull() ?: 0)
                            .coerceIn(s.items.indices)
                        items.add(UItem.asButton(id, s.title, s.items[selectedIdx]))
                    }
                    "text" -> {
                        val u = UItem.asButton(id, s.title)
                        u.accent = s.accent
                        u.red = s.red
                        if (s.subtext.isNotBlank()) {
                            u.subtext = s.subtext
                        }
                        items.add(u)
                    }
                }
            }
            if (dynamicItems.isNotEmpty()) {
                items.add(UItem.asShadow(null))
            }
        }

        if (isWsPlugin()) {
            items.add(UItem.asButton(restartWsRow, R.drawable.msg_retry_solar, "Перезапустить прокси").accent())
        } else {
            items.add(UItem.asButton(deleteRow, R.drawable.msg_delete, getString(R.string.Delete)).red())
        }
        items.add(UItem.asShadow(null))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            enableRow -> {
                val next = !plugin.enabled
                RustPluginController.togglePlugin(plugin.id, next)
                plugin = plugin.copy(enabled = next)
                SettingsHelper.updateCheckState(view, next)
                updateRows(true)
            }
            restartWsRow -> {
                TgWsProxyEngine.stop(disableProxy = false)
                TgWsProxyEngine.start()
                BulletinFactory.of(this).createSuccessBulletin("tg-ws перезапущен").show()
                updateRows(true)
            }
            deleteRow -> confirmDeletePlugin()
            in dynamicBaseId until (dynamicBaseId + dynamicItems.size) -> {
                val idx = item.id - dynamicBaseId
                val s = dynamicItems[idx]
                when (s.kind) {
                    "switch" -> if (s.key.isNotEmpty()) {
                        val next = !(s.currentValue.equals("true", ignoreCase = true) || s.currentValue == "1")
                        val valStr = if (next) "True" else "False"
                        SettingsHelper.updateCheckState(view, next)
                        updateLocalSettingValue(idx, valStr)
                        Utilities.globalQueue.postRunnable {
                            RustPluginController.saveDynamicSetting(plugin.id, s.key, valStr)
                        }
                    }
                    "input", "edit_text" -> if (s.key.isNotEmpty()) {
                        showEditDialog(idx, s)
                    }
                    "selector" -> if (s.key.isNotEmpty() && s.items.isNotEmpty()) {
                        showSelectorDialog(idx, s)
                    }
                    "text" -> if (s.hasClick) {
                        Utilities.globalQueue.postRunnable {
                            val err = RustPluginController.invokeDynamicTextClick(plugin.id, s.index)
                            if (!err.isNullOrBlank()) {
                                AndroidUtilities.runOnUIThread {
                                    BulletinFactory.of(this).createErrorBulletin(err).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun updateLocalSettingValue(listIdx: Int, newValue: String) {
        dynamicItems = dynamicItems.mapIndexed { i, it ->
            if (i == listIdx) it.copy(currentValue = newValue) else it
        }
    }

    private fun showEditDialog(listIdx: Int, setting: RustPluginController.DynamicPluginSetting) {
        val act = parentActivity ?: return
        val rp = resourceProvider
        val input = EditTextBoldCursor(act).apply {
            setText(setting.currentValue)
            hint = setting.hint.ifBlank { setting.defaultValue }
            setSingleLine(!setting.multiline)
            if (setting.multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                maxLines = 8
            }
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            setHintTextColor(Theme.getColor(Theme.key_dialogTextGray2, rp))
            setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, rp))
            background = Theme.createEditTextDrawable(act, true)
        }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f)
            setPadding(pad, dp(8f), pad, 0)
            if (setting.subtext.isNotBlank()) {
                val hintTv = TextView(act).apply {
                    text = setting.subtext
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
                    setTextColor(Theme.getColor(Theme.key_dialogTextGray2, rp))
                    setPadding(0, 0, 0, dp(8f))
                }
                addView(hintTv)
            }
            addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        }
        AlertDialog.Builder(act, rp)
            .setTitle(setting.title.ifBlank { setting.hint.ifBlank { setting.key } })
            .setView(box)
            .setPositiveButton(getString(R.string.Save)) { _, _ ->
                val newVal = input.text?.toString()?.trim().orEmpty()
                updateLocalSettingValue(listIdx, newVal)
                updateRows(true)
                Utilities.globalQueue.postRunnable {
                    RustPluginController.saveDynamicSetting(plugin.id, setting.key, newVal)
                }
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .show()
    }

    private fun showSelectorDialog(listIdx: Int, setting: RustPluginController.DynamicPluginSetting) {
        val act = parentActivity ?: return
        val itemsArr = setting.items.toTypedArray()
        AlertDialog.Builder(act, resourceProvider)
            .setTitle(setting.title)
            .setItems(itemsArr) { _, which ->
                val newVal = which.toString()
                updateLocalSettingValue(listIdx, newVal)
                updateRows(true)
                Utilities.globalQueue.postRunnable {
                    RustPluginController.saveDynamicSetting(plugin.id, setting.key, newVal)
                }
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .show()
    }

    private fun confirmResetSettings() {
        val act = parentActivity ?: return
        val dialog = AlertDialog.Builder(act, resourceProvider)
            .setTitle("Сброс настроек")
            .setMessage("Сбросить все настройки плагина «${plugin.name}» к значениям по умолчанию?")
            .setPositiveButton(getString(R.string.Reset)) { _, _ ->
                Utilities.globalQueue.postRunnable {
                    RustPluginController.clearSettings(plugin.id)
                    AndroidUtilities.runOnUIThread {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Настройки сброшены").show()
                        reloadSettingsAsync()
                    }
                }
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        dialog.show()
        (dialog.getButton(DialogInterface.BUTTON_POSITIVE) as? TextView)
            ?.setTextColor(Theme.getColor(Theme.key_text_RedBold))
    }

    private fun confirmDeletePlugin() {
        val act = parentActivity ?: return
        val dialog = AlertDialog.Builder(act, resourceProvider)
            .setTitle("Удаление плагина")
            .setMessage("Удалить плагин «${plugin.name}» и все его настройки?")
            .setPositiveButton(getString(R.string.Delete)) { _, _ ->
                RustPluginController.deletePlugin(plugin.id)
                finishFragment()
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        dialog.show()
        (dialog.getButton(DialogInterface.BUTTON_POSITIVE) as? TextView)
            ?.setTextColor(Theme.getColor(Theme.key_text_RedBold))
    }
}
