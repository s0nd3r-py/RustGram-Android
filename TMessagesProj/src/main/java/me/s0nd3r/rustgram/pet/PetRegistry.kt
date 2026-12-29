package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.messenger.Utilities

/**
 * Central, extensible Pixel Pets catalog loaded from assets/pets/catalog.json.
 * Clawd is always guaranteed available synchronously as the offline default.
 */
object PetRegistry {

    const val DEFAULT_PET_ID = "clawd"
    private const val CATALOG_ASSET = "pets/catalog.json"

    // Minimal synchronous Clawd sprite fallback so the app never blocks on I/O or crashes offline.
    private val FALLBACK_CLAWD: PetDefinition by lazy {
        val cBody = 0xFFD87756.toInt()
        val cEye = 0xFF141413.toInt()
        val idleSpans = arrayOf(
            PetPixelSpan(4, 1, 16, cBody),
            PetPixelSpan(4, 2, 16, cBody),
            PetPixelSpan(4, 3, 2, cBody), PetPixelSpan(6, 3, 2, cEye),
            PetPixelSpan(8, 3, 8, cBody), PetPixelSpan(16, 3, 2, cEye),
            PetPixelSpan(18, 3, 2, cBody),
            PetPixelSpan(4, 4, 2, cBody), PetPixelSpan(6, 4, 2, cEye),
            PetPixelSpan(8, 4, 8, cBody), PetPixelSpan(16, 4, 2, cEye),
            PetPixelSpan(18, 4, 2, cBody),
            PetPixelSpan(0, 5, 24, cBody),
            PetPixelSpan(0, 6, 24, cBody),
            PetPixelSpan(0, 7, 24, cBody),
            PetPixelSpan(0, 8, 24, cBody),
            PetPixelSpan(4, 9, 16, cBody),
            PetPixelSpan(4, 10, 16, cBody),
            PetPixelSpan(4, 11, 16, cBody),
            PetPixelSpan(4, 12, 16, cBody),
            PetPixelSpan(4, 13, 2, cBody), PetPixelSpan(8, 13, 2, cBody),
            PetPixelSpan(14, 13, 2, cBody), PetPixelSpan(18, 13, 2, cBody),
            PetPixelSpan(4, 14, 2, cBody), PetPixelSpan(8, 14, 2, cBody),
            PetPixelSpan(14, 14, 2, cBody), PetPixelSpan(18, 14, 2, cBody),
            PetPixelSpan(4, 15, 2, cBody), PetPixelSpan(8, 15, 2, cBody),
            PetPixelSpan(14, 15, 2, cBody), PetPixelSpan(18, 15, 2, cBody),
            PetPixelSpan(4, 16, 2, cBody), PetPixelSpan(8, 16, 2, cBody),
            PetPixelSpan(14, 16, 2, cBody), PetPixelSpan(18, 16, 2, cBody),
        )
        val idle = PetSpriteFrame(24, 17, 0, 0, 1000, 0, idleSpans)
        val set = PetSpriteSet(24, 17, mapOf(PetAnimState.IDLE to listOf(idle)))
        PetDefinition(
            id = DEFAULT_PET_ID,
            nameKey = "RG_Pet_Clawd_Name",
            descKey = "RG_Pet_Clawd_Desc",
            defaultName = "Clawd",
            defaultDesc = "Classic RustGram pixel mascot",
            assetVersion = 1,
            available = true,
            isDefault = true,
            source = "ItzSkyeYT/clawd-pet",
            accentColor = cBody,
            purr = "click",
            supportedStates = setOf(PetAnimState.IDLE),
            big = set,
            mini = set
        )
    }

    private val lock = Any()
    @Volatile private var loaded = false
    @Volatile private var loadFailed = false
    @Volatile private var loading = false
    @Volatile private var petsById: Map<String, PetDefinition> = mapOf(DEFAULT_PET_ID to FALLBACK_CLAWD)
    @Volatile private var orderedPets: List<PetDefinition> = listOf(FALLBACK_CLAWD)
    private val listeners = mutableListOf<(Boolean) -> Unit>()

    @JvmStatic
    fun isLoaded(): Boolean = loaded

    @JvmStatic
    fun hasLoadError(): Boolean = loadFailed

    @JvmStatic
    fun defaultPet(): PetDefinition = petsById[DEFAULT_PET_ID] ?: FALLBACK_CLAWD

    @JvmStatic
    fun all(): List<PetDefinition> = orderedPets

    @JvmStatic
    fun available(): List<PetDefinition> = orderedPets.filter { it.available }

    @JvmStatic
    fun allowedIds(): Set<String> = petsById.keys

    @JvmStatic
    fun get(id: String?): PetDefinition? {
        if (id.isNullOrBlank()) return null
        return petsById[id.trim().lowercase()]
    }

    @JvmStatic
    fun getOrDefault(id: String?): PetDefinition {
        return get(id)?.takeIf { it.available } ?: defaultPet()
    }

    @JvmStatic
    fun isValidId(id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        val normalized = id.trim().lowercase()
        return petsById.containsKey(normalized) || (!loaded && normalized in KNOWN_BUILTIN_IDS)
    }

    // Mirrors cloudflare-worker/src/pets.ts so cold-start local validation succeeds before async JSON parse completes.
    private val KNOWN_BUILTIN_IDS = setOf(
        "clawd", "cat", "chick", "dog", "slime", "bunny", "hamster", "penguin", "frog"
    )

    @JvmStatic
    fun localizedName(pet: PetDefinition): String {
        val resId = when (pet.id) {
            "clawd" -> org.telegram.messenger.R.string.RG_Pet_Clawd_Name
            "cat" -> org.telegram.messenger.R.string.RG_Pet_Cat_Name
            "chick" -> org.telegram.messenger.R.string.RG_Pet_Chick_Name
            "dog" -> org.telegram.messenger.R.string.RG_Pet_Dog_Name
            "slime" -> org.telegram.messenger.R.string.RG_Pet_Slime_Name
            "bunny" -> org.telegram.messenger.R.string.RG_Pet_Bunny_Name
            "hamster" -> org.telegram.messenger.R.string.RG_Pet_Hamster_Name
            "penguin" -> org.telegram.messenger.R.string.RG_Pet_Penguin_Name
            "frog" -> org.telegram.messenger.R.string.RG_Pet_Frog_Name
            else -> 0
        }
        return if (resId != 0) LocaleController.getString(resId) else pet.defaultName
    }

    @JvmStatic
    fun localizedDesc(pet: PetDefinition): String {
        val resId = when (pet.id) {
            "clawd" -> org.telegram.messenger.R.string.RG_Pet_Clawd_Desc
            "cat" -> org.telegram.messenger.R.string.RG_Pet_Cat_Desc
            "chick" -> org.telegram.messenger.R.string.RG_Pet_Chick_Desc
            "dog" -> org.telegram.messenger.R.string.RG_Pet_Dog_Desc
            "slime" -> org.telegram.messenger.R.string.RG_Pet_Slime_Desc
            "bunny" -> org.telegram.messenger.R.string.RG_Pet_Bunny_Desc
            "hamster" -> org.telegram.messenger.R.string.RG_Pet_Hamster_Desc
            "penguin" -> org.telegram.messenger.R.string.RG_Pet_Penguin_Desc
            "frog" -> org.telegram.messenger.R.string.RG_Pet_Frog_Desc
            else -> 0
        }
        return if (resId != 0) LocaleController.getString(resId) else pet.defaultDesc
    }

    @JvmStatic
    fun localizedStateName(state: PetAnimState): String {
        val resId = when (state) {
            PetAnimState.IDLE -> org.telegram.messenger.R.string.RG_Pet_State_Idle
            PetAnimState.BLINK -> org.telegram.messenger.R.string.RG_Pet_State_Blink
            PetAnimState.WALK -> org.telegram.messenger.R.string.RG_Pet_State_Walk
            PetAnimState.SLEEP -> org.telegram.messenger.R.string.RG_Pet_State_Sleep
            PetAnimState.HAPPY -> org.telegram.messenger.R.string.RG_Pet_State_Happy
            PetAnimState.EATING -> org.telegram.messenger.R.string.RG_Pet_State_Eating
            PetAnimState.JUMP -> org.telegram.messenger.R.string.RG_Pet_State_Jump
            PetAnimState.LOVE -> org.telegram.messenger.R.string.RG_Pet_State_Love
            PetAnimState.TEAR -> org.telegram.messenger.R.string.RG_Pet_State_Tear
        }
        return LocaleController.getString(resId)
    }

    @JvmStatic
    fun preloadAsync() {
        loadAsync(force = false, callback = null)
    }

    @JvmStatic
    fun loadAsync(force: Boolean = false, callback: ((Boolean) -> Unit)? = null) {
        val shouldStart: Boolean
        synchronized(lock) {
            if (loaded && !force) {
                callback?.let { cb -> AndroidUtilities.runOnUIThread { cb(true) } }
                return
            }
            if (callback != null) listeners.add(callback)
            shouldStart = !loading
            loading = true
        }
        if (!shouldStart) return

        val ctx = ApplicationLoader.applicationContext
        if (ctx == null) {
            finishLoad(false, null)
            return
        }
        Utilities.globalQueue.postRunnable {
            val parsed = parseCatalogFromAssets(ctx)
            finishLoad(parsed != null && parsed.isNotEmpty(), parsed)
        }
    }

    private fun finishLoad(ok: Boolean, list: List<PetDefinition>?) {
        val pending: List<(Boolean) -> Unit>
        synchronized(lock) {
            loading = false
            if (ok && list != null && list.isNotEmpty()) {
                val map = LinkedHashMap<String, PetDefinition>(list.size)
                for (p in list) {
                    map[p.id] = p
                }
                if (!map.containsKey(DEFAULT_PET_ID)) {
                    map[DEFAULT_PET_ID] = FALLBACK_CLAWD
                }
                petsById = map
                orderedPets = map.values.toList()
                loaded = true
                loadFailed = false
            } else {
                loadFailed = true
            }
            pending = listeners.toList()
            listeners.clear()
        }
        AndroidUtilities.runOnUIThread {
            if (ok) {
                org.telegram.messenger.NotificationCenter.getGlobalInstance()
                    .postNotificationName(org.telegram.messenger.NotificationCenter.rustGramPetsUpdated, emptySet<Long>())
            }
            pending.forEach { it(ok) }
        }
    }

    private fun parseCatalogFromAssets(context: Context): List<PetDefinition>? {
        return try {
            val raw = context.assets.open(CATALOG_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(raw)
            val arr = root.optJSONArray("pets") ?: return null
            val out = ArrayList<PetDefinition>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parsePet(obj)?.let { out.add(it) }
            }
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun parsePet(obj: JSONObject): PetDefinition? {
        val id = obj.optString("id", "").trim().lowercase()
        if (id.isEmpty()) return null
        val bigObj = obj.optJSONObject("big") ?: return null
        val miniObj = obj.optJSONObject("mini") ?: bigObj
        val big = parseSpriteSet(bigObj) ?: return null
        val mini = parseSpriteSet(miniObj) ?: big

        val statesArr = obj.optJSONArray("supportedStates")
        val supported = LinkedHashSet<PetAnimState>()
        if (statesArr != null) {
            for (i in 0 until statesArr.length()) {
                val st = PetAnimState.fromKey(statesArr.optString(i, ""))
                if (st != null && big.frames[st]?.isNotEmpty() == true) {
                    supported.add(st)
                }
            }
        }
        if (supported.isEmpty()) supported.add(PetAnimState.IDLE)

        val accent = parseColorSafe(obj.optString("accentColor", "#D87756"), 0xFFD87756.toInt())
        return PetDefinition(
            id = id,
            nameKey = obj.optString("nameKey", ""),
            descKey = obj.optString("descKey", ""),
            defaultName = obj.optString("defaultName", id.replaceFirstChar { it.uppercase() }),
            defaultDesc = obj.optString("defaultDesc", ""),
            assetVersion = obj.optInt("assetVersion", 1).coerceAtLeast(1),
            available = obj.optBoolean("available", true),
            isDefault = obj.optBoolean("isDefault", id == DEFAULT_PET_ID),
            source = obj.optString("source", ""),
            accentColor = accent,
            purr = obj.optString("purr", ""),
            supportedStates = supported,
            big = big,
            mini = mini
        )
    }

    private fun parseSpriteSet(obj: JSONObject): PetSpriteSet? {
        val baseW = obj.optInt("w", 0)
        val baseH = obj.optInt("h", 0)
        val framesObj = obj.optJSONObject("frames") ?: return null
        if (baseW <= 0 || baseH <= 0) return null
        val map = LinkedHashMap<PetAnimState, List<PetSpriteFrame>>()
        val keys = framesObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val state = PetAnimState.fromKey(k) ?: continue
            val arr = framesObj.optJSONArray(k) ?: continue
            val frames = ArrayList<PetSpriteFrame>(arr.length())
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                parseFrame(f)?.let { frames.add(it) }
            }
            if (frames.isNotEmpty()) map[state] = frames
        }
        if (map.isEmpty()) return null
        return PetSpriteSet(baseW, baseH, map)
    }

    private fun parseFrame(obj: JSONObject): PetSpriteFrame? {
        val w = obj.optInt("w", 0)
        val h = obj.optInt("h", 0)
        val ax = obj.optInt("ax", 0)
        val ay = obj.optInt("ay", 0)
        val d = obj.optInt("d", 250).coerceAtLeast(40)
        val oy = obj.optInt("oy", 0)
        val spansArr: JSONArray = obj.optJSONArray("s") ?: return null
        if (w <= 0 || h <= 0) return null
        val spans = Array(spansArr.length()) { idx ->
            val sp = spansArr.getJSONArray(idx)
            PetPixelSpan(
                x = sp.getInt(0),
                y = sp.getInt(1),
                w = sp.getInt(2),
                argb = parseColorSafe(sp.getString(3), Color.TRANSPARENT)
            )
        }
        return PetSpriteFrame(w, h, ax, ay, d, oy, spans)
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Throwable) {
            fallback
        }
    }
}
