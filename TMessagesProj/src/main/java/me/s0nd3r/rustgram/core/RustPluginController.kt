package me.s0nd3r.rustgram.core

import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

object RustPluginController {

    private val initialized = AtomicBoolean(false)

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
            if (firstRun) {
                pluginInstallScript("rustgram_quick_macros.plugin", SAMPLE_PLUGIN_CLEAN_TEXT)
            } else {
                val existing = pluginList().firstOrNull { it.id == "rustgram_quick_macros" }
                if (existing != null && existing.description.contains("Extera", ignoreCase = true)) {
                    pluginInstallScript("rustgram_quick_macros.plugin", SAMPLE_PLUGIN_CLEAN_TEXT)
                }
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

    @JvmStatic
    fun installFromFile(file: File): RustPluginInfo? {
        if (!ensureInitialized() || !file.exists() || !file.canRead()) {
            return null
        }
        return try {
            val code = file.readText(Charsets.UTF_8)
            pluginInstallScript(file.name, code)
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun installFromSource(name: String, code: String): RustPluginInfo? {
        if (!ensureInitialized()) return null
        return try {
            pluginInstallScript(name, code)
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
            pluginRemove(pluginId)
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    @JvmStatic
    fun getSettings(pluginId: String): List<RustPluginSettingItem> {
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
        return try {
            pluginRunSendHooks(message)
        } catch (_: Throwable) {
            null
        }
    }
}
