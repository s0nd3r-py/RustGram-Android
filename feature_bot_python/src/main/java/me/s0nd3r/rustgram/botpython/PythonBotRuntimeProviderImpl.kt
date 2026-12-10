package me.s0nd3r.rustgram.botpython

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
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
                val wrapped = buildModuleContext(ctx, featureApkPath, nativeLibDir)
                Python.start(AndroidPlatform(wrapped))
                initialized = true
                true
            } catch (t: Throwable) {
                android.util.Log.e("RustBotPython", "Failed to start Chaquopy Python 3.11 runtime", t)
                false
            }
        }
    }

    private fun buildModuleContext(hostContext: Context, featureApkPath: String, nativeLibDir: File): Context {
        val appCtx = hostContext.applicationContext ?: hostContext
        var modAssets: AssetManager? = null
        try {
            val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
            val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
            val appApk = appCtx.applicationInfo?.sourceDir
            if (!appApk.isNullOrEmpty()) {
                addAssetPath.invoke(am, appApk)
            }
            if (featureApkPath.isNotEmpty()) {
                addAssetPath.invoke(am, featureApkPath)
            }
            modAssets = am
        } catch (_: Throwable) {
        }
        val wrappedInfo = ApplicationInfo(appCtx.applicationInfo).apply {
            if (nativeLibDir.exists()) {
                nativeLibraryDir = nativeLibDir.absolutePath
            }
            if (featureApkPath.isNotEmpty()) {
                sourceDir = featureApkPath
                publicSourceDir = featureApkPath
            }
        }
        return object : ContextWrapper(appCtx) {
            override fun getAssets(): AssetManager = modAssets ?: super.getAssets()
            override fun getApplicationInfo(): ApplicationInfo = wrappedInfo
            override fun getClassLoader(): ClassLoader =
                PythonBotRuntimeProviderImpl::class.java.classLoader ?: super.getClassLoader()
            override fun getApplicationContext(): Context = this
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
}
