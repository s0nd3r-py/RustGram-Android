package me.s0nd3r.rustgram.botstudio

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessagesController
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Automates @BotFather over the active MTProto session completely in background without opening chat UI.
 */
object BotFatherClient {

    interface CreateCallback {
        fun onProgress(statusText: String)
        fun onNeedAnotherUsername(errorMessage: String)
        fun onSuccess(token: String, finalUsername: String)
        fun onError(errorMessage: String)
    }

    private enum class Stage {
        IDLE,
        RESOLVING,
        WAIT_NAME_PROMPT,
        WAIT_USERNAME_PROMPT,
        WAIT_FINAL_TOKEN
    }

    private val TOKEN_REGEX = Regex("""\b(\d{6,15}:[A-Za-z0-9_-]{24,80})\b""")
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private class Session(
        val account: Int,
        val displayName: String,
        var username: String,
        val callback: CreateCallback
    ) {
        val cancelled = AtomicBoolean(false)
        @Volatile var stage = Stage.RESOLVING
        @Volatile var inputPeer: TLRPC.InputPeer? = null
        @Volatile var peerId: Long = 0L
        val lastSeenMsgId = AtomicInteger(0)
        @Volatile var pollScheduled = false
        var stageStartMs = System.currentTimeMillis()
    }

    @Volatile
    private var activeSession: Session? = null

    @JvmStatic
    fun startCreateBot(account: Int, displayName: String, username: String, callback: CreateCallback) {
        cancelActiveSession()
        val cleanName = displayName.trim()
        val cleanUser = username.trim().removePrefix("@")
        val s = Session(account, cleanName, cleanUser, callback)
        activeSession = s

        callback.onProgress("Связь с @BotFather…")
        resolveBotFather(account) { peer, err ->
            if (s.cancelled.get() || activeSession !== s) return@resolveBotFather
            if (peer == null) {
                s.stage = Stage.IDLE
                callback.onError(err ?: "Не удалось найти @BotFather")
                return@resolveBotFather
            }
            s.inputPeer = peer
            s.peerId = peer.user_id
            fetchLatestHistoryId(s) { latestId ->
                if (s.cancelled.get() || activeSession !== s) return@fetchLatestHistoryId
                s.lastSeenMsgId.set(latestId)
                s.stage = Stage.WAIT_NAME_PROMPT
                s.stageStartMs = System.currentTimeMillis()
                callback.onProgress("Запуск команды /newbot…")
                sendText(s, "/newbot") { ok, sendErr ->
                    if (!ok) {
                        finishWithError(s, sendErr ?: "Не удалось отправить /newbot")
                    } else {
                        schedulePoll(s)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun retryUsername(newUsername: String) {
        val s = activeSession ?: return
        if (s.cancelled.get()) return
        val cleanUser = newUsername.trim().removePrefix("@")
        s.username = cleanUser
        s.stage = Stage.WAIT_FINAL_TOKEN
        s.stageStartMs = System.currentTimeMillis()
        s.callback.onProgress("Проверка @$cleanUser…")
        sendText(s, cleanUser) { ok, err ->
            if (!ok) {
                finishWithError(s, err ?: "Не удалось отправить юзернейм")
            } else {
                schedulePoll(s)
            }
        }
    }

    @JvmStatic
    fun cancelActiveSession() {
        val s = activeSession ?: return
        s.cancelled.set(true)
        activeSession = null
        if (s.inputPeer != null && s.stage != Stage.IDLE) {
            sendText(s, "/cancel") { _, _ -> }
        }
        s.stage = Stage.IDLE
    }

    @JvmStatic
    fun verifyBotTokenAsync(token: String, callback: (ok: Boolean, botUserId: Long, name: String?, username: String?, err: String?) -> Unit) {
        Utilities.globalQueue.postRunnable {
            val clean = token.trim()
            if (!TOKEN_REGEX.matches(clean)) {
                AndroidUtilities.runOnUIThread {
                    callback(false, 0L, null, null, "Некорректный формат токена")
                }
                return@postRunnable
            }
            try {
                val req = Request.Builder()
                    .url("https://api.telegram.org/bot$clean/getMe")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val obj = JSONObject(raw)
                    if (obj.optBoolean("ok", false)) {
                        val res = obj.getJSONObject("result")
                        val id = res.optLong("id", 0L)
                        val fname = res.optString("first_name", "My Bot")
                        val uname = res.optString("username", "")
                        AndroidUtilities.runOnUIThread { callback(true, id, fname, uname, null) }
                    } else {
                        val desc = obj.optString("description", "Token rejected by Telegram")
                        AndroidUtilities.runOnUIThread { callback(false, 0L, null, null, desc) }
                    }
                }
            } catch (t: Throwable) {
                AndroidUtilities.runOnUIThread {
                    callback(false, 0L, null, null, t.message ?: "Network error")
                }
            }
        }
    }

    private fun resolveBotFather(account: Int, callback: (TLRPC.InputPeer?, String?) -> Unit) {
        val mc = MessagesController.getInstance(account)
        val cached = mc.getUser("BotFather")
        if (cached != null && cached.access_hash != 0L) {
            val peer = TLRPC.TL_inputPeerUser().apply {
                user_id = cached.id
                access_hash = cached.access_hash
            }
            callback(peer, null)
            return
        }
        val req = TLRPC.TL_contacts_resolveUsername().apply { username = "BotFather" }
        ConnectionsManager.getInstance(account).sendRequest(req) { response, error ->
            AndroidUtilities.runOnUIThread {
                if (error != null || response !is TLRPC.TL_contacts_resolvedPeer) {
                    callback(null, error?.text ?: "Resolve @BotFather failed")
                    return@runOnUIThread
                }
                mc.putUsers(response.users, false)
                mc.putChats(response.chats, false)
                val user = response.users.firstOrNull()
                if (user == null) {
                    callback(null, "@BotFather not returned")
                } else {
                    val peer = TLRPC.TL_inputPeerUser().apply {
                        user_id = user.id
                        access_hash = user.access_hash
                    }
                    callback(peer, null)
                }
            }
        }
    }

    private fun fetchLatestHistoryId(s: Session, callback: (Int) -> Unit) {
        val req = TLRPC.TL_messages_getHistory().apply {
            peer = s.inputPeer
            limit = 5
        }
        ConnectionsManager.getInstance(s.account).sendRequest(req) { response, _ ->
            var maxId = 0
            if (response is TLRPC.messages_Messages) {
                for (m in response.messages) {
                    if (m.id > maxId) maxId = m.id
                }
            }
            AndroidUtilities.runOnUIThread { callback(maxId) }
        }
    }

    private fun sendText(s: Session, text: String, callback: (Boolean, String?) -> Unit) {
        val peer = s.inputPeer
        if (peer == null) {
            callback(false, "Missing peer")
            return
        }
        val req = TLRPC.TL_messages_sendMessage().apply {
            this.peer = peer
            this.message = text
            this.random_id = Utilities.random.nextLong()
            this.silent = true
            this.clear_draft = false
        }
        ConnectionsManager.getInstance(s.account).sendRequest(req) { response, error ->
            AndroidUtilities.runOnUIThread {
                if (error != null) {
                    callback(false, translateMtprotoError(error.text))
                } else {
                    if (response is TLRPC.Updates) {
                        MessagesController.getInstance(s.account).processUpdates(response, false)
                    }
                    callback(true, null)
                }
            }
        }
    }

    private fun schedulePoll(s: Session) {
        if (s.cancelled.get() || activeSession !== s || s.stage == Stage.IDLE) return
        if (s.pollScheduled) return
        s.pollScheduled = true
        AndroidUtilities.runOnUIThread({
            s.pollScheduled = false
            if (s.cancelled.get() || activeSession !== s || s.stage == Stage.IDLE) return@runOnUIThread
            if (System.currentTimeMillis() - s.stageStartMs > 25_000L) {
                finishWithError(s, "Таймаут ожидания ответа от @BotFather. Проверьте интернет и попробуйте снова.")
                return@runOnUIThread
            }
            pollReplies(s)
        }, 850L)
    }

    private fun pollReplies(s: Session) {
        val req = TLRPC.TL_messages_getHistory().apply {
            peer = s.inputPeer
            limit = 10
        }
        ConnectionsManager.getInstance(s.account).sendRequest(req) { response, error ->
            AndroidUtilities.runOnUIThread {
                if (s.cancelled.get() || activeSession !== s || s.stage == Stage.IDLE) return@runOnUIThread
                if (error != null || response !is TLRPC.messages_Messages) {
                    schedulePoll(s)
                    return@runOnUIThread
                }
                val newBotMsgs = response.messages
                    .filter { it.id > s.lastSeenMsgId.get() && !it.out && !it.message.isNullOrEmpty() }
                    .sortedBy { it.id }

                if (newBotMsgs.isEmpty()) {
                    schedulePoll(s)
                    return@runOnUIThread
                }

                for (msg in newBotMsgs) {
                    if (msg.id > s.lastSeenMsgId.get()) {
                        s.lastSeenMsgId.set(msg.id)
                    }
                    handleBotFatherReply(s, msg.message.orEmpty())
                    if (s.stage == Stage.IDLE || s.cancelled.get()) return@runOnUIThread
                }
                if (s.stage != Stage.IDLE && !s.cancelled.get()) {
                    schedulePoll(s)
                }
            }
        }
    }

    private fun handleBotFatherReply(s: Session, text: String) {
        val lower = text.lowercase()
        val tokenMatch = TOKEN_REGEX.find(text)
        if (tokenMatch != null) {
            val token = tokenMatch.groupValues[1]
            s.stage = Stage.IDLE
            activeSession = null
            s.callback.onSuccess(token, s.username)
            return
        }

        if (lower.contains("sorry, you can't add more") || lower.contains("too many") || lower.contains("flood")) {
            finishWithError(s, extractCleanError(text))
            return
        }

        if (lower.contains("already taken") || lower.contains("invalid") || lower.contains("end in") || lower.contains("занят") || lower.contains("недоступ")) {
            s.callback.onNeedAnotherUsername(extractCleanError(text))
            return
        }

        when (s.stage) {
            Stage.WAIT_NAME_PROMPT -> {
                if (lower.contains("how are we going to call it") || lower.contains("choose a name") || lower.contains("назов") || lower.contains("имя")) {
                    s.stage = Stage.WAIT_USERNAME_PROMPT
                    s.stageStartMs = System.currentTimeMillis()
                    s.callback.onProgress("Отправка имени «${s.displayName}»…")
                    sendText(s, s.displayName) { ok, err ->
                        if (!ok) finishWithError(s, err ?: "Ошибка отправки имени")
                    }
                }
            }
            Stage.WAIT_USERNAME_PROMPT -> {
                if (lower.contains("username") || lower.contains("юзернейм") || lower.contains("имя пользователя")) {
                    s.stage = Stage.WAIT_FINAL_TOKEN
                    s.stageStartMs = System.currentTimeMillis()
                    s.callback.onProgress("Регистрация @${s.username}…")
                    sendText(s, s.username) { ok, err ->
                        if (!ok) finishWithError(s, err ?: "Ошибка отправки юзернейма")
                    }
                }
            }
            Stage.WAIT_FINAL_TOKEN -> {
                if (lower.contains("sorry")) {
                    s.callback.onNeedAnotherUsername(extractCleanError(text))
                }
            }
            else -> Unit
        }
    }

    private fun finishWithError(s: Session, message: String) {
        if (s.cancelled.getAndSet(true)) return
        activeSession = null
        s.stage = Stage.IDLE
        sendText(Session(s.account, s.displayName, s.username, s.callback).apply { inputPeer = s.inputPeer }, "/cancel") { _, _ -> }
        s.callback.onError(message)
    }

    private fun extractCleanError(raw: String): String {
        val firstLine = raw.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return firstLine.ifEmpty { "Ошибка ответа @BotFather" }
    }

    private fun translateMtprotoError(code: String?): String {
        if (code.isNullOrEmpty()) return "Ошибка MTProto"
        if (code.startsWith("FLOOD_WAIT_")) {
            val sec = code.removePrefix("FLOOD_WAIT_")
            return "Ограничение Telegram: подождите $sec сек."
        }
        return code
    }
}
