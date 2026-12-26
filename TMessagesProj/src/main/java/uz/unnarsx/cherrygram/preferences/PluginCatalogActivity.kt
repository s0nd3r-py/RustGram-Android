package uz.unnarsx.cherrygram.preferences

import android.view.View
import me.s0nd3r.rustgram.core.RustPluginInstallSheet
import me.s0nd3r.rustgram.plugins.PluginDialogs
import me.s0nd3r.rustgram.plugins.PluginHost
import me.s0nd3r.rustgram.plugins.PluginImport
import org.json.JSONObject
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper

/** Safe HTTPS plugin catalog browser. Every install goes through isolated AST analysis and confirmation. */
class PluginCatalogActivity : BaseCGPreferencesEntry() {
    data class CatalogEntry(
        val id: String,
        val name: String,
        val author: String,
        val version: String,
        val category: String,
        val description: String,
        val url: String
    )

    private var entries: List<CatalogEntry> = emptyList()
    private var loading = false

    override fun getTitle(): CharSequence = getString(R.string.RGPluginCatalog)
    override fun getKey() = "rg_plugin_catalog"

    private fun loadCatalogFromUrl(url: String) {
        if (loading) return
        loading = true
        PluginImport.link(this, url.trim(), 256 * 1024) { bytes ->
            loading = false
            val parsed = parseCatalog(bytes)
            if (parsed == null) {
                PluginDialogs.error(this, R.string.RGPluginLinkError)
                return@link
            }
            entries = parsed
            updateRows(false)
        }
    }

    private fun parseCatalog(bytes: ByteArray): List<CatalogEntry>? = runCatching {
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        val array = root.optJSONArray("plugins") ?: return null
        val out = ArrayList<CatalogEntry>(array.length().coerceAtMost(100))
        for (i in 0 until array.length().coerceAtMost(100)) {
            val obj = array.optJSONObject(i) ?: continue
            val url = obj.optString("url").trim()
            if (!url.startsWith("https://")) continue
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            out.add(
                CatalogEntry(
                    id = id.take(48),
                    name = name.take(80),
                    author = obj.optString("author").trim().take(60),
                    version = obj.optString("version").trim().take(24),
                    category = obj.optString("category").trim().ifEmpty { "General" }.take(32),
                    description = obj.optString("description").trim().take(180),
                    url = url.take(512)
                )
            )
        }
        out
    }.getOrNull()

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asButton(ID_CUSTOM_URL, R.drawable.msg_link, getString(R.string.RGPluginCatalogCustomUrl)))
        items.add(UItem.asButton(ID_FROM_LINK, R.drawable.msg_download, getString(R.string.RGPluginLink)))
        items.add(UItem.asShadow(getString(R.string.RGPluginAccess)))
        if (entries.isEmpty()) {
            items.add(UItem.asHeader(getString(R.string.RGPluginCatalog)))
            items.add(UItem.asShadow(getString(R.string.RGPluginCatalogEmpty)))
            return
        }
        val grouped = entries.withIndex().groupBy { it.value.category }
        for ((category, group) in grouped) {
            items.add(UItem.asHeader(category))
            for ((index, entry) in group) {
                val meta = listOf(entry.version, entry.author, entry.description)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                items.add(SettingsHelper.asTextDetail(ID_ENTRY_BASE + index, R.drawable.msg_settings, entry.name, meta))
            }
            items.add(UItem.asShadow(null))
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            ID_CUSTOM_URL -> PluginDialogs.input(
                this,
                getString(R.string.RGPluginCatalogCustomUrl),
                hint = "https://example.com/plugins.json",
                url = true,
                limit = 512,
                button = R.string.Open
            ) { loadCatalogFromUrl(it) }
            ID_FROM_LINK -> RustPluginInstallSheet.fromLink(this)
            else -> entries.getOrNull(item.id - ID_ENTRY_BASE)?.let { entry ->
                RustPluginInstallSheet.fromLink(this, entry.url)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        PluginHost.async({ PluginHost.list() }) { }
    }

    private companion object {
        const val ID_CUSTOM_URL = 1
        const val ID_FROM_LINK = 2
        const val ID_ENTRY_BASE = 100
    }
}
