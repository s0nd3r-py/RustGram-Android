package uz.unnarsx.cherrygram.preferences

import android.view.View
import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginInfo
import me.s0nd3r.rustgram.plugins.PluginDialogs
import me.s0nd3r.rustgram.plugins.PluginHost
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

/** Plugin code never constructs a View or receives a reference to the host Activity. */
class RustPluginSettingsActivity @JvmOverloads constructor(
    private var plugin: RustPluginInfo,
    private val path: List<Int> = emptyList(),
    private val pageTitle: String = plugin.name
) : BaseCGPreferencesEntry() {
    private val builtIn = RustPluginController.isBuiltIn(plugin.id)
    private var page = JSONObject()
    private var serial = 0L
    private var busy = false
    private var active = false
    private var pending = false
    private val listener = Runnable { if (busy) pending = true else refresh() }

    override fun getTitle(): CharSequence = pageTitle.take(80)
    override fun getKey() = "rg_plugin_${plugin.id}_${path.joinToString("_")}"

    override fun onResume() {
        super.onResume()
        active = true
        PluginHost.listen(listener, true)
        refresh()
    }

    private fun detachPage() {
        PluginHost.listen(listener, false)
        active = false
        busy = false
        pending = false
        serial++
    }

    override fun onPause() {
        detachPage()
        super.onPause()
    }

    override fun onFragmentDestroy() {
        detachPage()
        super.onFragmentDestroy()
    }

    private fun refresh(op: String = "settings", index: Int = -1, value: Any? = null, long: Boolean = false) {
        if (busy || !active) return
        val id = plugin.id
        val revision = page.optInt("revision")
        val ticket = ++serial
        busy = true
        PluginHost.async({
            val info = PluginHost.list().firstOrNull { it.id == id }
            val rows = if (info != null && (builtIn || info.enabled)) {
                PluginHost.settings(id, path, op, revision, index, value, long)
            } else null
            Pair(info, rows)
        }) { result ->
            if (ticket != serial || !active || isFinished) return@async
            busy = false
            if (result == null) {
                PluginDialogs.error(this)
            } else {
                val info = result.first
                if (info == null || path.isNotEmpty() && result.second == null) {
                    finishFragment()
                    return@async
                }
                plugin = info
                page = result.second ?: JSONObject()
                updateRows(false)
            }
            if (pending) {
                pending = false
                refresh()
            }
        }
    }

    private fun manage(remove: Boolean = false, operation: () -> Boolean) {
        if (busy || !active) return
        val ticket = ++serial
        busy = true
        PluginHost.async(operation) { ok ->
            if (ticket != serial || !active || isFinished) return@async
            busy = false
            pending = false
            if (ok != true && !PluginHost.failed(plugin.id)) PluginDialogs.error(this)
            if (remove && ok == true) finishFragment() else refresh()
        }
    }

    private fun JSONObject.label(key: String = "text") = if (isNull(key)) "" else optString(key).take(256)
    private fun JSONObject.checked() = optBoolean("value") || optString("value") == "1"
    private fun JSONObject.options(): Array<CharSequence> {
        val entries = optJSONArray("items") ?: return emptyArray()
        return Array(entries.length().coerceAtMost(256)) { entries.optString(it).take(180) }
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        if (path.isEmpty()) {
            items.add(SettingsHelper.asSwitchCG(1, getString(R.string.RGPluginEnable)).setChecked(plugin.enabled))
            val note = if (PluginHost.failed(plugin.id)) getString(R.string.RGPluginFailed) else plugin.description.take(320)
            items.add(UItem.asShadow(note.ifBlank { null }))
        }
        val rows = page.optJSONArray("rows") ?: JSONArray()
        for (i in 0 until rows.length().coerceAtMost(128)) {
            val row = rows.optJSONObject(i) ?: continue
            val id = FIRST + i
            val title = row.label().ifBlank { row.label("hint").ifBlank { row.label("key") } }
            val detail = row.label("subtext")
            val item = when (row.label("type")) {
                "header" -> UItem.asHeader(id, title)
                "divider" -> UItem.asShadow(id, title.ifBlank { null })
                "switch" -> SettingsHelper.asSwitchCG(id, title, detail.ifBlank { null }).setChecked(row.checked())
                "selector" -> UItem.asButton(id, title, row.options().getOrNull(row.optInt("value")) ?: "")
                "input", "edit_text" -> UItem.asButton(id, title, row.label("value").lineSequence().first().take(60))
                "text" -> if (detail.isBlank()) UItem.asButton(id, title) else SettingsHelper.asTextDetail(id, 0, title, detail)
                else -> continue
            }
            if (row.optBoolean("red")) item.red() else if (row.optBoolean("accent")) item.accent()
            items.add(item)
        }
        if (path.isEmpty()) {
            if (rows.length() > 0) items.add(UItem.asShadow(null))
            if (!builtIn) {
                items.add(UItem.asHeader(getString(R.string.RGPluginDiagnostics)))
                items.add(UItem.asButton(4, getString(R.string.RGPluginAnalysis)))
                val diag = PluginHost.lastDiagnostic(plugin.id).ifBlank { getString(R.string.RGPluginNoDiagnostics) }
                items.add(UItem.asShadow(diag))
            }
            items.add(UItem.asButton(2, getString(R.string.Reset)))
            if (!builtIn) items.add(UItem.asButton(3, getString(R.string.Delete)).red())
            items.add(UItem.asShadow(null))
        }
    }

    private fun confirm(remove: Boolean) {
        val context = parentActivity ?: return
        val question = if (remove) R.string.RGPluginDelete else R.string.RGPluginReset
        val id = plugin.id
        showDialog(AlertDialog.Builder(context, resourceProvider)
            .setTitle(pageTitle.take(80))
            .setMessage(formatString(question, plugin.name.take(80)))
            .setNegativeButton(getString(R.string.Cancel), null)
            .setPositiveButton(getString(if (remove) R.string.Delete else R.string.Reset)) { _, _ ->
                manage(remove) { if (remove) PluginHost.remove(id) else PluginHost.reset(id) }
            }.create())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (busy || !active) return
        if (path.isEmpty()) when (item.id) {
            1 -> {
                val info = plugin
                if (!info.enabled && !builtIn) {
                    val context = parentActivity ?: return
                    val meta = PluginHost.metadata(info.id) ?: JSONObject().put("id", info.id)
                    val risk = meta.optString("risk", "low")
                    val risky = risk == "high" || risk == "incompatible"
                    val summary = me.s0nd3r.rustgram.core.RustPluginInstallSheet.formatMetadataSummary(meta)
                    val dialog = AlertDialog.Builder(context, resourceProvider)
                        .setTitle(getString(R.string.RGPluginEnable))
                        .setMessage(formatString(R.string.RGPluginEnableConfirm, info.name.take(80), summary))
                        .setNegativeButton(getString(R.string.Cancel), null)
                        .setPositiveButton(getString(if (risky) R.string.RGPluginEnableAnyway else R.string.RGPluginEnable)) { _, _ ->
                            manage { PluginHost.toggle(info.id, true) }
                        }.create()
                    showDialog(dialog)
                    if (risky) {
                        (dialog.getButton(AlertDialog.BUTTON_POSITIVE) as? android.widget.TextView)
                            ?.setTextColor(org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_text_RedBold, resourceProvider))
                    }
                } else {
                    manage { PluginHost.toggle(info.id, !info.enabled) }
                }
                return
            }
            4 -> {
                val context = parentActivity ?: return
                val meta = PluginHost.metadata(plugin.id) ?: JSONObject().put("id", plugin.id)
                val summary = me.s0nd3r.rustgram.core.RustPluginInstallSheet.formatMetadataSummary(meta)
                showDialog(AlertDialog.Builder(context, resourceProvider)
                    .setTitle(getString(R.string.RGPluginAnalysis))
                    .setMessage(summary)
                    .setPositiveButton(getString(R.string.OK), null).create())
                return
            }
            2, 3 -> { confirm(item.id == 3); return }
        }
        val index = item.id - FIRST
        val row = page.optJSONArray("rows")?.optJSONObject(index) ?: return
        val label = row.label().ifBlank { row.label("hint").ifBlank { row.label("key") } }
        val ticket = serial
        fun change(value: Any) { if (serial == ticket) refresh("change", index, value) }
        when (row.label("type")) {
            "switch" -> change(!row.checked())
            "selector" -> {
                val options = row.options()
                if (options.isEmpty()) return
                val context = parentActivity ?: return
                showDialog(AlertDialog.Builder(context, resourceProvider).setTitle(label)
                    .setItems(options) { _, which -> if (which in options.indices) change(which) }
                    .setNegativeButton(getString(R.string.Cancel), null).create())
            }
            "input", "edit_text" -> {
                val limit = row.optInt("max_length").takeIf { it > 0 }?.coerceAtMost(4096) ?: 4096
                PluginDialogs.input(this, label, row.optString("value"), row.label("hint"), limit,
                    row.optBoolean("multiline")) { change(it) }
            }
            "text" -> when {
                row.optBoolean("create_sub_fragment") && path.size < 8 ->
                    presentFragment(RustPluginSettingsActivity(plugin, path + index, label))
                row.optBoolean("on_click") -> refresh("click", index)
            }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (busy || !active) return false
        val index = item.id - FIRST
        val row = page.optJSONArray("rows")?.optJSONObject(index) ?: return false
        if (!row.optBoolean("on_long_click")) return false
        refresh("click", index, long = true)
        return true
    }

    private companion object { const val FIRST = 100 }
}
