package me.s0nd3r.rustgram.plugins

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import me.s0nd3r.rustgram.core.RustPluginController
import me.s0nd3r.rustgram.core.RustPluginHookOutcome
import me.s0nd3r.rustgram.core.RustPluginInfo
import me.s0nd3r.rustgram.plugins.PluginStore.Companion.bounded
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.LaunchActivity
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Serial ownership of every session, its timers and durable state. Never wait for Binder on UI/stage. */
object PluginHost {
    private val worker by lazy { Handler(HandlerThread("PluginHost").apply { start() }.looper) }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val store by lazy { PluginStore(ApplicationLoader.applicationContext) }
    private val started = AtomicBoolean()
    private val sessions = linkedMapOf<String, Session>()
    private val listeners = mutableSetOf<Runnable>() // main thread only
    private var lastNotice = -10_000L
    @Volatile private var routes: List<Route> = emptyList()
    @Volatile private var menuItems: List<Menu> = emptyList()
    @Volatile private var failedIds: Set<String> = emptySet()
    @Volatile private var installed: Map<String, Installed> = emptyMap()
    internal data class Installed(val meta: JSONObject, val digest: String)
    @Volatile private var useBuiltIns = false
    @Volatile private var cachedActiveCount = -1

    class Preview internal constructor(internal val metadata: JSONObject, internal val bytes: ByteArray,
                                       internal val digest: String, internal val previousDigest: String?) {
        val replacing: Boolean get() = previousDigest != null
    }
    data class Menu(val pluginId: String, val token: Any, val id: String, val type: String,
                    val text: String, val icon: String, val subtext: String, val condition: String,
                    val priority: Int, val longClick: Boolean)
    private data class Route(val plugin: String, val token: Any, val name: String, val partial: Boolean, val priority: Int) {
        fun accepts(value: String) = if (partial) value.contains(name) else name == value
    }
    private class Session(val id: String, val slot: Int, val bridge: PluginBridge, val token: Any) {
        var hooks = emptyList<Route>()
        var menus = emptyList<Menu>()
        var timers = 0
    }

    private fun command(op: String, account: Int = UserConfig.selectedAccount) =
        JSONObject().put("op", op).put("account", account)

    fun <T> async(task: () -> T, done: (T?) -> Unit) {
        start()
        worker.post {
            val result = runCatching { task() }.getOrNull()
            main.post { done(result) }
        }
    }

    @JvmStatic fun start() {
        if (!started.compareAndSet(false, true)) return
        worker.post {
            runCatching { RustPluginController.initializeBuiltIns() }
            runCatching {
                for (entry in store.all()) {
                    if (entry.enabled) activate(entry)
                }
                publish()
            }
        }
    }

    private fun publish() {
        routes = sessions.values.flatMap { it.hooks }.sortedByDescending { it.priority }
        menuItems = sessions.values.flatMap { it.menus }.sortedByDescending { it.priority }
        val entries = store.all()
        failedIds = entries.filter { it.error || it.enabled && diagnostics.containsKey(it.id) }.mapTo(mutableSetOf()) { it.id }
        val previous = installed
        installed = entries.associate { entry ->
            entry.id to (previous[entry.id]?.takeIf { it.meta === entry.meta && it.digest == entry.digest }
                ?: Installed(entry.meta, entry.digest))
        }
        val builtIns = RustPluginController.builtIns()
        useBuiltIns = builtIns.any { it.enabled && it.hookCount > 0u }
        cachedActiveCount = builtIns.count { it.enabled } + sessions.size
        notifyChanged()
    }

    @JvmStatic fun cachedActiveCount(): Int = cachedActiveCount

    private fun notifyChanged() {
        main.post { listeners.toList().forEach { it.run() } }
    }

    fun listen(listener: Runnable, active: Boolean) {
        if (active) listeners.add(listener) else listeners.remove(listener)
    }

    fun failed(id: String) = id in failedIds
    internal fun list(): List<RustPluginInfo> = RustPluginController.builtIns() +
        store.all().map { it.info(sessions[it.id]?.hooks?.size ?: 0) }

    internal fun inspect(bytes: ByteArray): Preview {
        val meta = store.inspect(bytes) { file ->
            PluginBridge.open(ApplicationLoader.applicationContext, 0, null).use { bridge ->
                bridge.call(command("inspect"), file, 5000).getJSONObject("metadata")
            }
        }
        return Preview(meta, bytes, PluginStore.sha(bytes), store[meta.getString("id")]?.digest)
    }

    internal fun install(preview: Preview): RustPluginInfo {
        val id = preview.metadata.getString("id")
        require(preview.previousDigest == store[id]?.digest)
        return whileStopped(id) {
            val entry = store.install(preview.metadata, preview.bytes, preview.digest)
            diagnostics.remove(id)
            entry.info(0)
        }
    }

    /** Legacy sources were only parsed for macros. A migration must never start executing them. */
    internal fun migrate(id: String, file: File, settings: JSONObject): Boolean {
        if (!PluginStore.validId(id) || !file.isFile) return false
        if (store[id] == null) {
            val p = inspect(file.inputStream().use { it.bounded() })
            require(p.metadata.getString("id") == id)
            store.install(p.metadata, p.bytes, p.digest, settings)
        }
        return true
    }

    private inline fun <T> whileStopped(id: String, operation: () -> T): T {
        val previous = sessions[id]
        stop(id)
        try {
            return operation()
        } catch (error: Throwable) {
            if (previous != null) store[id]?.takeIf { it.enabled }?.let { activate(it) }
            throw error
        } finally {
            publish()
        }
    }

    internal fun reload(id: String, digest: String): Boolean {
        val entry = store[id] ?: return false
        if (!entry.enabled || entry.digest != digest || id !in sessions) return false
        return whileStopped(id) { store[id]?.let { activate(it) } == true }
    }

    private fun activate(entry: PluginStore.Entry): Boolean {
        val id = entry.id
        if (sessions.containsKey(id)) return true
        val token = Any()
        return try {
            val src = store.verifiedSource(entry)
            val limit = if (Build.VERSION.SDK_INT >= 29) 12 else 3
            val slot = (1..limit).firstOrNull { n -> sessions.values.none { it.slot == n } }
                ?: return fail(id, "session_limit")
            val bridge = PluginBridge.open(ApplicationLoader.applicationContext, slot) {
                worker.post { if (sessions[id]?.token === token) fail(id, "disconnected") }
            }
            val session = Session(id, slot, bridge, token)
            sessions[id] = session
            val req = command("load").put("id", id).put("settings", entry.settings)
            val reply = bridge.call(req, src, 5000)
            if (!reply.optBoolean("ok")) return fail(id, diagnostic("load", reply))
            diagnostics.remove(id)
            store.write(entry.copy(enabled = true, error = false))
            consume(session, reply, "load")
            call(session, command("event").put("event", "app_start")) != null
        } catch (_: Throwable) {
            fail(id, "load_failed")
        }
    }

    private fun retire(id: String): Session? {
        val session = sessions.remove(id) ?: return null
        worker.removeCallbacksAndMessages(session.token)
        return session
    }

    private fun stop(id: String) {
        val session = retire(id) ?: return
        try {
            val reply = session.bridge.call(command("unload"), null, 700)
            reply.optJSONObject("settings")?.let { state -> store[id]?.let { store.write(it.copy(settings = state)) } }
        } catch (_: Throwable) {
            // The process may already be gone. Last confirmed state remains valid.
        } finally {
            session.bridge.close()
        }
    }

    private val diagnostics = java.util.concurrent.ConcurrentHashMap<String, String>()

    @JvmStatic fun lastDiagnostic(id: String): String = diagnostics[id].orEmpty()

    internal fun installed(id: String) = installed[id]
    @JvmStatic fun metadata(id: String): JSONObject? = installed[id]?.meta

    private fun diagnostic(op: String, reply: JSONObject): String {
        val type = when (val value = reply.optString("error")) {
            "ValueError", "TypeError", "ImportError", "ModuleNotFoundError", "AttributeError",
            "KeyError", "RuntimeError", "SyntaxError", "TimeoutError", "MemoryError", "SystemExit" -> value
            else -> "runtime_error"
        }
        return "$op / $type"
    }

    private fun fail(id: String, reason: String = "runtime_error"): Boolean {
        retire(id)?.bridge?.close()
        diagnostics[id] = "${reason.take(64)} @ ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())}"
        val entry = store[id] ?: return false
        runCatching { store.write(entry.copy(enabled = false, error = true)) }
        publish()
        main.post {
            if (LaunchActivity.getSafeLastFragment() != null) {
                BulletinFactory.global().createErrorBulletin(LocaleController.formatString(
                    R.string.RGPluginStopped, entry.meta.optString("name").take(60))).show()
            }
        }
        return false
    }

    internal fun toggle(id: String, enabled: Boolean, expectedDigest: String? = null): Boolean {
        if (expectedDigest != null && expectedDigest != store[id]?.digest) return false
        val entry = store[id]
        return try {
            when {
                entry == null -> RustPluginController.toggleBuiltIn(id, enabled)
                enabled -> activate(entry)
                else -> {
                    store.write(entry.copy(enabled = false, error = false))
                    stop(id)
                    true
                }
            }
        } finally {
            publish()
        }
    }

    internal fun remove(id: String): Boolean {
        if (store[id] == null) return false
        return whileStopped(id) {
            store.delete(id)
            diagnostics.remove(id)
            true
        }
    }

    internal fun reset(id: String): Boolean {
        val entry = store[id] ?: return RustPluginController.clearSettings(id)
        return whileStopped(id) {
            val cleared = entry.copy(settings = JSONObject(), error = false)
            store.write(cleared)
            diagnostics.remove(id)
            !cleared.enabled || activate(cleared)
        }
    }

    private fun call(session: Session, request: JSONObject, timeout: Long = 1500): JSONObject? {
        if (sessions[session.id] !== session) return null
        return try {
            val reply = session.bridge.call(request, null, timeout)
            if (!reply.optBoolean("ok")) {
                fail(session.id, diagnostic(request.getString("op"), reply))
                return null
            }
            consume(session, reply, request.getString("op"))
            reply
        } catch (_: Throwable) {
            fail(session.id, request.getString("op") + "_failed")
            null
        }
    }

    private fun consume(session: Session, reply: JSONObject, op: String) {
        val id = session.id
        reply.optJSONObject("settings")?.let { state -> store[id]?.let { store.write(it.copy(settings = state)) } }
        var changed = false
        if (op == "load" || reply.has("hooks") || reply.has("menus")) {
            val hooks = reply.getJSONObject("hooks")
            val menus = reply.getJSONArray("menus")
            require(hooks.length() <= 64 && menus.length() <= 24)
            val registered = hooks.keys().asSequence().map { name ->
                val data = hooks.getJSONArray(name)
                require(name.length in 1..100)
                Route(id, session.token, name, data.getBoolean(0), data.getInt(1))
            }.toList()
            val items = (0 until menus.length()).map { i ->
                val item = menus.getJSONObject(i)
                fun field(key: String) = if (item.isNull(key)) "" else item.optString(key).take(180)
                val key = item.getString("id")
                require(key.length in 1..160)
                require(item.isNull("condition") || item.getString("condition").length <= 180)
                Menu(id, session.token, key, field("type"), field("text"), field("icon"), field("subtext"),
                    field("condition"), item.optInt("priority"), item.optBoolean("long"))
            }
            if (registered != session.hooks || items != session.menus) {
                session.hooks = registered
                session.menus = items
                publish()
                changed = true
            }
        }
        if (!changed && reply.optBoolean("reload") && op !in setOf("settings", "change", "click")) {
            notifyChanged()
        }
        val tasks = reply.optJSONArray("schedule")
        if (tasks != null) {
            require(session.timers + tasks.length() <= 16)
            for (i in 0 until tasks.length()) {
                val task = tasks.getJSONArray(i)
                val key = task.getLong(0)
                session.timers++
                worker.postAtTime({
                    session.timers--
                    call(session, command("timer").put("key", key))
                }, session.token, SystemClock.uptimeMillis() + task.getLong(1).coerceIn(16L, 60_000L))
            }
        }
        if (op == "click" || op == "menu" || op == "change") {
            reply.optString("copy").takeIf { it.isNotEmpty() }?.take(4096)?.let { text ->
                val title = store[id]?.meta?.optString("name")?.take(40) ?: id
                main.post {
                    AndroidUtilities.addToClipboard(text)
                    if (LaunchActivity.getSafeLastFragment() != null) {
                        BulletinFactory.global().createCopyBulletin(
                            LocaleController.formatString(R.string.RGPluginCopiedBy, title)
                        ).show()
                    }
                }
            }
        }
        if (reply.has("notice") && SystemClock.uptimeMillis() - lastNotice >= 2000L) {
            lastNotice = SystemClock.uptimeMillis()
            val notice = reply.optString("notice").take(200)
            val kind = reply.optString("notice_kind", "info")
            val title = store[id]?.meta?.optString("name")?.take(40) ?: id
            main.post {
                if (LaunchActivity.getSafeLastFragment() != null) {
                    val factory = BulletinFactory.global()
                    val msg = "$title · $notice"
                    when (kind) {
                        "error" -> factory.createErrorBulletin(msg).show()
                        "info", "two_line" -> factory.createSimpleBulletin(R.raw.info, msg).show()
                        else -> factory.createSuccessBulletin(msg).show()
                    }
                }
            }
        }
    }

    @JvmStatic fun event(name: String) {
        start()
        worker.post {
            for (s in sessions.values.toList()) call(s, command("event").put("event", name))
        }
    }

    internal fun settings(id: String, path: List<Int>, op: String = "settings", revision: Int = 0,
                          index: Int = -1, value: Any? = null, long: Boolean = false): JSONObject? {
        if (store[id] == null) return RustPluginController.builtInSettings(id, op, index, value)
        val session = sessions[id] ?: return null
        return call(session, command(op).put("path", JSONArray(path)).put("index", index)
            .put("value", value).put("revision", revision).put("long", long))
    }

    // Never capture a TLObject, message body, peer, file reference, key or auth payload here.
    // These notifications are observational. Only send() can propose edits to a user draft.
    private val pendingEvents = java.util.concurrent.atomic.AtomicInteger()
    private fun observe(op: String, account: Int, name: String, errorCode: Int, count: Int) {
        val snapshot = routes
        if (snapshot.none { it.accepts(name) }) return
        val owner = UserConfig.getInstance(account).clientUserId
        if (owner == 0L) return
        if (pendingEvents.incrementAndGet() > 24) {
            pendingEvents.decrementAndGet()
            return
        }
        val until = SystemClock.uptimeMillis() + 550L
        val queued = worker.post {
            try {
                if (SystemClock.uptimeMillis() >= until) return@post
                val sent = HashSet<String>()
                for (route in snapshot) {
                    if (!route.accepts(name) || !sent.add(route.plugin)) continue
                    val session = sessions[route.plugin]?.takeIf { it.token === route.token } ?: continue
                    if (owner != UserConfig.getInstance(account).clientUserId || SystemClock.uptimeMillis() >= until) break
                    val data = JSONObject().put("type", name)
                    if (count >= 0) data.put("count", count)
                    val request = command(op, account).put("name", name).put("data", data)
                    if (errorCode != 0) request.put("error", JSONObject().put("code", errorCode))
                    val reply = call(session, request, 400L) ?: continue
                    // CANCEL/FINAL end the plugin chain without suppressing transport delivery.
                    when (reply.optString("strategy")) {
                        "MODIFY_FINAL", "CANCEL" -> break
                    }
                }
            } finally {
                pendingEvents.decrementAndGet()
            }
        }
        if (!queued) pendingEvents.decrementAndGet()
    }

    @JvmStatic fun request(account: Int, source: Any, complete: Boolean, errorCode: Int) {
        if (routes.isEmpty()) return
        val name = source.javaClass.simpleName
        when (name) {
            "TL_messages_getHistory", "TL_messages_getDialogs", "TL_messages_getMessages",
            "TL_messages_getStickerSet", "TL_messages_getAllStickers", "TL_messages_getEmojiStickers",
            "TL_messages_getAvailableReactions", "TL_messages_getFeaturedStickers",
            "TL_messages_readHistory", "TL_messages_readMessageContents", "TL_messages_sendMessage",
            "TL_messages_sendMedia", "TL_messages_sendMultiMedia", "TL_messages_editMessage",
            "TL_messages_deleteMessages", "TL_messages_forwardMessages", "TL_messages_sendReaction",
            "TL_messages_setTyping", "TL_messages_setEncryptedTyping", "TL_messages_sendVote",
            "TL_messages_search", "TL_channels_getMessages", "TL_channels_readHistory",
            "TL_channels_joinChannel", "TL_channels_leaveChannel", "TL_photos_getUserPhotos",
            "TL_account_updateStatus", "TL_account_getWallPapers", "TL_account_getTheme",
            "TL_account_getThemes" ->
                observe(if (complete) "post" else "pre", account, name, errorCode, -1)
        }
    }

    @JvmStatic fun update(account: Int, value: Any?, count: Int) {
        if (routes.isEmpty() || value == null) return
        val name = value.javaClass.simpleName
        when (name) {
            "TL_updates", "TL_updatesCombined", "TL_updateShort", "TL_updateShortMessage",
            "TL_updateShortChatMessage", "TL_updateShortSentMessage", "TL_updatesTooLong" ->
                observe("updates", account, name, 0, count)
            "TL_updateNewMessage", "TL_updateNewChannelMessage", "TL_updateNewScheduledMessage",
            "TL_updateEditMessage", "TL_updateEditChannelMessage", "TL_updateMessageReactions",
            "TL_updateDeleteMessages", "TL_updateDeleteChannelMessages", "TL_updateReadHistoryInbox",
            "TL_updateReadHistoryOutbox", "TL_updateReadChannelInbox", "TL_updateReadChannelOutbox",
            "TL_updateMessageID", "TL_updateUserStatus", "TL_updateUserTyping",
            "TL_updateChatUserTyping", "TL_updateChannelUserTyping", "TL_updateStickerSets",
            "TL_updateNewStickerSet", "TL_updateTheme", "TL_updateDialogPinned",
            "TL_updatePinnedDialogs" ->
                observe("update", account, name, 0, -1)
        }
    }

    @JvmStatic fun menus(type: String): List<Menu> = menuItems.filter { it.type == type }

    @JvmStatic fun invokeMenu(item: Menu, account: Int, peer: Long, messageId: Int, long: Boolean) {
        val owner = UserConfig.getInstance(account).clientUserId
        worker.post {
            val session = sessions[item.pluginId]?.takeIf { it.token === item.token } ?: return@post
            if (owner != UserConfig.getInstance(account).clientUserId) return@post
            val context = JSONObject().put("dialog_id", peer).put("account", account).put("message_id", messageId)
            if (peer > 0) context.put("userId", peer).put("user", JSONObject().put("id", peer))
            if (peer < 0) context.put("chatId", -peer).put("chat", JSONObject().put("id", -peer))
            if (messageId > 0) context.put("message", JSONObject().put("id", messageId).put("dialog_id", peer))
            val reply = call(session, command("menu", account).put("item", item.id).put("long", long)
                .put("peer", peer).put("context", context)) ?: return@post
            offerDraft(reply, account, owner, peer)
        }
    }

    private fun offerDraft(reply: JSONObject, account: Int, owner: Long, peer: Long) {
        if (peer == 0L || !reply.has("draft")) return
        val draft = reply.optString("draft").take(4096)
        main.post {
            val chat = LaunchActivity.getSafeLastFragment() as? org.telegram.ui.ChatActivity ?: return@post
            if (owner != UserConfig.getInstance(account).clientUserId || chat.currentAccount != account || chat.dialogId != peer) return@post
            val editor = chat.chatActivityEnterView ?: return@post
            if (editor.fieldText.isNullOrEmpty()) editor.setFieldText(draft)
        }
    }

    fun interface SendCallback { fun complete(result: RustPluginHookOutcome?) }

    /** An immutable route snapshot plus per-process tokens prevents delivery to a later replacement. */
    @JvmStatic fun send(account: Int, peer: Long, text: String, callback: SendCallback): Boolean {
        val snapshot = routes
        if (!useBuiltIns && snapshot.none { it.accepts("send_message_hook") }) return false
        val owner = UserConfig.getInstance(account).clientUserId
        val deadline = SystemClock.uptimeMillis() + 1300L
        val finished = AtomicBoolean()
        fun deliver(result: RustPluginHookOutcome?) {
            if (finished.compareAndSet(false, true) && owner == UserConfig.getInstance(account).clientUserId) {
                callback.complete(result)
            }
        }
        val timeout = Runnable { deliver(null) }
        main.postAtTime(timeout, deadline)
        worker.post {
            if (finished.get() || owner != UserConfig.getInstance(account).clientUserId) return@post
            val result = runCatching {
                var next = text
                var cancelled = false
                var final = false
                val triggered = arrayListOf<String>()
                for (route in snapshot) {
                    if (!route.accepts("send_message_hook") || route.plugin in triggered) continue
                    val session = sessions[route.plugin]?.takeIf { it.token === route.token } ?: continue
                    val left = deadline - SystemClock.uptimeMillis()
                    if (left < 60L || finished.get()) break
                    triggered.add(session.id)
                    val request = command("send", account).put("text", next).put("peer", peer)
                    val reply = call(session, request, minOf(500L, left)) ?: continue
                    if (finished.get()) break
                    offerDraft(reply, account, owner, peer)
                    when (reply.optString("strategy")) {
                        "CANCEL" -> {
                            cancelled = true
                            val title = store[session.id]?.meta?.optString("name")?.take(40) ?: session.id
                            main.post {
                                if (LaunchActivity.getSafeLastFragment() != null) {
                                    BulletinFactory.global().createErrorBulletin(
                                        LocaleController.formatString(R.string.RGPluginBlockedBy, title)
                                    ).show()
                                }
                            }
                            break
                        }
                        "MODIFY", "MODIFY_FINAL" -> {
                            val proposal = reply.optString("text")
                            if (proposal.length in 1..4096) next = proposal
                            if (reply.optString("strategy") == "MODIFY_FINAL") { final = true; break }
                        }
                    }
                }
                if (useBuiltIns && !final && !cancelled) {
                    RustPluginController.builtInSend(next)?.let { builtIn ->
                        if (builtIn.modified && builtIn.text.length in 1..4096) next = builtIn.text
                        cancelled = builtIn.cancelled
                        triggered.addAll(builtIn.triggeredPlugins)
                    }
                }
                RustPluginHookOutcome(cancelled, next != text, next, triggered)
            }.getOrNull()
            main.post {
                main.removeCallbacks(timeout)
                deliver(result)
            }
        }
        return true
    }
}
