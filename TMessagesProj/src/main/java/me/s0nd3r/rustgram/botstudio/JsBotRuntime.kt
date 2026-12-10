package me.s0nd3r.rustgram.botstudio

import me.s0nd3r.rustgram.botstudio.contract.BotAutoFix
import me.s0nd3r.rustgram.botstudio.contract.BotExecutionControl
import me.s0nd3r.rustgram.botstudio.contract.BotExitResult
import me.s0nd3r.rustgram.botstudio.contract.BotLogSink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Embedded JavaScript (ES6+) bot runtime powered by Mozilla Rhino.
 * Provides CommonJS `require`, `console.*`, synchronous/Promise-safe `fetch`,
 * cooperative timers, `process.env.BOT_TOKEN`, and a built-in `TelegramBot` long-polling SDK.
 */
object JsBotRuntime {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    fun runScript(
        botId: String,
        srcDir: File,
        entryFile: String,
        botToken: String,
        logSink: BotLogSink,
        control: BotExecutionControl
    ): BotExitResult {
        val entry = File(srcDir, entryFile)
        if (!entry.exists()) {
            val msg = "Файл входа '$entryFile' не найден"
            logSink.onStderr(msg)
            return BotExitResult(1, null, msg, null)
        }

        val cx = Context.enter()
        return try {
            cx.optimizationLevel = -1 // Interpreted mode is mandatory on Android Dalvik/ART
            cx.languageVersion = Context.VERSION_ES6
            val scope: Scriptable = cx.initStandardObjects()

            val moduleCache = ConcurrentHashMap<String, Any?>()
            val timers = ConcurrentHashMap<Int, ScheduledTimer>()
            val nextTimerId = AtomicInteger(1)
            val pollingStarted = AtomicBoolean(false)
            val pollingBots = ArrayList<JsTelegramBot>()

            val processObj = cx.newObject(scope)
            val envObj = cx.newObject(scope)
            ScriptableObject.putProperty(envObj, "BOT_TOKEN", botToken)
            ScriptableObject.putProperty(envObj, "BOT_ID", botId)
            ScriptableObject.putProperty(processObj, "env", envObj)
            ScriptableObject.putProperty(scope, "process", processObj)

            val consoleObj = JsConsole(logSink, botToken)
            ScriptableObject.putProperty(scope, "console", Context.javaToJS(consoleObj, scope))

            val hostBridge = JsHostBridge(
                cx = cx,
                rootScope = scope,
                srcDir = srcDir,
                botToken = botToken,
                logSink = logSink,
                control = control,
                moduleCache = moduleCache,
                timers = timers,
                nextTimerId = nextTimerId,
                pollingBots = pollingBots,
                pollingStarted = pollingStarted
            )

            cx.evaluateString(
                scope,
                """
                function require(path) { return __rg_bridge.requireFile(path); }
                function setTimeout(fn, ms) { return __rg_bridge.scheduleTimer(fn, ms || 0, false); }
                function setInterval(fn, ms) { return __rg_bridge.scheduleTimer(fn, ms || 100, true); }
                function clearTimeout(id) { __rg_bridge.clearTimer(id); }
                function clearInterval(id) { __rg_bridge.clearTimer(id); }
                function fetch(url, opts) { return __rg_bridge.fetchSync(url, opts ? JSON.stringify(opts) : ""); }
                function TelegramBot(token) {
                  this.token = token || "";
                  this._textHandlers = [];
                  this._cmdHandlers = {};
                  this.onText = function(fn) { this._textHandlers.push(fn); };
                  this.onCommand = function(cmd, fn) {
                    var key = String(cmd || "").replace(/^\//, "").toLowerCase();
                    if (!this._cmdHandlers[key]) this._cmdHandlers[key] = [];
                    this._cmdHandlers[key].push(fn);
                  };
                  this.sendMessage = function(chatId, text, extra) {
                    return __rg_bridge.sendTelegramMessage(this.token, String(chatId), String(text || ""), extra ? JSON.stringify(extra) : "");
                  };
                  this.startPolling = function() {
                    __rg_bridge.registerPollingBot(this);
                  };
                }
                """.trimIndent(),
                "<runtime_bootstrap>",
                1,
                null
            )
            ScriptableObject.putProperty(scope, "__rg_bridge", Context.javaToJS(hostBridge, scope))

            val code = entry.readText(Charsets.UTF_8)
            cx.evaluateString(scope, code, entry.name, 1, null)

            // Event / Polling loop until stopped
            while (!control.isStopRequested() && (pollingStarted.get() || timers.isNotEmpty())) {
                if (control.isPaused()) {
                    control.waitIfPaused()
                    continue
                }
                val now = System.currentTimeMillis()
                val ready = timers.values.filter { it.nextRunAtMs <= now }
                for (t in ready) {
                    if (control.isStopRequested()) break
                    if (!t.repeat) timers.remove(t.id) else t.nextRunAtMs = now + t.delayMs
                    try {
                        t.fn.call(cx, scope, scope, Context.emptyArgs)
                    } catch (e: Throwable) {
                        logSink.onStderr(BotSecretVault.redactSecrets("Timer error: ${e.message}", botToken))
                    }
                }
                for (bot in pollingBots) {
                    if (control.isStopRequested() || control.isPaused()) break
                    bot.pollOnce(cx, scope, logSink, botToken)
                }
                Thread.sleep(if (pollingBots.isEmpty()) 80L else 120L)
            }
            BotExitResult(0, null, null, null)
        } catch (t: Throwable) {
            if (control.isStopRequested()) {
                BotExitResult(0, null, null, null)
            } else {
                val msg = BotSecretVault.redactSecrets(t.message ?: t.javaClass.simpleName, botToken)
                logSink.onStderr(msg)
                BotExitResult(1, null, msg, detectAutoFix(entry, msg))
            }
        } finally {
            Context.exit()
        }
    }

    private fun detectAutoFix(entry: File, err: String): BotAutoFix? {
        if (err.contains("BOT_TOKEN is missing")) {
            val lines = entry.readLines()
            val idx = lines.indexOfFirst { it.contains("YOUR_TOKEN") || it.contains("TelegramBot(\"\"") }
            if (idx >= 0) {
                return BotAutoFix(
                    "Использовать process.env.BOT_TOKEN",
                    "Подставить защищённый токен из Bot Studio вместо пустой строки",
                    entry.name,
                    idx + 1,
                    lines[idx].replace("\"YOUR_TOKEN\"", "process.env.BOT_TOKEN")
                        .replace("\"\"", "process.env.BOT_TOKEN")
                )
            }
        }
        return null
    }

    data class ScheduledTimer(
        val id: Int,
        val fn: Function,
        val delayMs: Long,
        val repeat: Boolean,
        @Volatile var nextRunAtMs: Long
    )

    class JsConsole(private val sink: BotLogSink, private val token: String) {
        fun log(vararg args: Any?) = sink.onStdout(BotSecretVault.redactSecrets(args.joinToString(" ") { Context.toString(it) }, token))
        fun info(vararg args: Any?) = log(*args)
        fun warn(vararg args: Any?) = log("[WARN]", *args)
        fun error(vararg args: Any?) = sink.onStderr(BotSecretVault.redactSecrets(args.joinToString(" ") { Context.toString(it) }, token))
    }

    class JsTelegramBot(
        private val token: String,
        private val jsObj: Scriptable
    ) {
        private var offset: Long = 0L

        fun pollOnce(cx: Context, scope: Scriptable, sink: BotLogSink, secret: String) {
            try {
                val url = "https://api.telegram.org/bot$token/getUpdates?timeout=2&offset=$offset"
                val req = Request.Builder().url(url).build()
                httpClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string() ?: return
                    val root = JSONObject(raw)
                    if (!root.optBoolean("ok", false)) return
                    val arr = root.optJSONArray("result") ?: return
                    for (i in 0 until arr.length()) {
                        val upd = arr.getJSONObject(i)
                        val uid = upd.optLong("update_id", 0L)
                        if (uid >= offset) offset = uid + 1L
                        val msgJson = upd.optJSONObject("message") ?: continue
                        dispatchMessage(cx, scope, msgJson, sink, secret)
                    }
                }
            } catch (t: Throwable) {
                sink.onStderr(BotSecretVault.redactSecrets("JS poll error: ${t.message}", secret))
            }
        }

        private fun dispatchMessage(cx: Context, scope: Scriptable, msgJson: JSONObject, sink: BotLogSink, secret: String) {
            val jsMsg = cx.evaluateString(scope, "(${msgJson})", "<upd>", 1, null) as? Scriptable ?: return
            val text = msgJson.optString("text", "")
            if (text.startsWith("/")) {
                val cmd = text.substring(1).substringBefore(" ").substringBefore("@").lowercase()
                val cmdMap = ScriptableObject.getProperty(jsObj, "_cmdHandlers") as? Scriptable
                val handlers = cmdMap?.let { ScriptableObject.getProperty(it, cmd) as? Scriptable }
                if (handlers != null) {
                    val len = (ScriptableObject.getProperty(handlers, "length") as? Number)?.toInt() ?: 0
                    for (i in 0 until len) {
                        val fn = ScriptableObject.getProperty(handlers, i) as? Function ?: continue
                        try {
                            fn.call(cx, scope, jsObj, arrayOf(jsMsg))
                        } catch (e: Throwable) {
                            sink.onStderr(BotSecretVault.redactSecrets("Command /$cmd error: ${e.message}", secret))
                        }
                    }
                }
            }
            val textArr = ScriptableObject.getProperty(jsObj, "_textHandlers") as? Scriptable
            if (textArr != null) {
                val len = (ScriptableObject.getProperty(textArr, "length") as? Number)?.toInt() ?: 0
                for (i in 0 until len) {
                    val fn = ScriptableObject.getProperty(textArr, i) as? Function ?: continue
                    try {
                        fn.call(cx, scope, jsObj, arrayOf(jsMsg))
                    } catch (e: Throwable) {
                        sink.onStderr(BotSecretVault.redactSecrets("onText error: ${e.message}", secret))
                    }
                }
            }
        }
    }

    class JsHostBridge(
        private val cx: Context,
        private val rootScope: Scriptable,
        private val srcDir: File,
        private val botToken: String,
        private val logSink: BotLogSink,
        private val control: BotExecutionControl,
        private val moduleCache: ConcurrentHashMap<String, Any?>,
        private val timers: ConcurrentHashMap<Int, ScheduledTimer>,
        private val nextTimerId: AtomicInteger,
        private val pollingBots: ArrayList<JsTelegramBot>,
        private val pollingStarted: AtomicBoolean
    ) {
        fun requireFile(relPath: String): Any? {
            val clean = relPath.trim().removePrefix("./").removePrefix("/")
            val resolved = if (clean.endsWith(".js")) clean else "$clean.js"
            val target = File(srcDir, resolved).canonicalFile
            if (!target.path.startsWith(srcDir.canonicalFile.path) || !target.exists()) {
                throw IllegalStateException("Cannot find module '$relPath'")
            }
            moduleCache[target.absolutePath]?.let { return it }

            val modScope = cx.newObject(rootScope)
            modScope.prototype = rootScope
            val moduleObj = cx.newObject(modScope)
            val exportsObj = cx.newObject(modScope)
            ScriptableObject.putProperty(moduleObj, "exports", exportsObj)
            ScriptableObject.putProperty(modScope, "module", moduleObj)
            ScriptableObject.putProperty(modScope, "exports", exportsObj)
            cx.evaluateString(modScope, target.readText(Charsets.UTF_8), target.name, 1, null)
            val exported = ScriptableObject.getProperty(moduleObj, "exports")
            moduleCache[target.absolutePath] = exported
            return exported
        }

        fun scheduleTimer(fn: Function, delayMs: Double, repeat: Boolean): Int {
            val id = nextTimerId.getAndIncrement()
            val delay = delayMs.toLong().coerceAtLeast(10L)
            timers[id] = ScheduledTimer(id, fn, delay, repeat, System.currentTimeMillis() + delay)
            return id
        }

        fun clearTimer(id: Int) {
            timers.remove(id)
        }

        fun registerPollingBot(botJsObj: Scriptable) {
            val tok = (ScriptableObject.getProperty(botJsObj, "token") as? String).orEmpty().ifEmpty { botToken }
            pollingBots.add(JsTelegramBot(tok, botJsObj))
            pollingStarted.set(true)
        }

        fun sendTelegramMessage(token: String, chatId: String, text: String, extraJson: String): Any? {
            val payload = JSONObject().apply {
                put("chat_id", chatId)
                put("text", text)
                if (extraJson.isNotEmpty()) {
                    try {
                        val ex = JSONObject(extraJson)
                        for (k in ex.keys()) put(k, ex.get(k))
                    } catch (_: Throwable) {
                    }
                }
            }
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$token/sendMessage")
                .post(body)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: "{}"
                return cx.evaluateString(rootScope, "($raw)", "<tg_resp>", 1, null)
            }
        }

        fun fetchSync(url: String, optsJson: String): Any? {
            val opts = if (optsJson.isNotEmpty()) JSONObject(optsJson) else JSONObject()
            val method = opts.optString("method", "GET").uppercase()
            val builder = Request.Builder().url(url)
            val headers = opts.optJSONObject("headers")
            if (headers != null) {
                for (k in headers.keys()) builder.header(k, headers.optString(k))
            }
            if (method == "POST" || method == "PUT" || method == "PATCH") {
                val bodyStr = opts.optString("body", "")
                builder.method(method, bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            } else {
                builder.method(method, null)
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val res = cx.newObject(rootScope)
                res.prototype = rootScope
                ScriptableObject.putProperty(res, "ok", resp.isSuccessful)
                ScriptableObject.putProperty(res, "status", resp.code)
                ScriptableObject.putProperty(res, "bodyText", text)
                cx.evaluateString(res, "this.json = function() { return JSON.parse(this.bodyText || '{}'); }; this.text = function() { return this.bodyText; };", "<fetch>", 1, null)
                return res
            }
        }
    }
}
