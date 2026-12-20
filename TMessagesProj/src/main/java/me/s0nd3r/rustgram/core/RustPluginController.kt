package me.s0nd3r.rustgram.core

import me.s0nd3r.rustgram.features.TgWsProxyEngine
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.io.File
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
    fun ensureInitialized(): Boolean {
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

    @JvmStatic
    fun listAll(): List<RustPluginInfo> {
        if (!ensureInitialized()) return emptyList()
        return try {
            pluginList()
        } catch (t: Throwable) {
            FileLog.e(t)
            emptyList()
        }
    }

    private fun pluginSourceFile(pluginId: String): File? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        val safe = pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(File(ctx.filesDir, "plugins_src"), "$safe.plugin")
    }

    private fun savePluginSource(pluginId: String, code: String) {
        try {
            val file = pluginSourceFile(pluginId) ?: return
            file.parentFile?.mkdirs()
            file.writeText(code, Charsets.UTF_8)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun isPythonRuntimeAvailable(): Boolean {
        val ctx = ApplicationLoader.applicationContext ?: return false
        return runCatching {
            me.s0nd3r.rustgram.botstudio.BotModuleManager.getState(ctx) ==
                me.s0nd3r.rustgram.botstudio.BotModuleManager.STATE_READY
        }.getOrDefault(false)
    }

    @JvmStatic
    fun installFromFile(file: File): RustPluginInfo? {
        if (!ensureInitialized() || !file.exists() || !file.canRead()) {
            return null
        }
        return try {
            val code = file.readText(Charsets.UTF_8)
            val info = pluginInstallScript(file.name, code)
            savePluginSource(info.id, code)
            info
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun installFromSource(name: String, code: String): RustPluginInfo? {
        if (!ensureInitialized()) return null
        return try {
            val info = pluginInstallScript(name, code)
            savePluginSource(info.id, code)
            info
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun togglePlugin(pluginId: String, enabled: Boolean): Boolean {
        if (!ensureInitialized()) return false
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
    fun deletePlugin(pluginId: String): Boolean {
        if (!ensureInitialized()) return false
        return try {
            if (pluginId == TgWsProxyEngine.PLUGIN_ID) {
                TgWsProxyEngine.stop(disableProxy = true)
            }
            getReadyPythonProvider()?.let { py ->
                runCatching { py.unloadPlugin(pluginId) }
                runCatching { py.clearPluginSettings(pluginId) }
            }
            pluginRemove(pluginId)
            pluginSourceFile(pluginId)?.delete()
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    data class DynamicPluginSetting(
        val index: Int,
        val kind: String,
        val key: String,
        val title: String,
        val subtext: String,
        val hint: String,
        val defaultValue: String,
        val currentValue: String,
        val items: List<String>,
        val accent: Boolean,
        val red: Boolean,
        val multiline: Boolean,
        val maxLength: Int,
        val hasClick: Boolean
    )

    private fun getReadyPythonProvider(): me.s0nd3r.rustgram.botstudio.contract.BotRuntimeProvider? {
        return runCatching {
            val ctx = ApplicationLoader.applicationContext ?: return@runCatching null
            if (me.s0nd3r.rustgram.botstudio.BotModuleManager.getState(ctx) !=
                me.s0nd3r.rustgram.botstudio.BotModuleManager.STATE_READY
            ) return@runCatching null
            val provider = me.s0nd3r.rustgram.botstudio.BotModuleManager.getOrLoadProvider(ctx)
            if (provider != null) {
                val srcDir = File(ctx.filesDir, "plugins_src")
                srcDir.mkdirs()
                runCatching { provider.initPluginStorage(srcDir.absolutePath) }
            }
            provider
        }.getOrNull()
    }

    private fun buildSettingsJson(pluginId: String): String {
        val obj = org.json.JSONObject()
        for (item in getSettings(pluginId)) {
            if (item.key.isNotEmpty()) {
                when (item.currentValue.lowercase()) {
                    "true" -> obj.put(item.key, true)
                    "false" -> obj.put(item.key, false)
                    else -> obj.put(item.key, item.currentValue.toIntOrNull() ?: item.currentValue)
                }
            }
        }
        return obj.toString()
    }

    @JvmStatic
    fun getDynamicSettings(pluginId: String): List<DynamicPluginSetting> {
        if (pluginId != TgWsProxyEngine.PLUGIN_ID) {
            val py = getReadyPythonProvider()
            val src = pluginSourceFile(pluginId)?.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            if (py != null && !src.isNullOrEmpty()) {
                val rawJson = runCatching { py.getPluginSettingsSchema(pluginId, src, buildSettingsJson(pluginId)) }.getOrNull()
                if (!rawJson.isNullOrBlank()) {
                    val parsed = runCatching {
                        val arr = org.json.JSONArray(rawJson)
                        buildList {
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                val itemsArr = o.optJSONArray("items")
                                val itemsList = if (itemsArr != null) {
                                    (0 until itemsArr.length()).map { itemsArr.optString(it) }
                                } else emptyList()
                                add(
                                    DynamicPluginSetting(
                                        index = o.optInt("index", i),
                                        kind = o.optString("kind", ""),
                                        key = o.optString("key", ""),
                                        title = o.optString("text", ""),
                                        subtext = o.optString("subtext", ""),
                                        hint = o.optString("hint", ""),
                                        defaultValue = o.optString("default", ""),
                                        currentValue = o.optString("value", o.optString("default", "")),
                                        items = itemsList,
                                        accent = o.optBoolean("accent", false),
                                        red = o.optBoolean("red", false),
                                        multiline = o.optBoolean("multiline", false),
                                        maxLength = o.optInt("max_length", 256),
                                        hasClick = o.optBoolean("has_click", false)
                                    )
                                )
                            }
                        }
                    }.getOrNull()
                    if (!parsed.isNullOrEmpty()) {
                        return parsed
                    }
                }
            }
        }
        return getSettings(pluginId).mapIndexed { idx, s ->
            DynamicPluginSetting(
                index = idx,
                kind = s.kind,
                key = s.key,
                title = s.title,
                subtext = s.subtext,
                hint = s.subtext,
                defaultValue = s.defaultValue,
                currentValue = s.currentValue,
                items = emptyList(),
                accent = false,
                red = false,
                multiline = false,
                maxLength = 256,
                hasClick = false
            )
        }
    }

    @JvmStatic
    fun saveDynamicSetting(pluginId: String, key: String, value: String): Boolean {
        val ok = saveSetting(pluginId, key, value)
        if (pluginId != TgWsProxyEngine.PLUGIN_ID) {
            val py = getReadyPythonProvider()
            val src = pluginSourceFile(pluginId)?.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
            if (py != null && !src.isNullOrEmpty()) {
                runCatching { py.applyPluginSettingChange(pluginId, src, buildSettingsJson(pluginId), key, value) }
            }
        }
        return ok
    }

    @JvmStatic
    fun invokeDynamicTextClick(pluginId: String, itemIndex: Int): String? {
        if (pluginId == TgWsProxyEngine.PLUGIN_ID) return null
        val py = getReadyPythonProvider() ?: return null
        val src = pluginSourceFile(pluginId)?.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() } ?: return null
        val res = runCatching { py.invokePluginTextClick(pluginId, src, buildSettingsJson(pluginId), itemIndex) }.getOrNull()
        return if (res != null && res.size >= 2 && res[0] == "error") res[1] else null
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
        getReadyPythonProvider()?.let { py ->
            runCatching { py.clearPluginSettings(pluginId) }
        }
        for (item in getSettings(pluginId)) {
            if (item.key.isNotEmpty()) {
                saveSetting(pluginId, item.key, item.defaultValue)
            }
        }
        return true
    }

    @JvmStatic
    fun dispatchAppEvent(eventName: String) {
        val py = getReadyPythonProvider() ?: return
        runCatching { py.dispatchPluginAppEvent(eventName) }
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

    @JvmStatic
    fun onSendMessageHook(message: String?): RustPluginHookOutcome? {
        if (message.isNullOrEmpty() || !ensureInitialized()) {
            return null
        }
        var current: String = message
        var modified = false
        var cancelled = false
        val triggered = ArrayList<String>()
        val pyProvider = runCatching {
            val ctx = ApplicationLoader.applicationContext ?: return@runCatching null
            if (me.s0nd3r.rustgram.botstudio.BotModuleManager.getState(ctx) !=
                me.s0nd3r.rustgram.botstudio.BotModuleManager.STATE_READY
            ) return@runCatching null
            me.s0nd3r.rustgram.botstudio.BotModuleManager.getOrLoadProvider(ctx)
        }.getOrNull()

        if (pyProvider != null) {
            val enabledPlugins = listAll().filter { it.enabled && it.id != TgWsProxyEngine.PLUGIN_ID }
            for (plugin in enabledPlugins) {
                val srcFile = pluginSourceFile(plugin.id) ?: continue
                if (!srcFile.isFile) continue
                val src = runCatching { srcFile.readText(Charsets.UTF_8) }.getOrNull() ?: continue
                val settingsObj = org.json.JSONObject()
                for (item in getSettings(plugin.id)) {
                    if (item.key.isNotEmpty()) {
                        when (item.currentValue.lowercase()) {
                            "true" -> settingsObj.put(item.key, true)
                            "false" -> settingsObj.put(item.key, false)
                            else -> settingsObj.put(item.key, item.currentValue.toIntOrNull() ?: item.currentValue)
                        }
                    }
                }
                val res = runCatching {
                    pyProvider.runPluginSendHook(plugin.id, src, settingsObj.toString(), current)
                }.getOrNull() ?: continue
                if (res.size >= 2) {
                    when (res[0]) {
                        "cancelled" -> {
                            cancelled = true
                            triggered.add(plugin.id)
                            break
                        }
                        "modified" -> {
                            val next = res[1] ?: continue
                            if (next != current) {
                                current = next
                                modified = true
                                triggered.add(plugin.id)
                            }
                        }
                    }
                }
            }
            if (cancelled || modified) {
                return RustPluginHookOutcome(cancelled, modified, current, triggered)
            }
        }
        return try {
            pluginRunSendHooks(current)
        } catch (_: Throwable) {
            null
        }
    }
}
