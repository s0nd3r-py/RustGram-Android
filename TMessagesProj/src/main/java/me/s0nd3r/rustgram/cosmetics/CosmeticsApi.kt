package me.s0nd3r.rustgram.cosmetics

import android.os.SystemClock
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.BuildVars
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** Separate trust domain. Presence URLs, browser cookies and presence sessions are never used here. */
internal object CosmeticsApi {
    val origin = BuildVars.RUSTGRAM_COSMETICS_URL.trimEnd('/')
    val enabled get() = origin.isNotEmpty()
    private const val MAX_RESPONSE = 128 * 1024
    private val commands = Executors.newSingleThreadExecutor()
    private val profiles = Executors.newSingleThreadExecutor()

    class Response(val code: Int = 0, val json: JSONObject = JSONObject(), val etag: String? = null) {
        val ok get() = code in 200..299 && json.optBoolean("ok")
        val error get() = json.optString("error", "")
    }

    fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        token: String? = null,
        etag: String? = null,
        allowed: (() -> Boolean)? = null,
        callback: (Response) -> Unit
    ) {
        val executor: Executor = if (path == "/v1/cosmetics/batch") profiles else commands
        executor.execute {
            val response = try {
                if (!enabled || allowed?.invoke() == false) Response() else execute(method, path, body, token, etag)
            } catch (_: Exception) {
                // No exception text or raw responses in logs. They may contain signed Mini App data.
                Response()
            }
            AndroidUtilities.runOnUIThread { callback(response) }
        }
    }

    private fun execute(method: String, path: String, body: JSONObject?, token: String?, etag: String?): Response {
        val connection = URL(origin + path).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = method
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = if (path == "/v1/verify-support") 18000 else 8000
            connection.setRequestProperty("Accept", "application/json")
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            etag?.let { connection.setRequestProperty("If-None-Match", it) }
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                if (bytes.size > 16384) return Response()
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            if (code in 300..399 || connection.contentLength > MAX_RESPONSE) return Response(code)
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            if (stream == null) return Response(code)
            val data = ByteArrayOutputStream()
            val deadline = SystemClock.elapsedRealtime() + 10000L
            stream.use {
                val buffer = ByteArray(4096)
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    if (data.size() + count > MAX_RESPONSE || SystemClock.elapsedRealtime() > deadline) return Response(code)
                    data.write(buffer, 0, count)
                }
            }
            val tag = connection.getHeaderField("ETag")?.takeIf { it.length <= 128 && it.all { ch -> ch in ' '..'~' } }
            return Response(code, JSONObject(data.toString("UTF-8")), tag)
        } finally {
            connection.disconnect()
        }
    }
}
