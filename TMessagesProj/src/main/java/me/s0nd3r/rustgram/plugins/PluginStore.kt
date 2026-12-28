package me.s0nd3r.rustgram.plugins

import android.content.Context
import android.util.AtomicFile
import me.s0nd3r.rustgram.core.RustPluginInfo
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Only accessed on the plugin worker. Sources are immutable and published before the atomic index. */
internal class PluginStore(context: Context) {
    private val dir = File(context.noBackupFilesDir, "isolated_plugins").apply { check(isDirectory || mkdir()) }
    private val root = context.cacheDir
    private val entries = linkedMapOf<String, Entry>()

    data class Entry(
        val meta: JSONObject,
        val digest: String,
        val enabled: Boolean,
        val settings: JSONObject,
        val error: Boolean = false
    ) {
        val id: String get() = meta.getString("id")
        fun info(hooks: Int) = RustPluginInfo(id, meta.getString("name"), meta.optString("description"),
            meta.optString("author"), meta.optString("version"), meta.optString("min_version"), enabled, hooks.toUInt())
    }

    init {
        // A .bak can be the only remaining copy on older Android after interrupted writes.
        dir.listFiles().orEmpty().map { it.name.removeSuffix(".bak").removeSuffix(".new") }.distinct()
            .filter { it.endsWith(".json") }.forEach { file ->
                val id = file.removeSuffix(".json")
                if (!validId(id)) return@forEach
                runCatching {
                    val data = index(id).openRead().use { it.bounded(128 * 1024) }
                    val record = PluginBridge.decode(data)
                    val entry = Entry(record.getJSONObject("meta"), record.getString("digest"),
                        record.getBoolean("enabled"), record.getJSONObject("settings"), record.optBoolean("error"))
                    require(entry.id == id && hashPattern.matches(entry.digest))
                    entries[id] = entry
                }
            }
    }

    fun all() = entries.values.toList()
    operator fun get(id: String) = entries[id]
    private fun index(id: String) = AtomicFile(File(dir, "$id.json"))
    private fun file(entry: Entry) = File(dir, "${entry.id}.${entry.digest}.plugin")

    fun verifiedSource(entry: Entry): File {
        val source = file(entry)
        require(source.length() in 1L..MAX_BYTES.toLong())
        check(sha(source.inputStream().use { it.bounded() }) == entry.digest)
        return source
    }

    fun inspect(bytes: ByteArray, inspectSource: (File) -> JSONObject): JSONObject {
        require(bytes.size in 1..MAX_BYTES)
        val tmp = File.createTempFile("rgp", ".plugin", root)
        try {
            tmp.outputStream().use { it.write(bytes) }
            val metadata = inspectSource(tmp)
            require(validId(metadata.getString("id")) && metadata.getString("name").isNotBlank())
            return metadata
        } finally {
            tmp.delete()
        }
    }

    fun install(meta: JSONObject, bytes: ByteArray, digest: String, oldSettings: JSONObject? = null): Entry {
        require(bytes.size in 1..MAX_BYTES && sha(bytes) == digest)
        val id = meta.getString("id")
        require(validId(id))
        val previous = entries[id]
        val entry = Entry(meta, digest, false, previous?.settings ?: oldSettings ?: JSONObject())
        atomicWrite(AtomicFile(file(entry)), bytes)
        write(entry)
        if (previous != null && previous.digest != digest) AtomicFile(file(previous)).delete()
        return entry
    }

    fun write(entry: Entry) {
        require(validId(entry.id) && hashPattern.matches(entry.digest))
        val record = JSONObject().put("meta", entry.meta).put("enabled", entry.enabled)
            .put("error", entry.error).put("digest", entry.digest).put("settings", entry.settings)
        val bytes = record.toString().toByteArray()
        require(bytes.size <= 96 * 1024)
        // Reject state that cannot be read after process restart, before replacing the last good copy.
        PluginBridge.decode(bytes)
        atomicWrite(index(entry.id), bytes)
        entries[entry.id] = entry
    }

    fun delete(id: String) {
        val entry = entries[id] ?: return
        index(id).delete()
        check(!index(id).baseFile.exists())
        entries.remove(id)
        AtomicFile(file(entry)).delete()
    }

    private fun atomicWrite(target: AtomicFile, bytes: ByteArray) {
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            target.finishWrite(stream)
        } catch (error: Throwable) {
            target.failWrite(stream)
            throw error
        }
    }

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        private val idPattern = Regex("[a-zA-Z][a-zA-Z0-9_-]{1,31}")
        private val hashPattern = Regex("[a-f0-9]{64}")
        fun validId(id: String) = idPattern.matches(id) &&
            id.lowercase() !in setOf("rustgram_quick_macros", "tg_ws_proxy_plugin")

        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

        fun InputStream.bounded(max: Int = MAX_BYTES): ByteArray {
            val result = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                require(count > 0 && result.size() + count <= max)
                result.write(buffer, 0, count)
            }
            require(result.size() > 0)
            return result.toByteArray()
        }
    }
}
