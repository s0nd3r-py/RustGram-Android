package me.s0nd3r.rustgram.plugins

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.AtomicFile
import android.util.SparseArray
import me.s0nd3r.rustgram.plugins.PluginStore.Companion.bounded
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.SvgHelper
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig as Appearance
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Decoding, file access and mutations run in FIFO order. Rendering only sees complete snapshots. */
internal object IconPacks {
    data class Info(val id: String, val name: String, val author: String, val version: String)
    class Preview(val info: Info, val archive: ByteArray, val replacing: Boolean,
                  val sample: List<Bitmap>, val previous: String?)
    private class Decoded(val info: Info, val images: SparseArray<Bitmap>)
    private const val MAX_BITMAP_BYTES = 12 * 1024 * 1024
    private const val MAX_STORED_BYTES = 100L * 1024 * 1024
    private const val MAX_PACKS = 32
    private val started = AtomicBoolean()
    private val executor by lazy { Executors.newSingleThreadExecutor { Thread(it, "IconPacks") } }
    private val fileName by lazy { Regex("[a-zA-Z0-9_]{1,128}") }
    private val badXml by lazy { Regex("<!\\s*(?:ENTITY|DOCTYPE)|(?:xlink:)?href\\s*=|<\\s*(?:image|script|foreignObject)\\b", RegexOption.IGNORE_CASE) }
    private val dir by lazy { File(ApplicationLoader.applicationContext.noBackupFilesDir, "icon_packs").also {
        check(it.isDirectory || it.mkdir())
    } }
    private fun file(id: String) = File(dir, PluginStore.sha(id.toByteArray()) + ".icons")
    private fun read(target: File) = AtomicFile(target).openRead().use { it.bounded(IconPackZip.MAX_BYTES) }
    private fun files() = dir.listFiles { f -> f.isFile && f.extension == "icons" }.orEmpty()
    private fun info(json: org.json.JSONObject): Info {
        fun text(key: String, limit: Int) = (json.opt(key) as? String).orEmpty().trim().also { value ->
            require(value.length <= limit && value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
        }
        val id = text("packId", 128)
        require(id.isNotBlank() && IconPackZip.validName(id) && '/' !in id)
        val name = text("packName", 100)
        require(name.isNotBlank())
        return Info(id, name, text("author", 100), text("version", 40))
    }

    private fun decodeImage(path: String, bytes: ByteArray, side: Int): Bitmap {
        val bitmap = if (path.endsWith(".svg", true)) {
            require(bytes.size <= 256 * 1024)
            val xml = bytes.toString(Charsets.UTF_8)
            require(!badXml.containsMatchIn(xml))
            requireNotNull(SvgHelper.getBitmap(xml, side, side, false))
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            require(options.outWidth in 1..2048 && options.outHeight in 1..2048)
            require(options.outMimeType in setOf("image/png", "image/webp", "image/jpeg"))
            val largest = max(options.outWidth, options.outHeight)
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            options.inSampleSize = 1
            while (largest / options.inSampleSize > side * 2) options.inSampleSize *= 2
            val source = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
            val scale = side.toFloat() / max(source.width, source.height)
            if (scale >= 1f) source else Bitmap.createScaledBitmap(source,
                max(1, (source.width * scale).roundToInt()), max(1, (source.height * scale).roundToInt()), true)
        }
        require(bitmap.width in 1..side && bitmap.height in 1..side)
        bitmap.density = (max(bitmap.width, bitmap.height) * 160f / 24f).roundToInt()
        return bitmap
    }

    private fun decode(archive: ByteArray, sample: Boolean): Decoded {
        val metadata = PluginBridge.decode(IconPackZip.metadata(archive), true)
        val info = info(metadata)
        val icons = metadata.getJSONObject("icons")
        val context = ApplicationLoader.applicationContext
        val indices = LinkedHashMap<String, MutableList<Int>>()
        for (name in icons.keys()) {
            val path = icons.get(name) as? String ?: error("Missing icon path")
            require(IconPackZip.validName(path) && path != "metadata.json")
            if (!fileName.matches(name)) continue
            val id = context.resources.getIdentifier(name, "drawable", context.packageName)
            if (id != 0) indices.getOrPut(path) { ArrayList() }.add(id)
        }
        require(indices.isNotEmpty())
        val side = minOf(96, sqrt(MAX_BITMAP_BYTES / (4.0 * indices.size)).toInt())
        val images = SparseArray<Bitmap>()
        var used = 0L
        var seen = 0
        IconPackZip.scan(archive, object : IconPackZip.Visitor {
            override fun wants(path: String) = path in indices && (!sample || seen < 5)
            override fun accept(path: String, content: ByteArray) {
                val bitmap = decodeImage(path, content, side)
                used += bitmap.allocationByteCount
                require(used <= MAX_BITMAP_BYTES)
                indices.getValue(path).forEach { images.put(it, bitmap) }
                seen++
            }
        })
        require(images.size() > 0 && (sample || seen == indices.size))
        return Decoded(info, images)
    }

    @Volatile private var current: Decoded? = null
    private val selection by lazy { AtomicFile(File(dir, "selected")) }
    private var selectedId: String? = null // executor only

    @JvmStatic fun getActiveName() = current?.info?.name
    val activeId get() = current?.info?.id
    val hasCustom get() = current != null
    fun bitmap(id: Int): Bitmap? = current?.images?.get(id)
    fun drawable(res: Resources, id: Int, density: Int): Drawable? {
        val bitmap = current?.images?.get(id) ?: return null
        return BitmapDrawable(res, bitmap).apply { if (density > 0) setTargetDensity(density) }
    }

    private fun write(target: AtomicFile, bytes: ByteArray) {
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            target.finishWrite(stream)
        } catch (e: Throwable) {
            target.failWrite(stream)
            throw e
        }
    }

    private fun publish(decoded: Decoded?, builtin: Int? = null) {
        selectedId = decoded?.info?.id
        AndroidUtilities.runOnUIThread {
            if (builtin != null) Appearance.iconReplacement = builtin
            current = decoded
            me.s0nd3r.rustgram.design.InterfaceStyle.changed()
            val activity = LaunchActivity.instance ?: return@runOnUIThread
            if (activity.isDestroyed || activity.isFinishing) return@runOnUIThread
            activity.reloadResources()
            Theme.reloadAllResources(activity)
            activity.rebuildAllFragments(false)
        }
    }

    @JvmStatic fun restore() {
        if (!started.compareAndSet(false, true)) return
        executor.execute {
            try {
                val id = selection.openRead().use { it.bounded(512).toString(Charsets.UTF_8) }
                if (id.isNotBlank()) publish(decode(read(file(id)), false).also { check(it.info.id == id) })
            } catch (_: java.io.FileNotFoundException) {
                // First launch or a removed pack uses the preselected built-in resources.
            } catch (_: OutOfMemoryError) {
                // Keep the built-in resources under memory pressure.
            } catch (_: Exception) {
                runCatching { selection.delete() }
            }
        }
    }

    private fun <T> async(task: () -> T, result: (T?) -> Unit) {
        executor.execute {
            val value = try { task() } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            AndroidUtilities.runOnUIThread { result(value) }
        }
    }

    fun list(result: (List<Info>?) -> Unit) = async({
        files().mapNotNull { target ->
            runCatching {
                ZipFile(target).use { zip ->
                    val meta = zip.getInputStream(requireNotNull(zip.getEntry("metadata.json"))).use {
                        it.bounded(IconPackZip.MAX_METADATA)
                    }
                    info(PluginBridge.decode(meta, true)).also { check(file(it.id) == target) }
                }
            }.getOrNull()
        }.sortedBy { it.name.lowercase() }
    }, result)

    private fun previous(target: File) = if (target.isFile) PluginStore.sha(read(target)) else null
    fun preview(bytes: ByteArray, result: (Preview?) -> Unit) = async({
        val decoded = decode(bytes, true)
        val existing = previous(file(decoded.info.id))
        val images = decoded.images
        Preview(decoded.info, bytes, existing != null,
            (0 until images.size()).asSequence().map { images.valueAt(it) }.distinct().take(5).toList(), existing)
    }, result)

    fun install(preview: Preview, result: (Boolean?) -> Unit) = async({
        val decoded = decode(preview.archive, false)
        check(decoded.info == preview.info)
        val target = file(decoded.info.id)
        require(previous(target) == preview.previous)
        val others = files().filter { it != target }
        require(others.size < MAX_PACKS && others.sumOf { it.length() } + preview.archive.size <= MAX_STORED_BYTES)
        write(AtomicFile(target), preview.archive)
        write(selection, decoded.info.id.toByteArray())
        publish(decoded)
        true
    }, result)

    fun select(id: String?, builtin: Int?, result: (Boolean?) -> Unit) = async({
        require((id == null) != (builtin == null))
        val decoded = id?.let { decode(read(file(it)), false).also { value -> check(value.info.id == id) } }
        write(selection, id.orEmpty().toByteArray())
        publish(decoded, builtin)
        true
    }, result)

    fun remove(id: String, result: (Boolean?) -> Unit) = async({
        val target = file(id)
        if (id == selectedId) {
            selection.delete()
            publish(null)
        }
        AtomicFile(target).delete()
        !target.exists()
    }, result)
}
