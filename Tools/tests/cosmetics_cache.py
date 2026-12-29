#!/usr/bin/env python3
"""Exercise the real cosmetics scheduler, account drafts and catalog parser on an offline JVM.

Only Android, storage and transport are replaced. No device, credentials, network,
external JSON parser, test dependencies or Gradle invocation are required.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/cosmetics"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--compiler-classpath", required=True)
parser.add_argument("--stdlib", required=True)
args = parser.parse_args()


def kotlin(name):
    return (SRC / (name + ".kt")).read_text(encoding="utf-8")


manager = kotlin("RustCosmeticsManager")
store = kotlin("CosmeticsStore")
models = kotlin("RustCosmeticsModels")
api = kotlin("CosmeticsApi")
name = kotlin("RustNameStyleHelper")
production = "\n".join((
    models[models.index("data class FontAsset"):],
    """
object RustNameStyleHelper {
    val typefaces = mutableMapOf<String, Typeface>()
    fun preload(ids: Set<String>, callback: (Set<String>) -> Unit) {}
    """,
    name[name.index("    @JvmStatic fun nameTypeface("):name.index("    internal fun preload(")],
    name[name.index("    private class NameSpan("):name.index("    @JvmStatic\n    fun applyToTextView(")],
    "}",
    manager[manager.index("object RustCosmeticsManager {"):],
    store[store.index("internal class CacheEntry"):store.index("    private val disk")],
    store[store.index("    private val hex"):store.index("    private fun file()")],
    store[store.index("    fun selection("):store.index("    fun load(")],
    """
    var loader: ((Map<Long, CacheEntry>) -> Unit)? = null
    var saved = emptyMap<Long, CacheEntry>()
    var writes = 0
    fun load(deliver: (Map<Long, CacheEntry>) -> Unit) { check(loader == null); loader = deliver }
    fun save(entries: Map<Long, CacheEntry>) { writes++; saved = entries }
}
object CosmeticsApi {
    var origin = "https://cosmetics.invalid"
    var enabled = true
    data class Pending(val method: String, val path: String, val body: JSONObject?, val etag: String?,
                       val allowed: (() -> Boolean)?, val respond: (Response) -> Unit)
    val queue = mutableListOf<Pending>()
    """,
    api[api.index("    class Response("):api.index("        val executor:")],
    """
        queue.add(Pending(method, path, body, etag, allowed, callback))
    }
}
object me {
    object s0nd3r {
        object rustgram {
            object presence {
                object RustPresenceSync {
                    var workerOrigin = ""
                    fun getWorkerUrl() = workerOrigin
                    fun fetchCosmeticsBatchAsync(userIds: Collection<Long>, callback: (Boolean, JSONObject?) -> Unit) {
                        callback(false, null)
                    }
                }
            }
        }
    }
}
"""))

stubs = r'''
object System { var now = 1_800_000_000_000L; fun currentTimeMillis() = now }
object SystemClock { fun elapsedRealtime() = System.now }
object AndroidUtilities {
    private val queue = mutableListOf<Pair<Long, Runnable>>()
    fun runOnUIThread(run: Runnable, delay: Long) { queue.add((System.now + delay) to run) }
    fun advance(ms: Long = 120L) {
        val end = System.now + ms
        while (true) {
            val next = queue.minByOrNull { it.first } ?: break
            if (next.first > end) break
            queue.remove(next)
            System.now = next.first
            next.second.run()
        }
        System.now = end
    }
}
class JSONArray(val values: Collection<*>) {
    fun length() = values.size
    fun optJSONObject(i: Int) = values.elementAtOrNull(i) as? JSONObject
}
class JSONObject {
    private val values = mutableMapOf<String, Any?>()
    fun put(key: String, value: Any?) = apply { values[key] = value }
    fun has(key: String) = values.containsKey(key)
    fun opt(key: String) = values[key]
    fun optString(key: String, default: String = "") = values[key]?.toString() ?: default
    fun optLong(key: String) = optString(key).toLongOrNull() ?: 0L
    fun optBoolean(key: String) = values[key] == true
    fun optJSONObject(key: String) = values[key] as? JSONObject
    fun optJSONArray(key: String) = values[key] as? JSONArray
}
class LongSparseArray<T>(size: Int = 0) {
    private val data = mutableMapOf<Long, T>()
    fun size() = data.size
    operator fun get(key: Long) = data[key]
    fun put(key: Long, value: T) { data[key] = value }
    fun indexOfKey(key: Long) = data.keys.indexOf(key)
    fun keyAt(i: Int) = data.keys.elementAt(i)
    fun valueAt(i: Int) = data.values.elementAt(i)
}
class LruCache<K,V>(val capacity: Int) {
    companion object { var snapshots = 0 }
    private val data = java.util.LinkedHashMap<K,V>(capacity, 0.75f, true)
    fun get(key: K) = data[key]
    fun remove(key: K) = data.remove(key)
    fun put(key: K, value: V) {
        data[key] = value
        if (data.size > capacity) data.remove(data.keys.first())
    }
    fun snapshot(): Map<K,V> { snapshots++; return data.toMap() }
}
class UserConfig(var clientUserId: Long) {
    companion object {
        const val MAX_ACCOUNT_COUNT = 2
        var selectedAccount = 0
        val accounts = arrayOf(UserConfig(101L), UserConfig(202L))
        fun getInstance(account: Int) = accounts[account]
    }
}
object NotificationCenter {
    fun interface NotificationCenterDelegate { fun receive(id: Int, account: Int, args: Array<Any>) }
    const val appDidLogout = 1
    const val rustGramCosmeticsUpdated = 2
    val updates = mutableListOf<Set<Long>>()
    fun getInstance(account: Int) = this
    fun getGlobalInstance() = this
    fun addObserver(observer: NotificationCenterDelegate, event: Int) {}
    fun removeObserver(observer: NotificationCenterDelegate, event: Int) {}
    fun postNotificationName(event: Int, users: Set<Long>) {
        check(event == rustGramCosmeticsUpdated)
        updates.add(users)
    }
}
object RustAvatarShapeHelper {
    fun shapeIdFromKey(key: String) = CosmeticsDefaults.catalog.shapes.indexOfFirst { it.id == key }
    fun shapeKeyFromId(id: Int) = CosmeticsDefaults.catalog.shapes[id].id
}
object RustControlCenterConfig { var vanilla = false; fun isVanillaMode() = vanilla }
class Typeface
open class Shader { enum class TileMode { CLAMP } }
class LinearGradient(x: Float, y: Float, val width: Float, y2: Float, val start: Int, val end: Int, tile: Shader.TileMode) : Shader()
class TextPaint(source: TextPaint? = null) {
    var typeface: Typeface? = source?.typeface
    var textSize: Float = source?.textSize ?: 14f
    var shader: Shader? = null
    var color = 1234
    var alpha = 180
    fun set(source: TextPaint) {
        typeface = source.typeface
        textSize = source.textSize
        shader = source.shader
        color = source.color
        alpha = source.alpha
    }
}
abstract class MetricAffectingSpan {
    abstract fun updateMeasureState(paint: TextPaint)
    abstract fun updateDrawState(paint: TextPaint)
}
interface Spanned : CharSequence {
    companion object { const val SPAN_EXCLUSIVE_EXCLUSIVE = 33 }
    fun <T> getSpans(from: Int, to: Int, type: Class<T>): List<T>
}
class SpannableString(source: CharSequence) : Spanned, CharSequence by source {
    val spans = mutableListOf<Any>()
    fun setSpan(span: Any, from: Int, to: Int, flags: Int) { spans.add(span) }
    override fun <T> getSpans(from: Int, to: Int, type: Class<T>) = spans.filterIsInstance(type)
}
class Layout(val text: CharSequence, val paint: TextPaint, val lineCount: Int = 1) {
    var reads = 0
    fun getLineWidth(i: Int): Float { check(i == 0); reads++; return 47.5f }
    companion object {
        var measures = 0
        fun getDesiredWidth(text: CharSequence, paint: TextPaint): Float { measures++; return 98f }
    }
}
object CherrygramAppearanceConfig {
    const val avatarShape = 0
    class Owner {
        var data: UserCosmetics? = null
        fun localCosmetics() = data
        fun saveLocalCosmetics(value: UserCosmetics?) { data = value }
    }
    private val owners = mutableMapOf<Long, Owner>()
    fun forOwnerUid(id: Long) = owners.getOrPut(id) { Owner() }
}
object CosmeticsSession {
    fun pro(account: Int) = false
    fun close(account: Int) {}
    fun request(account: Int, method: String, path: String, body: JSONObject, done: (CosmeticsApi.Response) -> Unit) {
        CosmeticsApi.request(method, path, body, callback = done)
    }
}
'''

test = r'''
private val manager = RustCosmeticsManager
private fun next(path: String = "/v1/cosmetics/batch"): CosmeticsApi.Pending {
    val queue = CosmeticsApi.queue
    val index = queue.indexOfFirst { it.path == path }
    check(index >= 0) { "Missing request $path" }
    return queue.removeAt(index).also { check(it.allowed?.invoke() != false) }
}
private fun profile(uid: Long, shape: String) = UserCosmetics(uid, avatarShape = shape, updatedAt = 1_800_000_000L)
private fun UserCosmetics.wire() = CosmeticsStore.selection(this).put("uid", uid.toString()).put("updated_at", updatedAt)
private fun CosmeticsApi.Pending.complete(items: JSONObject = JSONObject()) {
    check(method == "POST")
    respond(CosmeticsApi.Response(200, JSONObject().put("ok", true).put("items", items)))
}
private fun CosmeticsApi.Pending.publish(style: UserCosmetics) {
    check(method == "PUT" && body?.optString("avatar_shape") == style.avatarShape)
    respond(CosmeticsApi.Response(200, JSONObject().put("ok", true).put("cosmetics", style.wire())))
}
private fun CosmeticsApi.Pending.ids() = body!!.optJSONArray("user_ids")!!.values.map { it as Long }
private fun catalog(gift: Any? = 275): JSONObject {
    fun assets(id: String) = JSONArray(listOf(JSONObject().put("id", id).put("tier", "free")))
    val pro = JSONObject().put("reaction_stars_min", 213).put("nft_floor_stars_min", 213)
    if (gift != null) pro.put("gift_stars_min", gift)
    return JSONObject().put("ok", true).put("version", "v1").put("fonts", assets("default"))
        .put("colors", assets("none")).put("shapes", assets("circle")).put("effects", assets("none"))
        .put("pricing", JSONObject().put("min_uah_equivalent", 100).put("tiers", JSONObject().put("pro", pro)))
}

private fun previewColors() {
    val helper = RustNameStyleHelper
    val name = UserCosmetics(101, "geologica", "#332211")
    val base = TextPaint()
    val face = Typeface()
    val cold = Layout(helper.styledName("Ада", name, base, 50), base)
    helper.typefaces[name.font] = face
    // A font can arrive while the sheet is open. Even unchanged draft data then needs a new layout.
    check(!helper.recolorPreview(cold, name))
    val text = helper.styledName("Ада", name, base, 50) as SpannableString
    val layout = Layout(text, base)
    val span = text.spans.single() as MetricAffectingSpan
    fun rendered() = TextPaint().also { span.updateDrawState(it); check(it.alpha == 180 && it.typeface === face) }
    check(rendered().color == name.nameColor)
    val pair = name.copy(color = "#FF6633", color2 = "#99EE00")
    check(helper.recolorPreview(layout, pair))
    val shader = rendered().shader as LinearGradient
    check(shader.width == 47.5f && shader.start == pair.nameColor && shader.end == pair.nameColor2)
    check(helper.recolorPreview(layout, pair) && rendered().shader === shader)
    check(!helper.recolorPreview(layout, name.copy(uid = 202)))
    check(!helper.recolorPreview(layout, name.copy(font = "default")))
    check(!helper.recolorPreview(Layout(text, base, 2), name))
    base.textSize++
    check(!helper.recolorPreview(layout, name) && rendered().shader === shader)
    base.textSize--
    check(helper.recolorPreview(layout, name) && rendered().shader == null)
    check(helper.recolorPreview(layout, name.copy(color = "")) && rendered().color == 1234)
    check(base.color == 1234 && base.typeface == null && base.shader == null)
    check(layout.reads == 1 && Layout.measures == 0)
    check(!helper.recolorPreview(null, name) && !helper.recolorPreview(Layout("Ада", base), name))
    println("PASS name preview, color changes, inherited ink, gradient width, delayed typeface and layout fallback")
}

fun main() {
    previewColors()
    val styled = UserCosmetics(1, color = "#000000", color2 = "#abFD09")
    check(styled.nameColor == 0xff000000.toInt() && styled.nameColor2 == 0xffabfd09.toInt())
    check(styled.copy(avatarShape = "heart").nameColor2 == styled.nameColor2)
    check(styled.copy(color = "  FFFFFF ").nameColor == -1)
    for (invalid in listOf("", "#FFF", "#1234567", "12-456", "#12345x", "#ff000000")) {
        val cleared = styled.copy(color = invalid)
        check(cleared.nameColor == 0 && cleared.nameColor2 == 0)
    }
    val remote = styled.copy(avatarShape = "heart", font = "serif", updatedAt = 3L)
    val nameDraft = styled.copy(font = "geologica", color = "#112233", color2 = "")
    check(remote.applyNameEdit(nameDraft, true, false) == remote.copy(font = nameDraft.font))
    check(remote.applyNameEdit(nameDraft, false, true) == remote.copy(color = nameDraft.color, color2 = ""))
    check(remote.applyNameEdit(nameDraft, true, true) == nameDraft.copy(avatarShape = "heart", updatedAt = 3L))
    check(remote.applyNameEdit(nameDraft, false, false) === remote)
    check(remote.applyNameEdit(nameDraft.copy(uid = 2L), true, true) === remote)
    val diskStyle = profile(105, "heart")
    val peer = profile(4, "diamond")
    val self = profile(101, "cookie")
    manager.prepareAccount(0)
    manager.requestUsersBatch((1L..206L).toList() + listOf(101L, 4L, 0L, -1L, 1L shl 52))
    AndroidUtilities.advance(1_000)
    check(CosmeticsApi.queue.isEmpty())
    CosmeticsStore.loader!!(mapOf(105L to CacheEntry(diskStyle, System.now)))
    check(manager.getCachedFast(105L, 1) == diskStyle)
    val seen = mutableSetOf<Long>()
    for (size in listOf(100, 100, 5)) {
        AndroidUtilities.advance()
        val batch = next()
        val ids = batch.ids()
        check(ids.size == size && ids.all { it in 1L..206L && it != 105L && seen.add(it) })
        manager.requestUsersBatch(ids)
        val items = JSONObject()
        for (data in listOf(peer, self)) if (data.uid in ids) items.put(data.uid.toString(), data.wire())
        batch.complete(items)
    }
    AndroidUtilities.advance(1_000)
    check(seen.size == 205 && CosmeticsApi.queue.isEmpty() && CosmeticsStore.writes == 1)
    check(CosmeticsStore.saved.keys == setOf(4L, 101L, 105L))
    check(manager.getCachedFast(4) == peer && manager.getCachedFast(101) == self)
    check(manager.getCachedShapeId(4, 0) == RustAvatarShapeHelper.shapeIdFromKey("diamond"))
    check(manager.changesSince(0) == setOf(4L, 101L, 105L))
    println("PASS disk hydration, bounded and deduplicated batches, UID validation, coalesced disk save")

    val rev = manager.currentRevision()
    val copies = LruCache.snapshots
    manager.requestUsersBatch((1000L..1599L).toList())
    val received = mutableListOf<Long>()
    repeat(6) {
        AndroidUtilities.advance()
        val batch = next()
        received.addAll(batch.ids())
        batch.complete()
    }
    check(received == (1088L..1599L).toList())
    manager.requestUsersBatch(listOf(1599L, 4L, 105L))
    AndroidUtilities.advance(1_000)
    check(CosmeticsApi.queue.isEmpty() && CosmeticsStore.writes == 1)
    check(manager.currentRevision() == rev && LruCache.snapshots == copies)
    check(manager.getCachedFast(4) == peer && manager.getCachedFast(101) == self)
    println("PASS 512 absences cause no visible eviction, invalidation, snapshot or disk write")

    AndroidUtilities.advance(16L * 60_000)
    manager.requestUsersBatch(listOf(4L, 101L, 1599L))
    AndroidUtilities.advance()
    val beforePut = next()
    check(beforePut.ids() == listOf(4L, 101L, 1599L))
    val draft = UserCosmetics(101L, avatarShape = "flower")
    check(!manager.saveLocal(1, draft) && manager.saveLocal(0, draft))
    check(manager.getCachedFast(101, 0) == draft && manager.getCachedFast(101, 1) == self)
    var status = 0
    manager.publish(0, draft) { status = it }
    val later = draft.copy(avatarShape = "arch")
    check(manager.saveLocal(0, later))
    val published = profile(101, "flower")
    next("/v1/cosmetics/me").publish(published)
    check(status == 200 && manager.hasDraft(0))
    val afterPut = manager.currentRevision()
    beforePut.complete(JSONObject().put("4", peer.wire()).put("101", self.wire()))
    check(manager.currentRevision() == afterPut)
    check(manager.getCachedFast(101, 0) == later && manager.getCachedFast(101, 1) == published)
    manager.publish(0, later) { status = it }
    next("/v1/cosmetics/me").respond(CosmeticsApi.Response(403))
    check(status == 403 && manager.hasDraft(0) && manager.getCachedFast(101, 0) == later)
    val beforeMismatched = manager.currentRevision()
    for (mismatch in listOf(later.copy(font = "console"), later.copy(color = "#001122"),
            later.copy(bannerEffect = "snow"), published)) {
        manager.publish(0, later) { status = it }
        val ack = mismatch.copy(updatedAt = published.updatedAt)
        next("/v1/cosmetics/me").respond(CosmeticsApi.Response(200,
            JSONObject().put("ok", true).put("cosmetics", ack.wire())))
        check(status == 0 && manager.hasDraft(0) && manager.currentRevision() == beforeMismatched)
        check(manager.getCachedFast(101, 0) == later && manager.getCachedFast(101, 1) == published)
    }
    manager.publish(0, later) { status = it }
    next("/v1/cosmetics/me").publish(profile(101, "arch"))
    check(status == 200 && !manager.hasDraft(0) && manager.getCachedFast(101, 1) == profile(101, "arch"))
    println("PASS account draft isolation, denied publication, newer draft survives PUT, stale batch cannot overwrite PUT")

    AndroidUtilities.advance(16L * 60_000)
    manager.requestUsersBatch(listOf(4L, 101L))
    AndroidUtilities.advance()
    val beforeDelete = manager.currentRevision()
    next().complete(JSONObject().put("101", peer.wire())) // wrong UID ignored, missing UID explicitly removed
    check(manager.getCachedFast(4) == null && manager.getCachedFast(101) == profile(101, "arch"))
    check(manager.changesSince(beforeDelete) == setOf(4L))
    AndroidUtilities.advance(1_000)
    check(4L !in CosmeticsStore.saved && 101L in CosmeticsStore.saved)
    manager.requestUsersBatch(listOf(101L))
    AndroidUtilities.advance()
    next().respond(CosmeticsApi.Response(503))
    check(manager.getCachedFast(101) == profile(101, "arch"))
    manager.requestUsersBatch(listOf(101L))
    AndroidUtilities.advance(14_999)
    check(CosmeticsApi.queue.isEmpty())
    AndroidUtilities.advance(1)
    val beforeRefresh = manager.currentRevision()
    val refreshed = profile(101, "arch").copy(updatedAt = 1_800_000_001L)
    next().complete(JSONObject().put("101", refreshed.wire()))
    check(manager.currentRevision() == beforeRefresh && manager.getCachedFast(101) == refreshed)
    val legacy = refreshed.copy(color = " a0B1C2 ", color2 = "000000")
    val wire = CosmeticsStore.selection(legacy)
    check(wire.optString("color") == "#a0B1C2" && wire.optString("color2") == "#000000")
    check(legacy.sameSelection(refreshed.copy(color = "#A0B1C2", color2 = "#000000")))
    check(!legacy.sameSelection(refreshed.copy(color = "#A0B1C2", color2 = "")))
    println("PASS mismatched acknowledgements, legacy colors and no redraw on metadata refresh")
    AndroidUtilities.advance(CosmeticsStore.MAX_AGE + 1)
    manager.requestUsersBatch(listOf(101L))
    AndroidUtilities.advance()
    next().respond(CosmeticsApi.Response(503))
    check(manager.getCachedFast(101) == null)
    println("PASS deletion, wrong UID, outage backoff, unchanged refresh and stale profile expiration")

    for (invalid in listOf(null, -1, 249, 250.5, "275", 1_000_000_001, Double.NaN)) {
        check(CosmeticsStore.catalog(catalog(invalid)) == null)
    }
    val replies = mutableListOf<Boolean>()
    repeat(2) { manager.refreshCatalog { replies.add(it) } }
    check(CosmeticsApi.queue.size == 1)
    next("/v1/catalog").respond(CosmeticsApi.Response(200, catalog(), "quote-v1"))
    check(replies == listOf(true, true) && manager.currentCatalog.pricing.giftStarsMin == 275)
    manager.refreshCatalog { replies.add(it) }
    val conditional = next("/v1/catalog")
    check(conditional.etag == "quote-v1")
    conditional.respond(CosmeticsApi.Response(304))
    check(replies.last())
    manager.refreshCatalog { replies.add(it) }
    next("/v1/catalog").respond(CosmeticsApi.Response(200, catalog(null), "quote-bad"))
    check(!replies.last() && manager.currentCatalog.pricing.giftStarsMin == 275)
    manager.refreshCatalog { replies.add(it) }
    val queued = next("/v1/catalog")
    RustControlCenterConfig.vanilla = true
    check(queued.allowed?.invoke() == false && manager.getCachedFast(105L) == null)
    queued.respond(CosmeticsApi.Response())
    manager.requestUsersBatch(listOf(303L))
    AndroidUtilities.advance(60_000)
    check(!replies.last() && CosmeticsApi.queue.isEmpty())
    println("PASS validated quotes, conditional refresh, malformed responses, coalesced requests, vanilla mode")
}
'''

with tempfile.TemporaryDirectory(prefix="rustgram-cosmetics-") as directory:
    tmp = Path(directory)
    for name, text in {"Production.kt": production, "Stubs.kt": stubs, "Test.kt": test}.items():
        (tmp / name).write_text(text, encoding="utf-8")
    subprocess.run(["java", "-Dorg.fusesource.jansi.Ansi.disable=true", "-cp", args.compiler_classpath,
                    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
                    "-classpath", args.stdlib, "-jvm-target", "17", "-d", directory, *map(str, tmp.glob("*.kt"))], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join((directory, args.stdlib)), "TestKt"], check=True)
