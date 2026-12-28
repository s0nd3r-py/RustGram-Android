package me.s0nd3r.rustgram.cosmetics

import android.os.SystemClock
import android.util.LongSparseArray
import android.util.LruCache
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import me.s0nd3r.rustgram.features.RustControlCenterConfig
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/** UI-thread scheduler. Rendering threads read immutable primitive-key snapshots only. */
object RustCosmeticsManager {
    private const val MAX_BATCH = 100
    private const val FETCH_TTL = 15 * 60 * 1000L
    private const val ABSENT_TTL = 5 * 60 * 1000L
    private val ramCache = LruCache<Long, CacheEntry>(CosmeticsStore.CAPACITY)
    // Scrolling a large public chat should not evict every published style or
    // rewrite the disk cache just because most participants have no profile.
    private val absent = LruCache<Long, CacheEntry>(CosmeticsStore.CAPACITY)
    private fun cached(id: Long) = ramCache.get(id) ?: absent.get(id)
    private val local = mutableMapOf<Long, CacheEntry>()
    private val owners = mutableMapOf<Int, Long>()
    private val pending = linkedSetOf<Long>()
    private val inFlight = mutableSetOf<Long>()
    private val publishing = mutableSetOf<Long>()
    private var retryAt = 0L
    private var diskLoading = false
    private var diskReady = false
    private var scheduled = false
    private var saveScheduled = false
    private val saveSnapshot = Runnable {
        saveScheduled = false
        CosmeticsStore.save(ramCache.snapshot())
    }

    // Drafts are local to their account. Other accounts on this device must still
    // see the published version, including when the server has no such entry.
    private class VisibleCache(val published: LongSparseArray<CacheEntry> = LongSparseArray()) {
        val drafts = arrayOfNulls<CacheEntry>(UserConfig.MAX_ACCOUNT_COUNT)

        fun lookup(uid: Long, account: Int): CacheEntry? {
            val own = drafts.getOrNull(account)
            return if (own?.data?.uid == uid) own else published[uid]
        }
    }

    @Volatile private var visibleCache = VisibleCache()
    // A paused list misses notifications. Keep only a small history of changed IDs so
    // returning to a chat does not normally rebind unrelated messages or media.
    private val recentChanges = java.util.ArrayDeque<Set<Long>>(8)
    private var revision = 0L
    @JvmStatic fun currentRevision() = revision

    /** UI thread only. Null means the viewport was absent for longer than our history. */
    @JvmStatic
    fun changesSince(previous: Long): Set<Long>? {
        val count = revision - previous
        if (count == 0L) return emptySet()
        if (count !in 1L..recentChanges.size.toLong()) return null
        if (count == 1L) return recentChanges.peekLast()
        val changed = mutableSetOf<Long>()
        val iterator = recentChanges.descendingIterator()
        repeat(count.toInt()) { changed.addAll(iterator.next()) }
        return changed
    }
    var currentCatalog: CosmeticsCatalog = CosmeticsDefaults.catalog
        private set
    private var catalogTime = 0L
    private var catalogEtag: String? = null
    private val catalogCallbacks = mutableListOf<(Boolean) -> Unit>()
    private val onLogout = NotificationCenter.NotificationCenterDelegate { _, account, _ -> clearAccount(account) }

    @JvmStatic fun isEnabled() = CosmeticsApi.enabled && !RustControlCenterConfig.isVanillaMode()
    @JvmStatic fun isSyncEnabled() = (CosmeticsApi.enabled || me.s0nd3r.rustgram.presence.RustPresenceSync.getWorkerUrl().isNotEmpty()) && !RustControlCenterConfig.isVanillaMode()
    @JvmStatic fun isSelfPro(account: Int) = CosmeticsSession.pro(account)
    @JvmStatic fun hasDraft(account: Int) = local.containsKey(owner(account))
    @JvmStatic @JvmOverloads
    fun getCachedFast(userId: Long, account: Int = UserConfig.selectedAccount): UserCosmetics? {
        val data = visibleCache.lookup(userId, account)?.data ?: return null
        return if (RustControlCenterConfig.isVanillaMode()) null else data
    }

    @JvmStatic
    fun getCachedShapeId(userId: Long, account: Int): Int {
        val shape = visibleCache.lookup(userId, account)?.shapeId ?: return -1
        return if (shape < 0 || RustControlCenterConfig.isVanillaMode()) -1 else shape
    }

    private fun owner(account: Int) = UserConfig.getInstance(account).clientUserId

    @JvmStatic
    fun getSelfCosmetics(account: Int): UserCosmetics {
        val uid = owner(account)
        getCachedFast(uid, account)?.let { return it }
        val shape = RustAvatarShapeHelper.shapeKeyFromId(CherrygramAppearanceConfig.avatarShape)
        return UserCosmetics(uid = uid, avatarShape = shape)
    }

    /** Called on entry to a screen, never from a cell, binder or draw callback. */
    @JvmStatic
    fun prepareAccount(account: Int) {
        if (RustControlCenterConfig.isVanillaMode()) return
        val uid = owner(account)
        if (owners[account] != uid) {
            if (owners.containsKey(account)) clearAccount(account)
            if (uid <= 0) return
            owners[account] = uid
            NotificationCenter.getInstance(account).addObserver(onLogout, NotificationCenter.appDidLogout)
            CherrygramAppearanceConfig.forOwnerUid(uid).localCosmetics()?.let {
                local[uid] = CacheEntry(it, 0)
                publishCache(localOnly = true)
            }
        }
        if (uid > 0 && isSyncEnabled()) requestUsersBatch(listOf(uid))
    }

    private fun clearAccount(account: Int) {
        NotificationCenter.getInstance(account).removeObserver(onLogout, NotificationCenter.appDidLogout)
        CosmeticsSession.close(account)
        val uid = owners.remove(account) ?: return
        if (local.remove(uid) != null) publishCache(localOnly = true)
    }

    private fun publishCache(localOnly: Boolean = false) {
        val old = visibleCache
        val published = if (localOnly) old.published else {
            val snapshot = ramCache.snapshot()
            LongSparseArray<CacheEntry>(snapshot.size).also { result ->
                for ((uid, entry) in snapshot) if (entry.data != null) result.put(uid, entry)
            }
        }
        val next = VisibleCache(published)
        for ((account, uid) in owners) next.drafts[account] = local[uid]
        visibleCache = next
        val changed = mutableSetOf<Long>()
        if (!localOnly) {
            for (i in 0 until old.published.size()) {
                val id = old.published.keyAt(i)
                if (old.published.valueAt(i).data?.sameSelection(published[id]?.data) != true) changed.add(id)
            }
            for (i in 0 until published.size()) {
                if (old.published.indexOfKey(published.keyAt(i)) < 0) changed.add(published.keyAt(i))
            }
        }
        for (i in next.drafts.indices) {
            val before = old.drafts[i]?.data
            val after = next.drafts[i]?.data
            if (before != after) {
                before?.let { changed.add(it.uid) }
                after?.let { changed.add(it.uid) }
            }
        }
        if (changed.isEmpty()) return
        notifyChanges(changed)
        val requested = changed.mapNotNullTo(mutableSetOf()) { published[it]?.data?.font }
        next.drafts.forEach { it?.data?.let { draft -> if (draft.uid in changed) requested.add(draft.font) } }
        RustNameStyleHelper.preload(requested) { fonts ->
            val current = visibleCache
            val ready = mutableSetOf<Long>()
            fun collect(entry: CacheEntry?) {
                val data = entry?.data ?: return
                if (data.font in fonts) ready.add(data.uid)
            }
            for (i in 0 until current.published.size()) collect(current.published.valueAt(i))
            current.drafts.forEach { collect(it) }
            if (ready.isNotEmpty()) notifyChanges(ready)
        }
    }

    private fun notifyChanges(changed: Set<Long>) {
        if (recentChanges.size == 8) recentChanges.removeFirst()
        recentChanges.addLast(changed)
        revision++
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.rustGramCosmeticsUpdated, changed)
    }

    /** Touch LRU order at viewport boundaries. No disk reads on the caller's thread. */
    @JvmStatic
    fun requestUsersBatch(userIds: Collection<Long>) {
        if (!isSyncEnabled() || userIds.isEmpty()) return
        val now = System.currentTimeMillis()
        for (id in userIds) {
            if (id !in 1L until (1L shl 52) || id in inFlight || fresh(cached(id), now)) continue
            if (pending.add(id) && pending.size > CosmeticsStore.CAPACITY) pending.remove(pending.first())
        }
        if (!diskReady && !diskLoading) {
            diskLoading = true
            CosmeticsStore.load { entries ->
                diskLoading = false
                diskReady = true
                for ((uid, entry) in entries) if (ramCache.get(uid) == null) ramCache.put(uid, entry)
                if (entries.isNotEmpty()) publishCache()
                schedule()
            }
        }
        schedule()
    }

    private fun fresh(entry: CacheEntry?, now: Long): Boolean {
        if (entry == null) return false
        val ttl = if (entry.data == null) ABSENT_TTL else FETCH_TTL
        return now - entry.fetchedAt in 0 until ttl
    }

    private fun schedule() {
        if (!diskReady || scheduled || pending.isEmpty() || inFlight.isNotEmpty()) return
        scheduled = true
        AndroidUtilities.runOnUIThread({
            scheduled = false
            flush()
        }, maxOf(120L, retryAt - SystemClock.elapsedRealtime()))
    }

    private fun flush() {
        if (!isSyncEnabled()) {
            pending.clear()
            return
        }
        val before = linkedMapOf<Long, CacheEntry?>()
        val now = System.currentTimeMillis()
        val iterator = pending.iterator()
        while (iterator.hasNext() && before.size < MAX_BATCH) {
            val id = iterator.next()
            iterator.remove()
            val previous = cached(id)
            if (!fresh(previous, now)) before[id] = previous
        }
        if (before.isEmpty()) return
        inFlight.addAll(before.keys)
        val deliver: (Boolean, JSONObject?) -> Unit = { ok, items ->
            inFlight.clear()
            val received = System.currentTimeMillis()
            var publishedDirty = false
            var refreshDiskTimestamp = false
            if (!ok || items == null) {
                // Do not turn outages into cached negative entries or keep retrying off-screen.
                retryAt = SystemClock.elapsedRealtime() + 15000
                for ((id, entry) in before) {
                    if (entry?.data != null && ramCache.get(id) === entry && received - entry.fetchedAt > CosmeticsStore.MAX_AGE) {
                        ramCache.remove(id)
                        publishedDirty = true
                    }
                }
            } else {
                for ((id, previous) in before) {
                    // A PUT may have completed while this batch was in flight.
                    if (cached(id) !== previous) continue
                    val key = id.toString()
                    val data = if (!items.has(key)) null else {
                        val obj = items.optJSONObject(key) ?: continue
                        CosmeticsStore.parse(id, obj) ?: continue
                    }
                    if (data != null) {
                        refreshDiskTimestamp = true
                        if (previous?.data != data) publishedDirty = true
                        absent.remove(id)
                        ramCache.put(id, CacheEntry(data, received))
                    } else {
                        if (ramCache.remove(id) != null) publishedDirty = true
                        absent.put(id, CacheEntry(null, received))
                    }
                }
            }
            // Absences are RAM-only. A typical batch of non-RustGram peers must not
            // copy the complete LRU, write a JSON file or invalidate message cells.
            if (publishedDirty || refreshDiskTimestamp) saveLater()
            if (publishedDirty) publishCache()
            schedule()
        }
        if (CosmeticsApi.enabled) {
            val body = JSONObject().put("user_ids", JSONArray(before.keys))
            CosmeticsApi.request("POST", "/v1/cosmetics/batch", body, allowed = ::isEnabled) { result ->
                deliver(result.ok, result.json.optJSONObject("items"))
            }
        } else {
            me.s0nd3r.rustgram.presence.RustPresenceSync.fetchCosmeticsBatchAsync(before.keys, deliver)
        }
    }

    private fun saveLater() {
        if (saveScheduled) return
        saveScheduled = true
        AndroidUtilities.runOnUIThread(saveSnapshot, 1000L)
    }

    @JvmStatic
    fun fetchCatalogAsync(callback: (CosmeticsCatalog) -> Unit) {
        queryCatalog(false) { callback(currentCatalog) }
    }

    /** Payment prompts require a current quote, even if a local catalog is still within its TTL. */
    @JvmStatic
    fun refreshCatalog(done: (Boolean) -> Unit) = queryCatalog(true, done)

    private fun queryCatalog(force: Boolean, done: (Boolean) -> Unit) {
        if (!isEnabled()) return done(false)
        if (!force && catalogTime != 0L && SystemClock.elapsedRealtime() - catalogTime < FETCH_TTL) {
            return done(true)
        }
        catalogCallbacks.add(done)
        if (catalogCallbacks.size > 1) return
        CosmeticsApi.request("GET", "/v1/catalog", etag = catalogEtag, allowed = ::isEnabled) { response ->
            var success = response.code == 304 && catalogEtag != null
            if (response.ok) CosmeticsStore.catalog(response.json)?.let {
                currentCatalog = it
                catalogEtag = response.etag
                success = true
            }
            if (success) catalogTime = SystemClock.elapsedRealtime()
            val callbacks = catalogCallbacks.toList()
            catalogCallbacks.clear()
            callbacks.forEach { it(success && isEnabled()) }
        }
    }

    /** Keep a local revision until a matching server acknowledgement arrives. */
    fun saveLocal(account: Int, data: UserCosmetics): Boolean {
        if (data.uid <= 0 || owner(account) != data.uid || owners[account] != data.uid) return false
        val draft = data.copy(updatedAt = 0)
        CherrygramAppearanceConfig.forOwnerUid(data.uid).saveLocalCosmetics(draft)
        local[data.uid] = CacheEntry(draft, 0)
        publishCache(localOnly = true)
        return true
    }

    /** Apply cosmetics restored from the user's sync worker without overriding an unsynced draft. */
    @JvmStatic
    fun applyRemoteBackup(data: UserCosmetics, acknowledgeDraft: UserCosmetics? = null) {
        if (data.uid <= 0 || data.updatedAt <= 0L) return
        val uid = data.uid
        val existingDraft = local[uid]
        val ackMatches = acknowledgeDraft != null && existingDraft != null && existingDraft.data?.sameSelection(acknowledgeDraft) == true
        if (existingDraft != null && !ackMatches) return
        val previous = ramCache.get(uid)?.data
        val changed = previous == null || !previous.sameSelection(data) || ackMatches
        absent.remove(uid)
        ramCache.put(uid, CacheEntry(data, System.currentTimeMillis()))
        if (ackMatches) {
            local.remove(uid)
            CherrygramAppearanceConfig.forOwnerUid(uid).saveLocalCosmetics(null)
        } else if (existingDraft == null) {
            // Keep a local mirror of the user's own restored style for instant cold start.
            if (owners.values.contains(uid)) {
                CherrygramAppearanceConfig.forOwnerUid(uid).saveLocalCosmetics(data)
            }
        }
        if (changed) {
            publishCache()
            saveLater()
        }
    }

    internal fun publish(account: Int, data: UserCosmetics, done: (Int) -> Unit) {
        val uid = owner(account)
        if (uid <= 0 || uid != data.uid || owners[account] != uid) return done(401)
        if (!publishing.add(uid)) return done(429)
        val previous = local[uid]
        CosmeticsSession.request(account, "PUT", "/v1/cosmetics/me", CosmeticsStore.selection(data)) { result ->
            publishing.remove(uid)
            if (uid != owner(account) || uid != owners[account]) return@request done(401)
            if (!result.ok) return@request done(if (result.code in 200..299) 0 else result.code)
            val saved = result.json.optJSONObject("cosmetics")?.let { CosmeticsStore.parse(uid, it) }
                ?: return@request done(0)
            // A stale or partial response is not an acknowledgement of this draft.
            if (!data.sameSelection(saved)) return@request done(0)
            absent.remove(uid)
            ramCache.put(uid, CacheEntry(saved, System.currentTimeMillis()))
            if (previous != null && previous === local[uid] && previous.data == data) {
                local.remove(uid)
                CherrygramAppearanceConfig.forOwnerUid(uid).saveLocalCosmetics(null)
            }
            publishCache()
            saveLater()
            done(200)
        }
    }

    internal fun verifySupport(account: Int, method: String, txRef: String, done: (Int, String) -> Unit) {
        val body = JSONObject().put("method", method)
        if (txRef.isNotEmpty()) body.put("tx_ref", txRef)
        CosmeticsSession.request(account, "POST", "/v1/verify-support", body) { result ->
            if (result.ok && result.json.optJSONObject("entitlement")?.optString("tier") == "pro") done(200, "")
            else done(if (result.code in 200..299) 0 else result.code, result.error)
        }
    }
}
