package me.s0nd3r.rustgram.botpython

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import me.s0nd3r.rustgram.botstudio.contract.BotAutoFix
import me.s0nd3r.rustgram.botstudio.contract.BotExecutionControl
import me.s0nd3r.rustgram.botstudio.contract.BotExitResult
import me.s0nd3r.rustgram.botstudio.contract.BotLogSink
import me.s0nd3r.rustgram.botstudio.contract.BotPipResult
import me.s0nd3r.rustgram.botstudio.contract.BotRuntimeProvider
import java.io.File

/**
 * Dynamically loaded CPython 3.11 runtime (:feature_bot_python) via DexClassLoader.
 */
class PythonBotRuntimeProviderImpl : BotRuntimeProvider {

    companion object {
        private val initLock = Any()

        @Volatile
        private var initialized = false
    }

    override fun getLanguageId(): String = "python"

    override fun getRuntimeVersion(): String = "Python 3.11 (CPython)"

    @Volatile
    private var lastInitializationError: String? = null

    override fun getInitializationError(): String? = lastInitializationError

    override fun initialize(hostContext: Any, featureApkPath: String, nativeLibDir: File): Boolean {
        val ctx = hostContext as? Context ?: return false
        if (initialized || Python.isStarted()) {
            initialized = true
            return true
        }
        synchronized(initLock) {
            if (initialized || Python.isStarted()) {
                initialized = true
                return true
            }
            return try {
                val wrapped = ModuleApplication(ctx, featureApkPath, nativeLibDir)
                Python.start(AndroidPlatform(wrapped))
                lastInitializationError = null
                initialized = true
                true
            } catch (t: Throwable) {
                lastInitializationError = "${t.javaClass.simpleName}: ${t.message.orEmpty()}"
                android.util.Log.e("RustBotPython", "Failed to start Chaquopy Python 3.11 runtime", t)
                false
            }
        }
    }

    override fun runScript(
        botId: String,
        botSrcDir: File,
        botVenvDir: File,
        botDataDir: File,
        entryFile: String,
        botToken: String,
        env: Map<String, String>,
        logSink: BotLogSink,
        control: BotExecutionControl
    ): BotExitResult {
        return try {
            val py = Python.getInstance()
            val runner = py.getModule("_rustgram_runner")
            val envDict = py.builtins.callAttr("dict")
            for ((k, v) in env) {
                envDict.callAttr("__setitem__", k, v)
            }
            val resList: List<PyObject> = runner.callAttr(
                "run_bot_entry",
                botId,
                botSrcDir.absolutePath,
                botVenvDir.absolutePath,
                botDataDir.absolutePath,
                entryFile,
                botToken,
                envDict,
                logSink,
                control
            ).asList()
            val exitCode = resList[0].toInt()
            val missingPkg = resList[1].toString().ifEmpty { null }
            val errSummary = resList[2].toString().ifEmpty { null }
            val fixTitle = resList[3].toString()
            val fixDesc = resList[4].toString()
            val fixFile = resList[5].toString()
            val fixLine = resList[6].toInt()
            val fixCode = resList[7].toString()
            val fix = if (fixTitle.isNotEmpty() && fixLine > 0) {
                BotAutoFix(fixTitle, fixDesc, fixFile.ifEmpty { null }, fixLine, fixCode)
            } else null
            BotExitResult(exitCode, missingPkg, errSummary, fix)
        } catch (t: Throwable) {
            logSink.onStderr("Python runtime error: ${t.message}")
            BotExitResult(1, null, t.message, null)
        }
    }

    override fun requestStop(botId: String) {
        try {
            if (Python.isStarted()) {
                Python.getInstance().getModule("_rustgram_runner").callAttr("request_stop", botId)
            }
        } catch (_: Throwable) {
        }
    }

    override fun installPackages(
        botVenvDir: File,
        packages: List<String>,
        logSink: BotLogSink
    ): BotPipResult {
        return try {
            val py = Python.getInstance()
            val runner = py.getModule("_rustgram_runner")
            val pyList = py.builtins.callAttr("list")
            for (pkg in packages) {
                pyList.callAttr("append", pkg)
            }
            val res = runner.callAttr(
                "pip_install_packages",
                botVenvDir.absolutePath,
                pyList,
                logSink
            ).asList()
            val ok = res[0].toBoolean()
            val installed = res[1].asList().map { it.toString() }
            val msg = res[2].toString()
            BotPipResult(ok, installed, msg)
        } catch (t: Throwable) {
            val msg = "pip error: ${t.message}"
            logSink.onStderr(msg)
            BotPipResult(false, emptyList(), msg)
        }
    }

    override fun listInstalledPackages(botVenvDir: File): List<String> {
        return try {
            if (!Python.isStarted()) return emptyList()
            val runner = Python.getInstance().getModule("_rustgram_runner")
            runner.callAttr("pip_list_packages", botVenvDir.absolutePath)
                .asList()
                .map { it.toString() }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun runPluginSendHook(
        pluginId: String,
        sourceCode: String,
        settingsJson: String,
        message: String
    ): Array<String>? {
        return try {
            if (!Python.isStarted()) return null
            val runner = Python.getInstance().getModule("_rustgram_plugins")
            val res = runner.callAttr(
                "run_send_hook",
                pluginId,
                sourceCode,
                settingsJson,
                message
            ).asList()
            arrayOf(
                res[0].toString(),
                res[1].toString(),
                res[2].toString()
            )
        } catch (t: Throwable) {
            arrayOf("error", message, "${t.javaClass.simpleName}: ${t.message.orEmpty()}")
        }
    }

    override fun initPluginStorage(pluginsDir: String): Boolean {
        return try {
            if (!Python.isStarted()) return false
            Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("init_storage", pluginsDir)
                .toBoolean()
        } catch (_: Throwable) {
            false
        }
    }

    override fun loadPlugin(pluginId: String, sourceCode: String, settingsJson: String): Array<String>? {
        return try {
            if (!Python.isStarted()) return null
            val res = Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("load_plugin", pluginId, sourceCode, settingsJson)
                .asList()
            arrayOf(res[0].toString(), res[1].toString())
        } catch (t: Throwable) {
            arrayOf("error", "${t.javaClass.simpleName}: ${t.message.orEmpty()}")
        }
    }

    override fun unloadPlugin(pluginId: String): Boolean {
        return try {
            if (!Python.isStarted()) return false
            Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("unload_plugin", pluginId)
                .toBoolean()
        } catch (_: Throwable) {
            false
        }
    }

    override fun dispatchPluginAppEvent(eventName: String): Boolean {
        return try {
            if (!Python.isStarted()) return false
            Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("dispatch_app_event", eventName)
                .toBoolean()
        } catch (_: Throwable) {
            false
        }
    }

    override fun getPluginSettingsSchema(pluginId: String, sourceCode: String, settingsJson: String): String? {
        return try {
            if (!Python.isStarted()) return null
            Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("get_plugin_settings_schema", pluginId, sourceCode, settingsJson)
                .toString()
        } catch (_: Throwable) {
            null
        }
    }

    override fun applyPluginSettingChange(
        pluginId: String,
        sourceCode: String,
        settingsJson: String,
        key: String,
        valueStr: String
    ): Array<String>? {
        return try {
            if (!Python.isStarted()) return null
            val res = Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("apply_plugin_setting_change", pluginId, sourceCode, settingsJson, key, valueStr)
                .asList()
            arrayOf(res[0].toString(), res[1].toString())
        } catch (t: Throwable) {
            arrayOf("error", "${t.javaClass.simpleName}: ${t.message.orEmpty()}")
        }
    }

    override fun invokePluginTextClick(
        pluginId: String,
        sourceCode: String,
        settingsJson: String,
        itemIndex: Int
    ): Array<String>? {
        return try {
            if (!Python.isStarted()) return null
            val res = Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("invoke_plugin_text_click", pluginId, sourceCode, settingsJson, itemIndex)
                .asList()
            arrayOf(res[0].toString(), res[1].toString())
        } catch (t: Throwable) {
            arrayOf("error", "${t.javaClass.simpleName}: ${t.message.orEmpty()}")
        }
    }

    override fun clearPluginSettings(pluginId: String): Boolean {
        return try {
            if (!Python.isStarted()) return false
            Python.getInstance().getModule("_rustgram_plugins")
                .callAttr("clear_plugin_settings", pluginId)
                .toBoolean()
        } catch (_: Throwable) {
            false
        }
    }
}
