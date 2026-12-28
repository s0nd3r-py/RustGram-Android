package me.s0nd3r.rustgram.cosmetics

import android.util.AtomicFile
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import java.io.File
import java.util.concurrent.Executors

internal class CacheEntry(val data: UserCosmetics?, val fetchedAt: Long) {
    val shapeId = if (data == null) -1 else RustAvatarShapeHelper.shapeIdFromKey(data.avatarShape)
}

/** Public appearance only. Local drafts, Telegram identity proofs and session tokens never enter this file. */
internal object CosmeticsStore {
    const val CAPACITY = 512
    const val MAX_AGE = 7L * 24 * 60 * 60 * 1000
    private const val MAX_BYTES = 256 * 1024L
    private val disk = Executors.newSingleThreadExecutor()
    private val hex = Regex("#[0-9a-fA-F]{6}")
    private val builtin get() = CosmeticsDefaults.catalog
    private fun file() = AtomicFile(File(ApplicationLoader.applicationContext.noBackupFilesDir, "cosmetics-v2.json"))

    fun selection(data: UserCosmetics) = JSONObject().put("font", data.font)
        .put("color", wireColor(data.color)).put("color2", wireColor(data.color2))
        .put("avatar_shape", data.avatarShape).put("banner_effect", data.bannerEffect)

    // Drafts saved by earlier clients can contain plain RRGGBB. Keep malformed values
    // intact so they cannot be silently interpreted as a reset to the default color.
    private fun wireColor(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length == 6 && parseNameColor(trimmed) != 0) "#$trimmed" else trimmed
    }

    fun parse(uid: Long, obj: JSONObject): UserCosmetics? {
        if (uid <= 0 || obj.optString("uid") != uid.toString()) return null
        val color = obj.optString("color")
        val color2 = obj.optString("color2")
        if (color.isNotEmpty() && !hex.matches(color)) return null
        if (color2.isNotEmpty() && (color.isEmpty() || !hex.matches(color2))) return null
        val font = obj.optString("font")
        val shape = obj.optString("avatar_shape")
        val effect = obj.optString("banner_effect")
        val updated = obj.optLong("updated_at")
        if (updated <= 0 || builtin.fonts.none { it.id == font } || builtin.shapes.none { it.id == shape } ||
            builtin.effects.none { it.id == effect }) return null
        return UserCosmetics(uid, font, color, color2, shape, effect, updated)
    }

    /** The server may reorder or restrict assets. Only compiled typefaces, shape paths and effects are executable. */
    fun catalog(json: JSONObject): CosmeticsCatalog? {
        val version = json.optString("version").takeIf { it.length in 1..64 } ?: return null
        fun <T> items(key: String, asset: (String, String, JSONObject) -> T?): List<T> {
            val source = json.optJSONArray(key) ?: return emptyList()
            if (source.length() > 64) return emptyList()
            val seen = mutableSetOf<String>()
            return (0 until source.length()).mapNotNull { i ->
                val item = source.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id")
                val tier = item.optString("tier")
                if ((tier != "free" && tier != "pro") || !seen.add(id)) null else asset(id, tier, item)
            }
        }
        val fonts = items("fonts") { id, tier, _ -> builtin.fonts.find { it.id == id }?.copy(tier = tier) }
        val effects = items("effects") { id, tier, _ -> builtin.effects.find { it.id == id }?.copy(tier = tier) }
        val shapes = items("shapes") { id, tier, _ -> builtin.shapes.find { it.id == id }?.copy(tier = tier) }
        val colors = items("colors") { id, tier, item ->
            val first = item.optString("color")
            val second = item.optString("color2")
            if ((first.isEmpty() && second.isEmpty() && id == "none") ||
                (hex.matches(first) && (second.isEmpty() || hex.matches(second)))) {
                ColorAsset(id, item.optString("name").take(48), first, second, tier = tier)
            } else null
        }
        if (fonts.none { it.id == "default" } || colors.none { it.id == "none" } ||
            shapes.none { it.id == "circle" } || effects.none { it.id == "none" }) return null
        val price = json.optJSONObject("pricing") ?: return null
        val pro = price.optJSONObject("tiers")?.optJSONObject("pro") ?: return null
        // A malformed or missing quote must never turn into a suggested payment.
        fun amount(section: JSONObject, key: String, minimum: Int): Int? {
            val number = section.opt(key) as? Number ?: return null
            return number.toInt().takeIf { it in minimum..1_000_000_000 && number.toDouble() == it.toDouble() }
        }
        return CosmeticsCatalog(version, fonts, colors, shapes, effects, PricingConfig(
            minUahEquivalent = amount(price, "min_uah_equivalent", 100) ?: return null,
            reactionStarsMin = amount(pro, "reaction_stars_min", 200) ?: return null,
            giftStarsMin = amount(pro, "gift_stars_min", 250) ?: return null,
            nftFloorStarsMin = amount(pro, "nft_floor_stars_min", 200) ?: return null
        ))
    }

    private fun activeOrigin(): String =
        CosmeticsApi.origin.ifEmpty { me.s0nd3r.rustgram.presence.RustPresenceSync.getWorkerUrl() }

    fun load(deliver: (Map<Long, CacheEntry>) -> Unit) {
        disk.execute {
            val result = linkedMapOf<Long, CacheEntry>()
            try {
                val expectedOrigin = activeOrigin()
                require(expectedOrigin.isNotEmpty())
                val json = file().openRead().use { input ->
                    require(input.channel.size() in 1..MAX_BYTES)
                    JSONObject(input.readBytes().toString(Charsets.UTF_8))
                }
                require(json.optString("origin") == expectedOrigin)
                val entries = json.getJSONArray("profiles")
                val now = System.currentTimeMillis()
                for (i in 0 until minOf(entries.length(), CAPACITY)) {
                    val entry = entries.optJSONObject(i) ?: continue
                    val uid = entry.optLong("uid")
                    val fetchedAt = entry.optLong("fetched_at")
                    if (fetchedAt <= 0 || now - fetchedAt !in 0..MAX_AGE) continue
                    val data = parse(uid, entry) ?: continue
                    result[uid] = CacheEntry(data, fetchedAt)
                }
            } catch (_: Exception) {
                // The disk cache is disposable. A failed read must never prevent the first network batch.
            }
            AndroidUtilities.runOnUIThread { deliver(result) }
        }
    }

    fun save(entries: Map<Long, CacheEntry>) {
        disk.execute {
            try {
                val origin = activeOrigin()
                if (origin.isEmpty()) return@execute
                val profiles = JSONArray()
                for ((uid, entry) in entries) {
                    val data = entry.data ?: continue
                    profiles.put(selection(data).put("uid", uid.toString()).put("updated_at", data.updatedAt)
                        .put("fetched_at", entry.fetchedAt))
                }
                val bytes = JSONObject().put("origin", origin).put("profiles", profiles)
                    .toString().toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_BYTES) return@execute
                val file = file()
                val out = file.startWrite()
                try {
                    out.write(bytes)
                    file.finishWrite(out)
                } catch (_: Exception) {
                    file.failWrite(out)
                }
            } catch (_: Exception) {
                // Storage pressure is recoverable. Keep the RAM snapshot.
            }
        }
    }
}
