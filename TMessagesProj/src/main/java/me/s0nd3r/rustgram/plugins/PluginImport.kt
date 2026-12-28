package me.s0nd3r.rustgram.plugins

import android.content.Intent
import android.net.Uri
import me.s0nd3r.rustgram.plugins.PluginStore.Companion.bounded
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Import is always user-initiated. Never share Telegram cookies, credentials or HTTP caches. */
internal object PluginImport {
    private val executor = ThreadPoolExecutor(1, 2, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(4),
        { task -> Thread(task, "PluginImport") }).apply { allowCoreThreadTimeOut(true) }
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(18, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = Dns.SYSTEM.lookup(hostname)
                    if (addresses.isEmpty() || !addresses.all { publicAddress(it) }) throw UnknownHostException()
                    return addresses
                }
            }).build()
    }

    private fun publicAddress(ip: InetAddress): Boolean {
        if (ip.isLoopbackAddress || ip.isAnyLocalAddress || ip.isLinkLocalAddress ||
            ip.isSiteLocalAddress || ip.isMulticastAddress) return false
        val bytes = ip.address
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        if (bytes.size == 16) return a in 32..63 && !(a == 32 && b == 2)
        return a in 1..223 && !(a == 100 && b in 64..127) && !(a == 198 && b in 18..19)
    }

    fun document(fragment: BaseFragment, code: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { fragment.startActivityForResult(intent, code) }
        catch (_: Exception) { PluginDialogs.error(fragment) }
    }

    fun file(fragment: BaseFragment, uri: Uri, limit: Int, result: (ByteArray) -> Unit) {
        bytes(fragment, {
            require(uri.scheme == "content")
            val resolver = ApplicationLoader.applicationContext.contentResolver
            requireNotNull(resolver.openInputStream(uri)).use { it.bounded(limit) }
        }, result)
    }

    fun bytes(fragment: BaseFragment, source: () -> ByteArray, result: (ByteArray) -> Unit) {
        try {
            executor.execute {
                val data = runCatching(source).getOrNull()
                AndroidUtilities.runOnUIThread {
                    if (fragment.parentActivity != null && !fragment.isFinished && !fragment.isPaused()) {
                        if (data == null) PluginDialogs.error(fragment, R.string.RGPluginLinkError) else result(data)
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            PluginDialogs.error(fragment)
        }
    }

    fun link(fragment: BaseFragment, url: String?, limit: Int, result: (ByteArray) -> Unit) {
        if (url == null) {
            PluginDialogs.input(fragment, getString(R.string.RGPluginLink), hint = "https://", url = true,
                button = R.string.Open) { link(fragment, it.trim(), limit, result) }
            return
        }
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !allowed(parsed)) {
            PluginDialogs.error(fragment, R.string.RGPluginLinkError)
            return
        }
        val activity = fragment.parentActivity ?: return
        fragment.showDialog(AlertDialog.Builder(activity, fragment.resourceProvider)
            .setTitle(formatString(R.string.RGPluginDownload, parsed.host))
            .setMessage(parsed.pathSegments.lastOrNull()?.take(120).orEmpty())
            .setPositiveButton(getString(R.string.RGPluginDownloadAction)) { _, _ ->
                bytes(fragment, { download(parsed, limit) }, result)
            }.setNegativeButton(getString(R.string.Cancel), null).create())
    }

    private fun allowed(url: HttpUrl) = url.isHttps && url.port == 443 && url.username.isEmpty() &&
        url.password.isEmpty() && url.host.contains('.') && url.host.any { it in 'a'..'z' } &&
        !url.host.contains(':') && !url.host.endsWith(".local")

    private fun download(first: HttpUrl, limit: Int): ByteArray {
        var url = first
        repeat(4) {
            require(allowed(url))
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    url = requireNotNull(url.resolve(requireNotNull(response.header("Location"))))
                } else {
                    require(response.code == 200 && response.body.contentLength() <= limit)
                    return response.body.byteStream().use { stream: InputStream -> stream.bounded(limit) }
                }
            }
        }
        error("Too many redirects")
    }
}
