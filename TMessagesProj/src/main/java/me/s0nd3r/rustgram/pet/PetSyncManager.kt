package me.s0nd3r.rustgram.pet

import android.os.SystemClock
import android.util.LruCache
import me.s0nd3r.rustgram.presence.RustPresenceSync
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.DispatchQueue
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Single client synchronization manager for Pixel Pets backed by the existing
 * RustGram Cloudflare Worker (`rustgram-sync`).
 *
 * Guarantees:
 * - Account-scoped selection (belongs to Telegram user_id, never leaks across accounts).
 * - Immediate local persistence before network sync (offline-safe).
 * - Debounced PUT /pets/me with optimistic concurrency version control and 409 recovery.
 * - RAM LRU + disk cache with ETag/304, 5-minute fresh TTL, 24-hour stale fallback.
 * - Generation checks and in-flight deduplication (never fires duplicate requests on bind()).
 */
object PetSyncManager {

    private const val FRESH_TTL_MS = 5 * 60 * 1000L
    private const val STALE_MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private const val DEBOUNCE_PUT_MS = 350L
    private const val MAX_CACHE_ENTRIES = 512
    private const val MAX_RESPONSE_BYTES = 128 * 1024
    private const val CACHE_FILE_NAME = "rg_pets_cache_v1.json"

    private data class CacheEntry(
        val settings: UserPetSettings,
        val fetchedAtMs: Long,
        val etag: String? = null
    )

    private class HttpResult(val code: Int, val body: String?, val etag: String?)

    private val queue by lazy { DispatchQueue("RustPetsSync") }
    private val lock = Any()
    private val memCache = LruCache<Long, CacheEntry>(MAX_CACHE_ENTRIES)
    private val inFlightUsers = mutableSetOf<Long>()
    private val syncListeners = mutableListOf<(Long, PetSyncState, String?) -> Unit>()
    private val pendingPutRunnables = mutableMapOf<Long, Runnable>()
    private val putGeneration = mutableMapOf<Long, Long>()
    private var cacheOrigin: String = ""
    private var diskLoaded = false
    private var diskLoading = false
    private var diskSaveScheduled = false

    @Volatile private var lastSyncState: PetSyncState = PetSyncState.IDLE
    @Volatile private var lastSyncError: String? = null
    @Volatile private var lastSyncOwnerUid: Long = 0L

    private val saveDiskRunnable = Runnable {
        synchronized(lock) { diskSaveScheduled = false }
        saveDiskCache()
    }

    @JvmStatic
    fun getSyncState(): PetSyncState = lastSyncState

    @JvmStatic
    fun getLastSyncError(): String? = lastSyncError

    fun addSyncListener(listener: (Long, PetSyncState, String?) -> Unit) {
        synchronized(lock) { syncListeners.add(listener) }
    }

    fun removeSyncListener(listener: (Long, PetSyncState, String?) -> Unit) {
        synchronized(lock) { syncListeners.remove(listener) }
    }

    private fun emitSyncState(ownerUid: Long, state: PetSyncState, error: String? = null) {
        lastSyncOwnerUid = ownerUid
        lastSyncState = state
        lastSyncError = error
        val snapshot = synchronized(lock) { syncListeners.toList() }
        AndroidUtilities.runOnUIThread {
            snapshot.forEach { it(ownerUid, state, error) }
        }
    }

    private fun ensureOriginFresh() {
        val origin = RustPresenceSync.getWorkerUrl()
        synchronized(lock) {
            if (cacheOrigin != origin) {
                cacheOrigin = origin
                memCache.evictAll()
                inFlightUsers.clear()
                diskLoaded = false
            }
        }
    }

    /** Returns the active account's own selected pet definition synchronously (never null; Clawd fallback). */
    @JvmStatic
    fun getSelfPet(account: Int = UserConfig.selectedAccount): PetDefinition {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) return PetRegistry.defaultPet()
        val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
        return PetRegistry.getOrDefault(prefs.selectedPetId)
    }

    @JvmStatic
    fun getSelfPetSettings(account: Int = UserConfig.selectedAccount): UserPetSettings {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) return UserPetSettings.defaultFor(0L)
        val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
        return UserPetSettings(
            userId = uid,
            petId = PetRegistry.getOrDefault(prefs.selectedPetId).id,
            petEnabled = prefs.accountPetEnabled,
            updatedAt = prefs.petUpdatedAt,
            version = prefs.petServerVersion
        )
    }

    /** Zero-I/O cache lookup for draw/bind hot paths. Falls back to Clawd when absent. */
    @JvmStatic
    fun getCachedPetFast(userId: Long, account: Int = UserConfig.selectedAccount): PetDefinition {
        val settings = getCachedSettingsFast(userId, account) ?: return PetRegistry.defaultPet()
        return PetRegistry.getOrDefault(settings.petId)
    }

    @JvmStatic
    fun getCachedSettingsFast(userId: Long, account: Int = UserConfig.selectedAccount): UserPetSettings? {
        if (userId <= 0L) return null
        val selfUid = UserConfig.getInstance(account).clientUserId
        if (userId == selfUid && selfUid > 0L) {
            val prefs = CherrygramAppearanceConfig.forOwnerUid(selfUid)
            return UserPetSettings(
                userId = selfUid,
                petId = PetRegistry.getOrDefault(prefs.selectedPetId).id,
                petEnabled = prefs.accountPetEnabled,
                updatedAt = prefs.petUpdatedAt,
                version = prefs.petServerVersion
            )
        }
        ensureOriginFresh()
        val entry = synchronized(lock) { memCache.get(userId) } ?: return null
        val age = System.currentTimeMillis() - entry.fetchedAtMs
        if (age > STALE_MAX_AGE_MS) return null
        return entry.settings
    }

    /**
     * Persists a new pet choice locally for [account] immediately, then schedules
     * a debounced PUT /pets/me to Cloudflare Worker.
     */
    @JvmStatic
    fun selectPet(
        account: Int,
        petId: String,
        petEnabled: Boolean = CherrygramAppearanceConfig.forOwnerUid(
            UserConfig.getInstance(account).clientUserId.coerceAtLeast(1L)
        ).accountPetEnabled
    ): Boolean {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) return false
        val normalized = petId.trim().lowercase()
        if (!PetRegistry.isValidId(normalized)) return false

        val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
        val changed = prefs.selectedPetId != normalized || prefs.accountPetEnabled != petEnabled
        prefs.selectedPetId = normalized
        prefs.accountPetEnabled = petEnabled
        prefs.petSyncPending = true

        synchronized(lock) {
            memCache.put(
                uid,
                CacheEntry(
                    UserPetSettings(uid, normalized, petEnabled, prefs.petUpdatedAt, prefs.petServerVersion),
                    System.currentTimeMillis()
                )
            )
        }
        scheduleDiskSave()
        if (changed) {
            notifyUsersChanged(setOf(uid))
        }
        schedulePut(account, uid, normalized, petEnabled)
        return true
    }

    /** Retries pending local selection if previous sync failed or device was offline. */
    @JvmStatic
    fun flushPendingSync(account: Int = UserConfig.selectedAccount) {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) return
        val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
        if (!prefs.petSyncPending) {
            refreshSelfPetAsync(account, force = false)
            return
        }
        schedulePut(account, uid, PetRegistry.getOrDefault(prefs.selectedPetId).id, prefs.accountPetEnabled, delayMs = 0L)
    }

    private fun schedulePut(account: Int, uid: Long, petId: String, petEnabled: Boolean, delayMs: Long = DEBOUNCE_PUT_MS) {
        val origin = RustPresenceSync.getWorkerUrl()
        if (origin.isEmpty()) {
            emitSyncState(uid, PetSyncState.OFFLINE, "Worker URL not configured")
            return
        }
        val gen: Long
        val runnable: Runnable
        synchronized(lock) {
            pendingPutRunnables.remove(uid)?.let { AndroidUtilities.cancelRunOnUIThread(it) }
            gen = (putGeneration[uid] ?: 0L) + 1L
            putGeneration[uid] = gen
            emitSyncState(uid, PetSyncState.SAVING, null)
            runnable = Runnable {
                synchronized(lock) {
                    if (putGeneration[uid] != gen) return@Runnable
                    pendingPutRunnables.remove(uid)
                }
                executePut(account, uid, origin, petId, petEnabled, gen)
            }
            pendingPutRunnables[uid] = runnable
        }
        if (delayMs <= 0L) {
            runnable.run()
        } else {
            AndroidUtilities.runOnUIThread(runnable, delayMs)
        }
    }

    private fun isCurrentPut(account: Int, uid: Long, origin: String, gen: Long): Boolean {
        if (origin != RustPresenceSync.getWorkerUrl()) return false
        if (UserConfig.getInstance(account).clientUserId != uid) return false
        return synchronized(lock) { putGeneration[uid] == gen }
    }

    private fun executePut(account: Int, uid: Long, origin: String, petId: String, petEnabled: Boolean, gen: Long) {
        emitSyncState(uid, PetSyncState.SYNCING, null)
        queue.postRunnable {
            if (!isCurrentPut(account, uid, origin, gen)) return@postRunnable
            val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
            val baseVersion = if (prefs.petSyncedOrigin == origin) prefs.petServerVersion else 0
            val payload = JSONObject()
                .put("pet_id", petId)
                .put("pet_enabled", petEnabled)
                .put("base_version", baseVersion)
                .toString()

            val res = authedRequest(uid, origin, "PUT", "/pets/me", payload) {
                isCurrentPut(account, uid, origin, gen)
            }
            if (!isCurrentPut(account, uid, origin, gen)) return@postRunnable

            if (res == null) {
                emitSyncState(uid, PetSyncState.OFFLINE, null)
                return@postRunnable
            }
            if (res.code == 409 && !res.body.isNullOrEmpty()) {
                // Version conflict from another device: retry once against authoritative server version.
                val serverPet = parseEnvelopePet(res.body, uid)
                if (serverPet != null) {
                    val retryBody = JSONObject()
                        .put("pet_id", petId)
                        .put("pet_enabled", petEnabled)
                        .put("base_version", serverPet.version)
                        .toString()
                    val retryRes = authedRequest(uid, origin, "PUT", "/pets/me", retryBody) {
                        isCurrentPut(account, uid, origin, gen)
                    }
                    if (!isCurrentPut(account, uid, origin, gen)) return@postRunnable
                    handlePutResponse(uid, origin, retryRes)
                    return@postRunnable
                }
            }
            handlePutResponse(uid, origin, res)
        }
    }

    private fun handlePutResponse(uid: Long, origin: String, res: HttpResult?) {
        if (res == null) {
            emitSyncState(uid, PetSyncState.OFFLINE, null)
            return
        }
        if (res.code !in 200..299 || res.body.isNullOrEmpty()) {
            val state = if (res.code == 0) PetSyncState.OFFLINE else PetSyncState.ERROR
            val err = if (res.code > 0) "HTTP ${res.code}" else null
            emitSyncState(uid, state, err)
            return
        }
        val saved = parseEnvelopePet(res.body, uid)
        if (saved == null) {
            emitSyncState(uid, PetSyncState.ERROR, "Invalid response")
            return
        }
        val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
        prefs.selectedPetId = saved.petId
        prefs.accountPetEnabled = saved.petEnabled
        prefs.petServerVersion = saved.version
        prefs.petUpdatedAt = saved.updatedAt
        prefs.petSyncedOrigin = origin
        prefs.petSyncPending = false

        synchronized(lock) {
            memCache.put(uid, CacheEntry(saved, System.currentTimeMillis(), res.etag))
        }
        scheduleDiskSave()
        notifyUsersChanged(setOf(uid))
        emitSyncState(uid, PetSyncState.SYNCED, null)
    }

    /** Pulls the current account's authoritative pet settings (e.g. changes made on another device). */
    @JvmStatic
    fun refreshSelfPetAsync(account: Int = UserConfig.selectedAccount, force: Boolean = false) {
        val uid = UserConfig.getInstance(account).clientUserId
        val origin = RustPresenceSync.getWorkerUrl()
        if (uid <= 0L || origin.isEmpty()) return
        ensureOriginFresh()
        loadDiskCacheIfNeeded()

        val prefs = CherrygramAppearanceConfig.forOwnerUid(uid)
        if (prefs.petSyncPending) {
            // Never overwrite an unsynced local choice with stale server state.
            return
        }
        synchronized(lock) {
            val cached = memCache.get(uid)
            if (!force && cached != null && System.currentTimeMillis() - cached.fetchedAtMs < FRESH_TTL_MS &&
                prefs.petSyncedOrigin == origin
            ) {
                return
            }
            if (!inFlightUsers.add(uid)) return
        }

        queue.postRunnable {
            try {
                if (origin != RustPresenceSync.getWorkerUrl() || UserConfig.getInstance(account).clientUserId != uid) return@postRunnable
                if (prefs.petSyncPending) return@postRunnable
                val res = authedRequest(uid, origin, "GET", "/pets/me", null) {
                    origin == RustPresenceSync.getWorkerUrl() && UserConfig.getInstance(account).clientUserId == uid && !prefs.petSyncPending
                } ?: return@postRunnable
                if (res.code !in 200..299 || res.body.isNullOrEmpty()) return@postRunnable
                val remote = parseEnvelopePet(res.body, uid) ?: return@postRunnable
                if (prefs.petSyncPending) return@postRunnable
                val changed = prefs.selectedPetId != remote.petId || prefs.accountPetEnabled != remote.petEnabled
                if (remote.version > 0) {
                    prefs.selectedPetId = remote.petId
                    prefs.accountPetEnabled = remote.petEnabled
                    prefs.petServerVersion = remote.version
                    prefs.petUpdatedAt = remote.updatedAt
                    prefs.petSyncedOrigin = origin
                }
                synchronized(lock) {
                    memCache.put(uid, CacheEntry(remote, System.currentTimeMillis(), res.etag))
                }
                scheduleDiskSave()
                if (changed) notifyUsersChanged(setOf(uid))
                emitSyncState(uid, PetSyncState.SYNCED, null)
            } finally {
                synchronized(lock) { inFlightUsers.remove(uid) }
            }
        }
    }

    /**
     * Fetches a peer's public pet settings with TTL caching and ETag/304 support.
     * Callback is always delivered on the UI thread with the best available record (cached or Clawd default).
     */
    @JvmStatic
    @JvmOverloads
    fun fetchUserPetAsync(
        userId: Long,
        force: Boolean = false,
        callback: ((UserPetSettings) -> Unit)? = null
    ) {
        if (userId <= 0L) {
            callback?.let { cb -> AndroidUtilities.runOnUIThread { cb(UserPetSettings.defaultFor(0L)) } }
            return
        }
        val account = UserConfig.selectedAccount
        if (userId == UserConfig.getInstance(account).clientUserId) {
            val own = getSelfPetSettings(account)
            callback?.let { cb -> AndroidUtilities.runOnUIThread { cb(own) } }
            refreshSelfPetAsync(account, force)
            return
        }

        ensureOriginFresh()
        loadDiskCacheIfNeeded()
        val origin = RustPresenceSync.getWorkerUrl()
        val now = System.currentTimeMillis()
        val cachedEntry = synchronized(lock) { memCache.get(userId) }

        if (cachedEntry != null && !force && (now - cachedEntry.fetchedAtMs) in 0 until FRESH_TTL_MS) {
            callback?.let { cb -> AndroidUtilities.runOnUIThread { cb(cachedEntry.settings) } }
            return
        }
        if (origin.isEmpty()) {
            val fallback = cachedEntry?.settings ?: UserPetSettings.defaultFor(userId)
            callback?.let { cb -> AndroidUtilities.runOnUIThread { cb(fallback) } }
            return
        }

        val shouldStart = synchronized(lock) { inFlightUsers.add(userId) }
        if (!shouldStart) {
            callback?.let { cb ->
                AndroidUtilities.runOnUIThread { cb(cachedEntry?.settings ?: UserPetSettings.defaultFor(userId)) }
            }
            return
        }

        queue.postRunnable {
            var delivered: UserPetSettings = cachedEntry?.settings ?: UserPetSettings.defaultFor(userId)
            var changed = false
            try {
                if (origin != RustPresenceSync.getWorkerUrl()) return@postRunnable
                val headers = if (cachedEntry?.etag != null && !force) {
                    mapOf("If-None-Match" to cachedEntry.etag)
                } else emptyMap()
                val res = rawHttp(origin, "GET", "/pets/users/$userId", null, null, headers)
                if (res != null) {
                    if (res.code == 304 && cachedEntry != null) {
                        synchronized(lock) {
                            memCache.put(userId, cachedEntry.copy(fetchedAtMs = System.currentTimeMillis()))
                        }
                        delivered = cachedEntry.settings
                    } else if (res.code in 200..299 && !res.body.isNullOrEmpty()) {
                        val parsed = parseEnvelopePet(res.body, userId)
                        if (parsed != null) {
                            changed = cachedEntry == null ||
                                cachedEntry.settings.petId != parsed.petId ||
                                cachedEntry.settings.petEnabled != parsed.petEnabled ||
                                cachedEntry.settings.version != parsed.version
                            synchronized(lock) {
                                memCache.put(userId, CacheEntry(parsed, System.currentTimeMillis(), res.etag))
                            }
                            scheduleDiskSave()
                            delivered = parsed
                        }
                    }
                }
            } finally {
                synchronized(lock) { inFlightUsers.remove(userId) }
            }
            if (changed) notifyUsersChanged(setOf(userId))
            callback?.let { cb -> AndroidUtilities.runOnUIThread { cb(delivered) } }
        }
    }

    /** Batch-fetches pet settings for up to 100 peer user IDs (e.g. dialogs list or group participants). */
    @JvmStatic
    fun fetchUsersBatchAsync(userIds: Collection<Long>) {
        if (userIds.isEmpty()) return
        ensureOriginFresh()
        loadDiskCacheIfNeeded()
        val origin = RustPresenceSync.getWorkerUrl()
        if (origin.isEmpty()) return
        val now = System.currentTimeMillis()
        val toFetch = ArrayList<Long>()
        synchronized(lock) {
            for (id in userIds) {
                if (id <= 0L || id in inFlightUsers) continue
                val cached = memCache.get(id)
                if (cached != null && (now - cached.fetchedAtMs) in 0 until FRESH_TTL_MS) continue
                toFetch.add(id)
                inFlightUsers.add(id)
                if (toFetch.size >= 100) break
            }
        }
        if (toFetch.isEmpty()) return
        queue.postRunnable {
            val changed = mutableSetOf<Long>()
            try {
                if (origin != RustPresenceSync.getWorkerUrl()) return@postRunnable
                val body = JSONObject().put("user_ids", JSONArray(toFetch.map { it.toString() })).toString()
                val res = rawHttp(origin, "POST", "/pets/batch", body, null, emptyMap())
                if (res != null && res.code in 200..299 && !res.body.isNullOrEmpty()) {
                    val items = JSONObject(res.body).optJSONObject("items")
                    if (items != null) {
                        val received = System.currentTimeMillis()
                        for (id in toFetch) {
                            val obj = items.optJSONObject(id.toString()) ?: continue
                            val parsed = parsePetObject(obj, id) ?: continue
                            val prev = synchronized(lock) {
                                val old = memCache.get(id)
                                memCache.put(id, CacheEntry(parsed, received, old?.etag))
                                old
                            }
                            if (prev == null || prev.settings.petId != parsed.petId ||
                                prev.settings.petEnabled != parsed.petEnabled
                            ) {
                                changed.add(id)
                            }
                        }
                        if (changed.isNotEmpty()) scheduleDiskSave()
                    }
                }
            } catch (_: Throwable) {
                // Keep cached records untouched during transient outages.
            } finally {
                synchronized(lock) { inFlightUsers.removeAll(toFetch.toSet()) }
            }
            if (changed.isNotEmpty()) notifyUsersChanged(changed)
        }
    }

    /** Called by RustPresenceSync when /v1/profile/:id already returned an embedded pet object. */
    @JvmStatic
    fun ingestEmbeddedPet(userId: Long, obj: JSONObject?) {
        if (userId <= 0L || obj == null) return
        val selfUid = UserConfig.getInstance(UserConfig.selectedAccount).clientUserId
        if (userId == selfUid && CherrygramAppearanceConfig.forOwnerUid(selfUid).petSyncPending) return
        ensureOriginFresh()
        val parsed = parsePetObject(obj, userId) ?: return
        val changed = synchronized(lock) {
            val prev = memCache.get(userId)
            if (prev != null && prev.settings.version > parsed.version) return
            memCache.put(userId, CacheEntry(parsed, System.currentTimeMillis(), prev?.etag))
            prev == null || prev.settings.petId != parsed.petId || prev.settings.petEnabled != parsed.petEnabled
        }
        if (changed) {
            scheduleDiskSave()
            notifyUsersChanged(setOf(userId))
        }
    }

    private fun notifyUsersChanged(userIds: Set<Long>) {
        AndroidUtilities.runOnUIThread {
            NotificationCenter.getGlobalInstance()
                .postNotificationName(NotificationCenter.rustGramPetsUpdated, userIds)
        }
    }

    private fun authedRequest(
        ownerUid: Long,
        origin: String,
        method: String,
        path: String,
        bodyJson: String?,
        stillAllowed: () -> Boolean
    ): HttpResult? {
        if (!stillAllowed()) return null
        val token = RustPresenceSync.ensureSessionTokenForOwnerBlocking(ownerUid, origin) ?: return null
        if (!stillAllowed()) return null
        val res = rawHttp(origin, method, path, bodyJson, token, emptyMap()) ?: return null
        if (res.code != 401) return res
        if (!stillAllowed()) return null
        RustPresenceSync.invalidateSessionTokenForOwner(ownerUid, origin, token)
        val fresh = RustPresenceSync.ensureSessionTokenForOwnerBlocking(ownerUid, origin) ?: return res
        if (fresh == token || !stillAllowed()) return res
        return rawHttp(origin, method, path, bodyJson, fresh, emptyMap())
    }

    private fun rawHttp(
        origin: String,
        method: String,
        path: String,
        bodyJson: String?,
        bearer: String?,
        extraHeaders: Map<String, String>
    ): HttpResult? {
        var conn: HttpURLConnection? = null
        return try {
            val c = URL("$origin$path").openConnection() as HttpURLConnection
            conn = c
            c.requestMethod = method
            c.connectTimeout = 5000
            c.readTimeout = 8000
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "RustGram-Android")
            if (!bearer.isNullOrEmpty()) c.setRequestProperty("Authorization", "Bearer $bearer")
            for ((k, v) in extraHeaders) c.setRequestProperty(k, v)
            if (bodyJson != null) {
                val bytes = bodyJson.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            if (code == 304) return HttpResult(304, null, c.getHeaderField("ETag"))
            if (code in 300..399) return HttpResult(code, null, null)
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            if (stream == null) return HttpResult(code, null, c.getHeaderField("ETag"))
            val out = ByteArrayOutputStream()
            val deadline = SystemClock.elapsedRealtime() + 8000L
            stream.use { input ->
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_RESPONSE_BYTES || SystemClock.elapsedRealtime() > deadline) {
                        return HttpResult(code, null, null)
                    }
                    out.write(buf, 0, n)
                }
            }
            val etag = c.getHeaderField("ETag")?.takeIf { it.length <= 128 && it.all { ch -> ch in ' '..'~' } }
            HttpResult(code, out.toString("UTF-8"), etag)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    internal fun parseEnvelopePet(jsonStr: String, expectedUid: Long): UserPetSettings? {
        return try {
            val root = JSONObject(jsonStr)
            val obj = root.optJSONObject("pet") ?: return null
            parsePetObject(obj, expectedUid)
        } catch (_: Throwable) {
            null
        }
    }

    internal fun parsePetObject(obj: JSONObject, expectedUid: Long): UserPetSettings? {
        val rawUid = obj.optString("user_id", "")
        if (rawUid.isNotEmpty() && rawUid != expectedUid.toString()) return null
        val petId = obj.optString("pet_id", PetRegistry.DEFAULT_PET_ID).trim().lowercase()
        val safeId = if (PetRegistry.isValidId(petId)) petId else PetRegistry.DEFAULT_PET_ID
        val enabled = obj.optBoolean("pet_enabled", true)
        val updatedAt = obj.optLong("updated_at", 0L).coerceAtLeast(0L)
        val version = obj.optInt("version", 0).coerceAtLeast(0)
        return UserPetSettings(expectedUid, safeId, enabled, updatedAt, version)
    }

    private fun loadDiskCacheIfNeeded() {
        val shouldLoad: Boolean
        synchronized(lock) {
            if (diskLoaded || diskLoading) return
            diskLoading = true
            shouldLoad = true
        }
        if (!shouldLoad) return
        val origin = RustPresenceSync.getWorkerUrl()
        queue.postRunnable {
            val loaded = mutableListOf<Pair<Long, CacheEntry>>()
            try {
                val file = File(ApplicationLoader.applicationContext.filesDir, CACHE_FILE_NAME)
                if (file.exists() && file.length() in 2..256 * 1024L) {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    if (root.optString("origin") == origin) {
                        val items = root.optJSONObject("items")
                        val now = System.currentTimeMillis()
                        if (items != null) {
                            val keys = items.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val uid = k.toLongOrNull() ?: continue
                                val entryObj = items.optJSONObject(k) ?: continue
                                val fetchedAt = entryObj.optLong("fetched_at", 0L)
                                if (now - fetchedAt > STALE_MAX_AGE_MS) continue
                                val pet = parsePetObject(entryObj, uid) ?: continue
                                val etag = entryObj.optString("etag", "").takeIf { it.isNotEmpty() }
                                loaded.add(uid to CacheEntry(pet, fetchedAt, etag))
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Corrupt cache is ignored cleanly.
            }
            val changed = mutableSetOf<Long>()
            synchronized(lock) {
                diskLoading = false
                diskLoaded = true
                if (cacheOrigin == origin) {
                    for ((uid, entry) in loaded) {
                        if (memCache.get(uid) == null) {
                            memCache.put(uid, entry)
                            changed.add(uid)
                        }
                    }
                }
            }
            if (changed.isNotEmpty()) notifyUsersChanged(changed)
        }
    }

    private fun scheduleDiskSave() {
        synchronized(lock) {
            if (diskSaveScheduled) return
            diskSaveScheduled = true
        }
        AndroidUtilities.runOnUIThread(saveDiskRunnable, 1200L)
    }

    private fun saveDiskCache() {
        val origin = RustPresenceSync.getWorkerUrl()
        val snapshot = synchronized(lock) { memCache.snapshot() }
        queue.postRunnable {
            try {
                val items = JSONObject()
                for ((uid, entry) in snapshot) {
                    val o = JSONObject()
                        .put("user_id", uid.toString())
                        .put("pet_id", entry.settings.petId)
                        .put("pet_enabled", entry.settings.petEnabled)
                        .put("updated_at", entry.settings.updatedAt)
                        .put("version", entry.settings.version)
                        .put("fetched_at", entry.fetchedAtMs)
                    if (!entry.etag.isNullOrEmpty()) o.put("etag", entry.etag)
                    items.put(uid.toString(), o)
                }
                val root = JSONObject().put("origin", origin).put("items", items)
                val dir = ApplicationLoader.applicationContext.filesDir
                val tmp = File(dir, "$CACHE_FILE_NAME.tmp")
                val target = File(dir, CACHE_FILE_NAME)
                tmp.writeText(root.toString(), Charsets.UTF_8)
                tmp.renameTo(target)
            } catch (_: Throwable) {
                // Non-fatal cache write failure.
            }
        }
    }
}
