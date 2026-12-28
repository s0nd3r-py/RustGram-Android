package me.s0nd3r.rustgram.cosmetics

import android.net.Uri
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessagesController
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import java.security.MessageDigest

/** UI-thread state. A token is valid for one account slot AND one Telegram user, in memory only. */
internal object CosmeticsSession {
    private class Session(val uid: Long, val token: String, val expiresAt: Long, var pro: Boolean) {
        @Volatile var revoked = false

        fun invalidate() {
            revoked = true
            revoke(token)
        }
    }
    class Login(val uid: Long, val botId: Long, val username: String)
    private val sessions = mutableMapOf<Int, Session>()
    private val attempts = mutableMapOf<Int, Attempt>()
    private val usernamePattern = Regex("[A-Za-z0-9_]{5,32}")
    private val tokenPattern = Regex("[a-f0-9]{64}")

    private fun owner(account: Int) = UserConfig.getInstance(account).getClientUserId()
    private fun selected(account: Int, uid: Long) = account == UserConfig.selectedAccount &&
        uid == owner(account) && RustCosmeticsManager.isEnabled()
    private fun now() = System.currentTimeMillis() / 1000
    private fun session(account: Int) = sessions[account]?.takeIf {
        it.uid == owner(account) && it.expiresAt > now() + 10
    }

    fun active(account: Int) = session(account) != null
    fun pro(account: Int) = session(account)?.pro == true

    fun close(account: Int) {
        attempts.remove(account)?.cancel()
        sessions.remove(account)?.invalidate()
    }

    private fun revoke(token: String) {
        CosmeticsApi.request("DELETE", "/v1/session", token = token) {}
    }

    fun prepare(account: Int, done: (Login?) -> Unit) {
        val uid = owner(account)
        if (uid <= 0L || !CosmeticsApi.enabled) return done(null)
        CosmeticsApi.request("GET", "/v1/login", allowed = { selected(account, uid) }) { response ->
            val id = response.json.optLong("bot_id")
            val name = response.json.optString("bot_username")
            done(if (response.ok && selected(account, uid) && id > 0 && usernamePattern.matches(name)) {
                Login(uid, id, name)
            } else null)
        }
    }

    /** Called only after the user explicitly approves the named bot. Never launches a WebView. */
    fun signIn(account: Int, login: Login, done: (Boolean) -> Unit) {
        if (!selected(account, login.uid) || attempts.containsKey(account)) return done(false)
        val attempt = Attempt(account, login, done)
        attempts[account] = attempt
        attempt.start()
    }

    fun cancelSignIn(account: Int, login: Login) {
        val attempt = attempts[account] ?: return
        if (attempt.login !== login) return
        attempts.remove(account)
        attempt.cancel()
    }

    private class Attempt(val account: Int, val login: Login, val done: (Boolean) -> Unit) {
        private val connections = ConnectionsManager.getInstance(account)
        private var requestId = 0
        @Volatile private var cancelled = false
        private val timeout = Runnable {
            if (attempts[account] === this) {
                cancel()
                finish(false)
            }
        }

        private fun valid() = !cancelled && attempts[account] === this && selected(account, login.uid)
        fun cancel() {
            cancelled = true
            AndroidUtilities.cancelRunOnUIThread(timeout)
            if (requestId != 0) connections.cancelRequest(requestId, true)
        }

        private fun finish(ok: Boolean) {
            if (attempts[account] !== this) return
            attempts.remove(account)
            AndroidUtilities.cancelRunOnUIThread(timeout)
            done(ok)
        }

        fun start() {
            AndroidUtilities.runOnUIThread(timeout, 35000L)
            val request = TLRPC.TL_contacts_resolveUsername().apply { username = login.username }
            requestId = connections.sendRequest(request) { response, _ ->
                val resolved = response as? TLRPC.TL_contacts_resolvedPeer
                val bot = resolved?.users?.firstOrNull { it.id == login.botId && it.bot && !it.deleted }
                AndroidUtilities.runOnUIThread {
                    if (!valid() || bot == null || resolved?.peer?.user_id != login.botId) finish(false)
                    else requestProof(bot)
                }
            }
        }

        private fun requestProof(user: TLRPC.User) {
            // Bind the signed start_param to an independent, single-use verifier. Only its digest goes to Telegram.
            val random = ByteArray(32).also(Utilities.random::nextBytes)
            val verifier = Utilities.bytesToHex(random).lowercase()
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            val request = TLRPC.TL_messages_requestMainWebView().apply {
                bot = MessagesController.getInstance(account).getInputUser(user)
                peer = MessagesController.getInputPeer(user)
                platform = "android"
                flags = 2
                start_param = Utilities.bytesToHex(digest).lowercase()
            }
            requestId = connections.sendRequest(request) { response, _ ->
                val raw = (response as? TLRPC.TL_webViewResultUrl)?.url
                AndroidUtilities.runOnUIThread {
                    val proof = raw?.let { signedData(it) }
                    if (!valid() || proof == null) finish(false)
                    else exchange(verifier, proof)
                }
            }
        }

        private fun exchange(verifier: String, proof: String) {
            requestId = 0
            val payload = JSONObject().put("user_id", login.uid.toString())
                .put("verifier", verifier).put("init_data", proof)
            CosmeticsApi.request("POST", "/v1/session", payload, allowed = {
                !cancelled && selected(account, login.uid)
            }) { result ->
                val token = result.json.optString("token")
                val expires = result.json.optLong("expires_at")
                if (!result.ok || !tokenPattern.matches(token)) return@request finish(false)
                if (!valid() || result.json.optString("user_id") != login.uid.toString() || expires <= now()) {
                    revoke(token)
                    return@request finish(false)
                }
                sessions.put(account, Session(login.uid, token, expires, result.json.optString("tier") == "pro"))
                    ?.invalidate()
                finish(true)
            }
        }
    }

    private fun signedData(raw: String): String? {
        if (raw.length > 32768) return null
        val uri = Uri.parse(raw)
        val origin = Uri.parse(CosmeticsApi.origin)
        if (uri.scheme != "https" || uri.encodedAuthority != origin.encodedAuthority ||
            uri.encodedPath != "/v1/telegram" || uri.encodedFragment.isNullOrEmpty()) return null
        val query = Uri.Builder().scheme("https").authority("localhost").encodedQuery(uri.encodedFragment).build()
        return query.getQueryParameters("tgWebAppData").singleOrNull()?.takeIf { it.isNotBlank() && it.length <= 12288 }
    }

    fun request(account: Int, method: String, path: String, body: JSONObject?, done: (CosmeticsApi.Response) -> Unit) {
        val current = session(account) ?: return done(CosmeticsApi.Response(401))
        CosmeticsApi.request(method, path, body, token = current.token, allowed = {
            !current.revoked && current.expiresAt > now() && selected(account, current.uid)
        }) { result ->
            if (sessions[account] !== current || !selected(account, current.uid)) {
                done(CosmeticsApi.Response(401))
            } else {
                val entitlement = result.json.optJSONObject("entitlement")
                if (result.ok) {
                    val returnedUid = when (path) {
                        "/v1/session" -> result.json.optString("user_id")
                        "/v1/verify-support" -> entitlement?.optString("user_id")
                        "/v1/cosmetics/me" -> result.json.optJSONObject("cosmetics")?.optString("uid")
                        else -> null
                    }
                    if (returnedUid != current.uid.toString()) {
                        close(account)
                        return@request done(CosmeticsApi.Response(401))
                    }
                }
                when {
                    result.code == 401 -> {
                        current.revoked = true
                        sessions.remove(account)
                    }
                    result.code == 403 -> current.pro = false
                    result.ok && result.json.has("tier") -> current.pro = result.json.optString("tier") == "pro"
                    result.ok && entitlement?.optString("tier") == "pro" -> current.pro = true
                }
                done(result)
            }
        }
    }
}
