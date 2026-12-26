package me.s0nd3r.rustgram.core

import me.s0nd3r.rustgram.features.TgWsProxyEngine
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.io.File
import me.s0nd3r.rustgram.plugins.PluginHost
import me.s0nd3r.rustgram.plugins.PluginStore
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean

object RustPluginController {

    private val initialized = AtomicBoolean(false)

    private const val TG_WS_PROXY_PLUGIN_SRC = """__id__ = "tg_ws_proxy_plugin"
__name__ = "tg-ws"
__description__ = "Local SOCKS5 proxy masking Telegram traffic as WebSocket (built-in native engine)."
__author__ = "d1str1butive (port), Flowseal (core)"
__version__ = "1.1.0"
__min_version__ = "11.12.0"

class WsProxyPlugin(BasePlugin):
    def create_settings(self):
        return [
            Header(text="Settings WS Proxy"),
            Switch(key="auto_start", text="Auto start", default=True),
            Input(key="port", text="Local SOCKS5 port", default="1080"),
            Input(key="dc2_ip", text="DC2 WebSocket IP", default="149.154.167.220"),
            Input(key="dc4_ip", text="DC4 WebSocket IP", default="149.154.167.220"),
            Input(key="pool_size", text="WebSocket pool size", default="4"),
            Switch(key="tcp_fallback", text="Direct TCP fallback", default=True),
        ]
"""

    private const val SAMPLE_PLUGIN_CLEAN_TEXT = """__id__ = "rustgram_quick_macros"
__name__ = "Quick Text Macros"
__description__ = "RustGram .plugin macro & kaomoji replacer (.shrug, .lenny, .check)"
__author__ = "RustGram"
__version__ = "1.0.0"
__min_version__ = "11.0.0"

class QuickMacrosPlugin(BasePlugin):
    def create_settings(self):
        return [
            Header(text="Text Replacements"),
            Switch(key="enable_shrug", text="Replace .shrug", default=True, subtext="Converts .shrug to ¯\\_(ツ)_/¯"),
            Switch(key="enable_check", text="Replace .check", default=True, subtext="Converts .check to ✅"),
        ]

    def on_send_message_hook(self, account, params):
        if self.get_setting("enable_shrug", True):
            params.message = params.message.replace(".shrug", "¯\\_(ツ)_/¯")
        if self.get_setting("enable_check", True):
            params.message = params.message.replace(".check", "✅")
        return HookResult(strategy=Strategy.MODIFY, params=params)
"""

    @JvmStatic
    private fun ensureInitialized(): Boolean {
        if (initialized.get()) {
            return true
        }
        if (!RustEventDispatcher.ensureInitialized()) {
            return false
        }
        val ctx = ApplicationLoader.applicationContext ?: return false
        val dbFile = File(ctx.filesDir, "rustgram_plugins.db")
        val firstRun = !dbFile.exists()
        return try {
            pluginEngineInit(dbFile.absolutePath)
            val list = pluginList()
            if (firstRun) {
                pluginInstallScript("rustgram_quick_macros.plugin", SAMPLE_PLUGIN_CLEAN_TEXT)
            } else {
                val existing = list.firstOrNull { it.id == "rustgram_quick_macros" }
                if (existing != null && existing.version != "1.0.0") {
                    pluginInstallScript("rustgram_quick_macros.plugin", SAMPLE_PLUGIN_CLEAN_TEXT)
                }
            }
            val wsExisting = list.firstOrNull { it.id == TgWsProxyEngine.PLUGIN_ID }
            if (wsExisting == null) {
                pluginInstallScript("tg_ws_proxy_plugin.plugin", TG_WS_PROXY_PLUGIN_SRC)
                pluginSetEnabled(TgWsProxyEngine.PLUGIN_ID, false)
            } else if (wsExisting.enabled && TgWsProxyEngine.getConfig().autoStart) {
                TgWsProxyEngine.start()
            }
            initialized.set(true)
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }


    internal fun isBuiltIn(id: String) = id == TgWsProxyEngine.PLUGIN_ID || id == "rustgram_quick_macros"

    internal fun initializeBuiltIns() {
        if (!ensureInitialized()) return
        val ctx = ApplicationLoader.applicationContext ?: return
        // Do not execute Python or keep an active duplicate in the old macro parser on upgrade.
        val legacy = pluginList().filterNot { isBuiltIn(it.id) }
        for (plugin in legacy) {
            if (plugin.enabled) pluginSetEnabled(plugin.id, false)
        }
        for (plugin in legacy) {
            runCatching {
                val id = plugin.id
                if (!PluginStore.validId(id)) return@runCatching
                val file = File(File(ctx.filesDir, "plugins_src"), "$id.plugin")
                val settings = JSONObject()
                for (row in getSettings(id)) {
                    if (row.key.isBlank()) continue
                    val value = row.currentValue
                    when (row.kind) {
                        "switch" -> settings.put(row.key, value.toBoolean())
                        "selector" -> settings.put(row.key, value.toIntOrNull() ?: 0)
                        else -> settings.put(row.key, value)
                    }
                }
                if (PluginHost.migrate(id, file, settings)) {
                    pluginRemove(id)
                    file.delete()
                }
            }
        }
    }

    internal fun builtIns(): List<RustPluginInfo> {
        if (!initialized.get()) return emptyList()
        return runCatching { pluginList().filter { isBuiltIn(it.id) } }.getOrDefault(emptyList())
    }

    internal fun builtInSend(message: String): RustPluginHookOutcome? =
        if (initialized.get()) runCatching { pluginRunSendHooks(message) }.getOrNull() else null

    internal fun builtInSettings(id: String, op: String, index: Int, value: Any?): JSONObject? {
        if (!isBuiltIn(id)) return null
        if (op == "change") {
            val row = getSettings(id).getOrNull(index) ?: return null
            if (row.key.isEmpty() || value == null || !saveSetting(id, row.key, value.toString())) return null
        }
        val rows = JSONArray()
        for (row in getSettings(id)) {
            rows.put(JSONObject().put("type", row.kind).put("key", row.key).put("text", row.title)
                .put("subtext", row.subtext).put("value", row.currentValue)
                .put("items", JSONArray(row.optionsCsv.split(',').filter(String::isNotBlank))))
        }
        return JSONObject().put("rows", rows).put("revision", 0)
    }

    @JvmStatic
    internal fun toggleBuiltIn(pluginId: String, enabled: Boolean): Boolean {
        if (!isBuiltIn(pluginId) || !ensureInitialized()) return false
        return try {
            pluginSetEnabled(pluginId, enabled)
            if (pluginId == TgWsProxyEngine.PLUGIN_ID) {
                TgWsProxyEngine.setEnabled(enabled)
            }
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    @JvmStatic
    fun clearSettings(pluginId: String): Boolean {
        if (pluginId == TgWsProxyEngine.PLUGIN_ID) {
            TgWsProxyEngine.saveSetting("auto_start", "True")
            TgWsProxyEngine.saveSetting("port", "1080")
            TgWsProxyEngine.saveSetting("dc2_ip", TgWsProxyEngine.DEFAULT_DC2_IP)
            TgWsProxyEngine.saveSetting("dc4_ip", TgWsProxyEngine.DEFAULT_DC4_IP)
            TgWsProxyEngine.saveSetting("pool_size", "4")
            TgWsProxyEngine.saveSetting("tcp_fallback", "True")
            return true
        }
        for (item in getSettings(pluginId)) {
            if (item.key.isNotEmpty()) {
                saveSetting(pluginId, item.key, item.defaultValue)
            }
        }
        return true
    }

    @JvmStatic
    fun getSettings(pluginId: String): List<RustPluginSettingItem> {
        if (pluginId == TgWsProxyEngine.PLUGIN_ID) {
            return listOf(
                RustPluginSettingItem("header", "", "Settings WS Proxy", "", "", "", ""),
                RustPluginSettingItem("switch", "auto_start", "Auto start", "Start proxy automatically with RustGram", "True", TgWsProxyEngine.getSettingValue("auto_start"), ""),
                RustPluginSettingItem("input", "port", "Local SOCKS5 port", "1024-65535 (default 1080)", "1080", TgWsProxyEngine.getSettingValue("port"), ""),
                RustPluginSettingItem("input", "dc2_ip", "DC2 WebSocket IP", "Target IP for kws2.web.telegram.org", TgWsProxyEngine.DEFAULT_DC2_IP, TgWsProxyEngine.getSettingValue("dc2_ip"), ""),
                RustPluginSettingItem("input", "dc4_ip", "DC4 WebSocket IP", "Target IP for kws4.web.telegram.org", TgWsProxyEngine.DEFAULT_DC4_IP, TgWsProxyEngine.getSettingValue("dc4_ip"), ""),
                RustPluginSettingItem("input", "pool_size", "WebSocket pool size", "Pre-warmed idle WS sockets per DC (0-12)", "4", TgWsProxyEngine.getSettingValue("pool_size"), ""),
                RustPluginSettingItem("switch", "tcp_fallback", "Direct TCP fallback", "Fall back to TCP if WebSocket fails", "True", TgWsProxyEngine.getSettingValue("tcp_fallback"), ""),
            )
        }
        if (!ensureInitialized()) return emptyList()
        return try {
            pluginGetSettings(pluginId)
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    @JvmStatic
    fun saveSetting(pluginId: String, key: String, value: String): Boolean {
        if (pluginId == TgWsProxyEngine.PLUGIN_ID) {
            TgWsProxyEngine.saveSetting(key, value)
            if (ensureInitialized()) {
                runCatching { pluginSetSetting(pluginId, key, value) }
            }
            return true
        }
        if (!ensureInitialized()) return false
        return try {
            pluginSetSetting(pluginId, key, value)
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

}
