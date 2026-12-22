package me.s0nd3r.rustgram.cosmetics

import android.util.Log
import android.util.LruCache
import android.util.LongSparseArray
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import me.s0nd3r.rustgram.presence.RustPresenceSync
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 2-level cached, debounced-batching client for RustGram profile cosmetics.
 * - Never performs network I/O on onBindViewHolder / onDraw.
 * - Batches user ID lookups over a 120 ms window (max 100 IDs per request).
 * - Safe fallback to default Telegram name & circular avatar on any error/timeout.
 */
object RustCosmeticsManager {

    private const val TAG = "RustCosmetics"
    private const val CACHE_TTL_MS = 25L * 60L * 1000L // 25 min
    private const val BATCH_DEBOUNCE_MS = 120L
    private const val MAX_BATCH_IDS = 100
    private const val CONNECT_TIMEOUT_MS = 5000
    private const val READ_TIMEOUT_MS = 8000
    private const val DISK_CACHE_FILE = "rustgram_cosmetics_cache_v1.json"
    private const val DISK_CATALOG_FILE = "rustgram_cosmetics_catalog_v1.json"

    private data class CacheEntry(
        val data: UserCosmetics?,
        val fetchedAtMs: Long
    ) {
        val shapeId = if (data == null) -1 else RustAvatarShapeHelper.shapeIdFromKey(data.avatarShape)
    }

    private val ramCache = LruCache<Long, CacheEntry>(512)
    private val pendingLock = Any()
    private val pendingIds = LinkedHashSet<Long>()
    private val flushScheduled = AtomicBoolean(false)
    private val diskLoaded = AtomicBoolean(false)
    private val diskSaveScheduled = AtomicBoolean(false)
    private val uiRefreshScheduled = AtomicBoolean(false)

    // Only publish fully built snapshots. Primitive keys avoid boxing every avatar on every frame.
    @Volatile private var visibleCache = LongSparseArray<CacheEntry>()

    @Synchronized
    private fun publishCache() {
        val snapshot = ramCache.snapshot()
        val next = LongSparseArray<CacheEntry>(snapshot.size)
        for ((uid, entry) in snapshot) {
            if (entry.data != null) next.put(uid, entry)
        }
        visibleCache = next
    }

    @Volatile
    private var catalogEtag: String = ""

    @Volatile
    var currentCatalog: CosmeticsCatalog = CosmeticsDefaults.catalog
        private set

    @Volatile
    var selfEntitlement: EntitlementStatus = EntitlementStatus()
        private set

    @JvmStatic
    fun isSelfPro(): Boolean = selfEntitlement.isPro

    @JvmStatic
    fun getBaseUrl(): String {
        val custom = try {
            CherrygramAppearanceConfig.cosmeticsWorkerUrl.trim()
        } catch (_: Throwable) {
            ""
        }
        val base = custom.ifEmpty { RustPresenceSync.getWorkerUrl().trim() }
        return base.trimEnd('/')
    }

    /**
     * Bounded memory-only lookup for hot render paths (draw / bind). Never touches disk or network.
     */
    @JvmStatic
    fun getCachedFast(userId: Long): UserCosmetics? {
        if (userId <= 0L) return null
        ensureDiskLoadedAsync()
        return visibleCache[userId]?.data
    }

    /**
     * Returns synced avatar shape ID (RustAvatarShapeHelper.SHAPE_*) or -1 if none cached.
     * Safe for zero-alloc onDraw calls.
     */
    @JvmStatic
    fun getCachedShapeId(userId: Long): Int {
        if (userId <= 0L) return -1
        return visibleCache[userId]?.shapeId ?: -1
    }

    @JvmStatic
    fun getSelfCosmetics(account: Int): UserCosmetics {
        val uid = UserConfig.getInstance(account).clientUserId
        getCachedFast(uid)?.let { return it }
        val localShape = RustAvatarShapeHelper.shapeKeyFromId(CherrygramAppearanceConfig.avatarShape)
        return UserCosmetics(
            uid = uid,
            font = CherrygramAppearanceConfig.nicknameFontId,
            color = CherrygramAppearanceConfig.nicknameColor1,
            color2 = CherrygramAppearanceConfig.nicknameColor2,
            avatarShape = localShape,
            bannerEffect = CherrygramAppearanceConfig.bannerParticleEffect
        )
    }

    /**
     * Schedules user IDs for a debounced batch fetch (120 ms window, max 100 IDs/call).
     * Safe to invoke from scroll listeners / controllers — never blocks or hits network inline.
     */
    @JvmStatic
    fun requestUsersBatch(userIds: Collection<Long>) {
        if (userIds.isEmpty()) return
        ensureDiskLoadedAsync()
        val now = System.currentTimeMillis()
        var added = false
        synchronized(pendingLock) {
            for (uid in userIds) {
                if (uid <= 0L) continue
                val cached = ramCache.get(uid)
                if (cached != null && now - cached.fetchedAtMs < CACHE_TTL_MS) {
                    continue
                }
                if (pendingIds.add(uid)) {
                    added = true
                }
            }
        }
        if (added && flushScheduled.compareAndSet(false, true)) {
            AndroidUtilities.runOnUIThread({
                flushScheduled.set(false)
                flushPendingBatchAsync()
            }, BATCH_DEBOUNCE_MS)
        }
    }

    private fun flushPendingBatchAsync() {
        val batch: List<Long> = synchronized(pendingLock) {
            if (pendingIds.isEmpty()) return
            val taken = pendingIds.take(MAX_BATCH_IDS)
            taken.forEach { pendingIds.remove(it) }
            if (pendingIds.isNotEmpty() && flushScheduled.compareAndSet(false, true)) {
                AndroidUtilities.runOnUIThread({
                    flushScheduled.set(false)
                    flushPendingBatchAsync()
                }, BATCH_DEBOUNCE_MS)
            }
            taken
        }

        Utilities.globalQueue.postRunnable {
            val base = getBaseUrl()
            if (base.isEmpty()) return@postRunnable
            val now = System.currentTimeMillis()
            try {
                val idsArray = JSONArray()
                batch.forEach { idsArray.put(it.toString()) }
                val payload = JSONObject().put("user_ids", idsArray).toString()
                val res = httpRequest("POST", "$base/v1/cosmetics/batch", payload, null)
                if (res.code !in 200..299 || res.body.isEmpty()) {
                    // Mark negative briefly so failing worker does not get hammered on scroll.
                    val retryLater = now - CACHE_TTL_MS + 60_000L
                    for (uid in batch) {
                        if (ramCache.get(uid) == null) {
                            ramCache.put(uid, CacheEntry(null, retryLater))
                        }
                    }
                    publishCache()
                    return@postRunnable
                }
                val root = JSONObject(res.body)
                val items = root.optJSONObject("items") ?: JSONObject()
                var changed = false
                for (uid in batch) {
                    val obj = items.optJSONObject(uid.toString())
                    val parsed = obj?.let { parseCosmetics(uid, it) }
                    val old = ramCache.put(uid, CacheEntry(parsed, now))
                    if (old?.data != parsed) changed = true
                }
                publishCache()
                scheduleDiskSave()
                if (changed) {
                    scheduleUiRefresh()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "batch fetch failed: ${t.message}")
            }
        }
    }

    @JvmStatic
    fun fetchCatalogAsync(force: Boolean = false, callback: ((CosmeticsCatalog) -> Unit)? = null) {
        ensureDiskLoadedAsync()
        Utilities.globalQueue.postRunnable {
            val base = getBaseUrl()
            if (base.isEmpty()) {
                AndroidUtilities.runOnUIThread { callback?.invoke(currentCatalog) }
                return@postRunnable
            }
            try {
                val headers = if (!force && catalogEtag.isNotEmpty()) {
                    mapOf("If-None-Match" to catalogEtag)
                } else {
                    emptyMap()
                }
                val res = httpRequest("GET", "$base/v1/catalog", null, null, headers)
                if (res.code == 304) {
                    AndroidUtilities.runOnUIThread { callback?.invoke(currentCatalog) }
                    return@postRunnable
                }
                if (res.code in 200..299 && res.body.isNotEmpty()) {
                    val parsed = parseCatalog(JSONObject(res.body))
                    if (parsed != null) {
                        currentCatalog = parsed
                        res.etag?.let { catalogEtag = it }
                        saveTextToDisk(DISK_CATALOG_FILE, res.body)
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "catalog fetch failed: ${t.message}")
            }
            val result = currentCatalog
            AndroidUtilities.runOnUIThread { callback?.invoke(result) }
        }
    }

    @JvmStatic
    fun saveMyCosmeticsAsync(
        account: Int,
        fontId: String,
        color1: String,
        color2: String,
        avatarShapeKey: String,
        bannerEffectId: String,
        callback: (SaveCosmeticsResult) -> Unit
    ) {
        val uid = UserConfig.getInstance(account).clientUserId
        if (uid <= 0L) {
            AndroidUtilities.runOnUIThread {
                callback(SaveCosmeticsResult.Error(0, "not_logged_in"))
            }
            return
        }
        Utilities.globalQueue.postRunnable {
            val base = getBaseUrl()
            val bearer = RustPresenceSync.ensureSessionTokenBlocking(account)
            if (base.isEmpty() || bearer.isNullOrEmpty()) {
                AndroidUtilities.runOnUIThread {
                    callback(SaveCosmeticsResult.Error(0, "unavailable"))
                }
                return@postRunnable
            }
            try {
                val body = JSONObject().apply {
                    put("font", fontId)
                    put("color", color1)
                    put("color2", color2)
                    put("avatar_shape", avatarShapeKey)
                    put("banner_effect", bannerEffectId)
                }.toString()
                val res = httpRequest("PUT", "$base/v1/cosmetics/me", body, bearer)
                if (res.code == 403) {
                    val locked = ArrayList<String>()
                    try {
                        val arr = JSONObject(res.body).optJSONArray("locked_items")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                locked.add(arr.optString(i))
                            }
                        }
                    } catch (_: Throwable) {
                    }
                    selfEntitlement = selfEntitlement.copy(tier = "free")
                    AndroidUtilities.runOnUIThread {
                        callback(SaveCosmeticsResult.Locked(locked))
                    }
                    return@postRunnable
                }
                if (res.code in 200..299 && res.body.isNotEmpty()) {
                    val root = JSONObject(res.body)
                    val tier = root.optString("tier", "free")
                    selfEntitlement = selfEntitlement.copy(tier = tier)
                    val saved = root.optJSONObject("cosmetics")?.let { parseCosmetics(uid, it) }
                        ?: UserCosmetics(
                            uid = uid,
                            font = fontId,
                            color = color1,
                            color2 = color2,
                            avatarShape = avatarShapeKey,
                            bannerEffect = bannerEffectId,
                            updatedAt = System.currentTimeMillis() / 1000L
                        )
                    applyLocalSelfCache(saved)
                    AndroidUtilities.runOnUIThread {
                        callback(SaveCosmeticsResult.Success(saved, tier == "pro"))
                    }
                    return@postRunnable
                }
                val err = try {
                    JSONObject(res.body).optString("error", "http_${res.code}")
                } catch (_: Throwable) {
                    "http_${res.code}"
                }
                AndroidUtilities.runOnUIThread {
                    callback(SaveCosmeticsResult.Error(res.code, err))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "saveMyCosmetics failed: ${t.message}")
                AndroidUtilities.runOnUIThread {
                    callback(SaveCosmeticsResult.Error(0, t.message ?: "network_error"))
                }
            }
        }
    }

    @JvmStatic
    fun verifySupportAsync(
        account: Int,
        method: String,
        txRef: String,
        callback: (VerifySupportResult) -> Unit
    ) {
        Utilities.globalQueue.postRunnable {
            val base = getBaseUrl()
            val bearer = RustPresenceSync.ensureSessionTokenBlocking(account)
            if (base.isEmpty() || bearer.isNullOrEmpty()) {
                AndroidUtilities.runOnUIThread {
                    callback(VerifySupportResult(false, 0, "unavailable"))
                }
                return@postRunnable
            }
            try {
                val body = JSONObject().apply {
                    put("method", method)
                    put("tx_ref", txRef.trim())
                }.toString()
                val res = httpRequest("POST", "$base/v1/verify-support", body, bearer)
                if (res.code in 200..299 && res.body.isNotEmpty()) {
                    val root = JSONObject(res.body)
                    val entObj = root.optJSONObject("entitlement")
                    val ent = EntitlementStatus(
                        tier = entObj?.optString("tier", "pro") ?: "pro",
                        source = entObj?.optString("source", method) ?: method,
                        verifiedAt = entObj?.optLong("verified_at", 0L) ?: 0L,
                        txRef = entObj?.optString("tx_ref", txRef) ?: txRef
                    )
                    selfEntitlement = ent
                    AndroidUtilities.runOnUIThread {
                        callback(VerifySupportResult(true, res.code, entitlement = ent))
                    }
                    return@postRunnable
                }
                val err = try {
                    JSONObject(res.body).optString("error", "http_${res.code}")
                } catch (_: Throwable) {
                    "http_${res.code}"
                }
                AndroidUtilities.runOnUIThread {
                    callback(VerifySupportResult(false, res.code, err))
                }
            } catch (t: Throwable) {
                AndroidUtilities.runOnUIThread {
                    callback(VerifySupportResult(false, 0, t.message ?: "network_error"))
                }
            }
        }
    }

    @JvmStatic
    fun applyLocalSelfCache(cosmetics: UserCosmetics) {
        val now = System.currentTimeMillis()
        ramCache.put(cosmetics.uid, CacheEntry(cosmetics, now))
        val shapeId = RustAvatarShapeHelper.shapeIdFromKey(cosmetics.avatarShape)
        publishCache()
        CherrygramAppearanceConfig.avatarShape = shapeId
        CherrygramAppearanceConfig.nicknameFontId = cosmetics.font
        CherrygramAppearanceConfig.nicknameColor1 = cosmetics.color
        CherrygramAppearanceConfig.nicknameColor2 = cosmetics.color2
        CherrygramAppearanceConfig.bannerParticleEffect = cosmetics.bannerEffect
        scheduleDiskSave()
        scheduleUiRefresh()
    }

    private fun scheduleUiRefresh() {
        if (!uiRefreshScheduled.compareAndSet(false, true)) return
        AndroidUtilities.runOnUIThread({
            uiRefreshScheduled.set(false)
            val account = UserConfig.selectedAccount
            NotificationCenter.getInstance(account).postNotificationName(
                NotificationCenter.updateInterfaces,
                org.telegram.messenger.MessagesController.UPDATE_MASK_NAME or
                    org.telegram.messenger.MessagesController.UPDATE_MASK_AVATAR
            )
        }, 60L)
    }

    private fun ensureDiskLoadedAsync() {
        if (!diskLoaded.compareAndSet(false, true)) return
        Utilities.globalQueue.postRunnable {
            try {
                val ctx = ApplicationLoader.applicationContext ?: return@postRunnable
                val catFile = File(ctx.filesDir, DISK_CATALOG_FILE)
                if (catFile.isFile) {
                    parseCatalog(JSONObject(catFile.readText()))?.let { currentCatalog = it }
                }
                val cacheFile = File(ctx.filesDir, DISK_CACHE_FILE)
                if (cacheFile.isFile) {
                    val root = JSONObject(cacheFile.readText())
                    val now = System.currentTimeMillis()
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val uid = k.toLongOrNull() ?: continue
                        val wrap = root.optJSONObject(k) ?: continue
                        val ts = wrap.optLong("ts", 0L)
                        if (now - ts > CACHE_TTL_MS) continue
                        val data = wrap.optJSONObject("data")?.let { parseCosmetics(uid, it) }
                        if (ramCache.get(uid) == null) ramCache.put(uid, CacheEntry(data, ts))
                    }
                    publishCache()
                    if (visibleCache.size() > 0) scheduleUiRefresh()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "disk load failed: ${t.message}")
            }
        }
    }

    private fun scheduleDiskSave() {
        if (!diskSaveScheduled.compareAndSet(false, true)) return
        Utilities.globalQueue.postRunnable({
            diskSaveScheduled.set(false)
            try {
                val snapshot = ramCache.snapshot()
                val root = JSONObject()
                val now = System.currentTimeMillis()
                for ((uid, entry) in snapshot) {
                    if (now - entry.fetchedAtMs > CACHE_TTL_MS) continue
                    val wrap = JSONObject().put("ts", entry.fetchedAtMs)
                    entry.data?.let { d ->
                        wrap.put(
                            "data",
                            JSONObject()
                                .put("font", d.font)
                                .put("color", d.color)
                                .put("color2", d.color2)
                                .put("avatar_shape", d.avatarShape)
                                .put("banner_effect", d.bannerEffect)
                                .put("updated_at", d.updatedAt)
                        )
                    }
                    root.put(uid.toString(), wrap)
                }
                saveTextToDisk(DISK_CACHE_FILE, root.toString())
            } catch (t: Throwable) {
                Log.w(TAG, "disk save failed: ${t.message}")
            }
        }, 1500L)
    }

    private fun saveTextToDisk(name: String, content: String) {
        try {
            val ctx = ApplicationLoader.applicationContext ?: return
            val dest = File(ctx.filesDir, name)
            val tmp = File(ctx.filesDir, "$name.tmp")
            tmp.writeText(content)
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
        } catch (_: Throwable) {
        }
    }

    private fun parseCosmetics(uid: Long, obj: JSONObject): UserCosmetics {
        return UserCosmetics(
            uid = uid,
            font = obj.optString("font", "default").ifEmpty { "default" },
            color = obj.optString("color", ""),
            color2 = obj.optString("color2", ""),
            avatarShape = obj.optString("avatar_shape", "circle").ifEmpty { "circle" },
            bannerEffect = obj.optString("banner_effect", "none").ifEmpty { "none" },
            updatedAt = obj.optLong("updated_at", 0L)
        )
    }

    private fun parseCatalog(root: JSONObject): CosmeticsCatalog? {
        val version = root.optString("version", "")
        val fontsArr = root.optJSONArray("fonts") ?: return null
        val colorsArr = root.optJSONArray("colors") ?: return null
        val shapesArr = root.optJSONArray("shapes") ?: return null
        val effectsArr = root.optJSONArray("effects") ?: return null

        val fonts = ArrayList<FontAsset>(fontsArr.length())
        for (i in 0 until fontsArr.length()) {
            val o = fontsArr.optJSONObject(i) ?: continue
            fonts.add(
                FontAsset(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    tier = o.optString("tier", "free"),
                    key = o.optString("key", ""),
                    url = o.optString("url", "")
                )
            )
        }
        val colors = ArrayList<ColorAsset>(colorsArr.length())
        for (i in 0 until colorsArr.length()) {
            val o = colorsArr.optJSONObject(i) ?: continue
            colors.add(
                ColorAsset(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    color = o.optString("color", ""),
                    color2 = o.optString("color2", ""),
                    shimmer = o.optBoolean("shimmer", false),
                    tier = o.optString("tier", "free")
                )
            )
        }
        val shapes = ArrayList<ShapeAsset>(shapesArr.length())
        for (i in 0 until shapesArr.length()) {
            val o = shapesArr.optJSONObject(i) ?: continue
            shapes.add(ShapeAsset(o.optString("id"), o.optString("name"), o.optString("tier", "free")))
        }
        val effects = ArrayList<EffectAsset>(effectsArr.length())
        for (i in 0 until effectsArr.length()) {
            val o = effectsArr.optJSONObject(i) ?: continue
            effects.add(EffectAsset(o.optString("id"), o.optString("name"), o.optString("tier", "free")))
        }

        val pObj = root.optJSONObject("pricing")
        val proObj = pObj?.optJSONObject("tiers")?.optJSONObject("pro")
        val pricing = PricingConfig(
            minUahEquivalent = pObj?.optInt("min_uah_equivalent", 100) ?: 100,
            starToUahNet = pObj?.optDouble("star_to_uah_net", 0.55) ?: 0.55,
            reactionStarsMin = proObj?.optInt("reaction_stars_min", 200) ?: 200,
            giftStarsMin = proObj?.optInt("gift_stars_min", 250) ?: 250,
            giftConvertFeeRatio = proObj?.optDouble("gift_convert_fee_ratio", 0.15) ?: 0.15,
            nftFloorStarsMin = proObj?.optInt("nft_floor_stars_min", 200) ?: 200
        )

        return CosmeticsCatalog(
            version = version.ifEmpty { "v1" },
            fonts = fonts,
            colors = colors,
            shapes = shapes,
            effects = effects,
            pricing = pricing
        )
    }

    private data class HttpRes(val code: Int, val body: String, val etag: String?)

    private fun httpRequest(
        method: String,
        urlStr: String,
        bodyJson: String?,
        bearer: String?,
        extraHeaders: Map<String, String> = emptyMap()
    ): HttpRes {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "RustGram-Android/Cosmetics-v1")
            if (!bearer.isNullOrEmpty()) {
                setRequestProperty("Authorization", "Bearer $bearer")
            }
            for ((k, v) in extraHeaders) {
                setRequestProperty(k, v)
            }
            if (bodyJson != null) {
                val bytes = bodyJson.toByteArray(Charsets.UTF_8)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }
        }
        val code = conn.responseCode
        val etag = conn.getHeaderField("ETag")
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = try {
            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        } catch (_: Throwable) {
            ""
        }
        return HttpRes(code, text, etag)
    }
}
