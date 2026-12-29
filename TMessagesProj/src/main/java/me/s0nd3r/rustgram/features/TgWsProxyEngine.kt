package me.s0nd3r.rustgram.features

import android.content.Context
import android.util.Base64
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.SharedConfig
import org.telegram.tgnet.ConnectionsManager
import org.telegram.utils.proxy.ProxySettings
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Native Kotlin implementation of tg_ws_proxy_plugin (tg-ws v1.1.0 by d1str1butive/Flowseal).
 * Runs a local SOCKS5 proxy on 127.0.0.1:<port> that masks MTProto obfuscated2 traffic
 * inside TLS WebSocket frames to kws{dc}[-1].web.telegram.org/apiws.
 */
object TgWsProxyEngine {

    const val PLUGIN_ID = "tg_ws_proxy_plugin"
    private const val PREFS_NAME = "tg_ws_proxy_prefs"
    private const val KEY_AUTO_START = "auto_start"
    private const val KEY_PORT = "port"
    private const val KEY_DC2_IP = "dc2_ip"
    private const val KEY_DC4_IP = "dc4_ip"
    private const val KEY_POOL_SIZE = "pool_size"
    private const val KEY_TCP_FALLBACK = "tcp_fallback"

    const val DEFAULT_PORT = 1080
    const val DEFAULT_DC2_IP = "149.154.167.220"
    const val DEFAULT_DC4_IP = "149.154.167.220"
    const val DEFAULT_POOL_SIZE = 4
    private const val WS_POOL_MAX_AGE_MS = 120_000L
    private const val DC_FAIL_COOLDOWN_MS = 60_000L

    private val TG_RANGES = listOf(
        ipToLong("185.76.151.0") to ipToLong("185.76.151.255"),
        ipToLong("149.154.160.0") to ipToLong("149.154.175.255"),
        ipToLong("91.105.192.0") to ipToLong("91.105.193.255"),
        ipToLong("91.108.0.0") to ipToLong("91.108.255.255"),
    )

    private val IP_TO_DC: Map<String, Pair<Int, Boolean>> = mapOf(
        "149.154.175.50" to (1 to false), "149.154.175.51" to (1 to false),
        "149.154.175.53" to (1 to false), "149.154.175.54" to (1 to false),
        "149.154.175.52" to (1 to true),
        "149.154.167.41" to (2 to false), "149.154.167.50" to (2 to false),
        "149.154.167.51" to (2 to false), "149.154.167.220" to (2 to false),
        "95.161.76.100" to (2 to false),
        "149.154.167.151" to (2 to true), "149.154.167.222" to (2 to true),
        "149.154.167.223" to (2 to true), "149.154.162.123" to (2 to true),
        "149.154.175.100" to (3 to false), "149.154.175.101" to (3 to false),
        "149.154.175.102" to (3 to true),
        "149.154.167.91" to (4 to false), "149.154.167.92" to (4 to false),
        "149.154.164.250" to (4 to true), "149.154.166.120" to (4 to true),
        "149.154.166.121" to (4 to true), "149.154.167.118" to (4 to true),
        "149.154.165.111" to (4 to true),
        "91.108.56.100" to (5 to false), "91.108.56.101" to (5 to false),
        "91.108.56.116" to (5 to false), "91.108.56.126" to (5 to false),
        "149.154.171.5" to (5 to false),
        "91.108.56.102" to (5 to true), "91.108.56.128" to (5 to true),
        "91.108.56.151" to (5 to true),
        "91.105.192.100" to (203 to false),
    )

    private val secureRandom = SecureRandom()
    private val sslContext: SSLContext by lazy {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        SSLContext.getInstance("TLS").apply { init(null, trustAll, secureRandom) }
    }

    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var activePort: Int = DEFAULT_PORT
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "tg-ws-proxy").apply { isDaemon = true }
    }
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "tg-ws-pool").apply { isDaemon = true }
    }

    private val dcFailUntil = ConcurrentHashMap<Pair<Int, Boolean>, Long>()
    private val wsPool = ConcurrentHashMap<Pair<Int, Boolean>, ArrayDeque<PooledWs>>()
    private val refilling = ConcurrentHashMap.newKeySet<Pair<Int, Boolean>>()

    private data class PooledWs(val ws: RawWebSocket, val createdMs: Long)

    data class Config(
        val autoStart: Boolean,
        val port: Int,
        val dc2Ip: String,
        val dc4Ip: String,
        val poolSize: Int,
        val tcpFallback: Boolean,
    ) {
        fun dcOpt(): Map<Int, String> = mapOf(2 to dc2Ip, 4 to dc4Ip)
    }

    @JvmStatic
    fun isRunning(): Boolean = running.get()

    @JvmStatic
    fun getActivePort(): Int = activePort

    @JvmStatic
    fun getConfig(): Config {
        val ctx = ApplicationLoader.applicationContext
            ?: return Config(true, DEFAULT_PORT, DEFAULT_DC2_IP, DEFAULT_DC4_IP, DEFAULT_POOL_SIZE, true)
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val port = prefs.getInt(KEY_PORT, DEFAULT_PORT).coerceIn(1024, 65535)
        val dc2 = prefs.getString(KEY_DC2_IP, DEFAULT_DC2_IP)?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_DC2_IP
        val dc4 = prefs.getString(KEY_DC4_IP, DEFAULT_DC4_IP)?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_DC4_IP
        val poolSize = prefs.getInt(KEY_POOL_SIZE, DEFAULT_POOL_SIZE).coerceIn(0, 12)
        return Config(
            autoStart = prefs.getBoolean(KEY_AUTO_START, true),
            port = port,
            dc2Ip = dc2,
            dc4Ip = dc4,
            poolSize = poolSize,
            tcpFallback = prefs.getBoolean(KEY_TCP_FALLBACK, true),
        )
    }

    @JvmStatic
    fun getSettingValue(key: String): String {
        val cfg = getConfig()
        return when (key) {
            KEY_AUTO_START -> if (cfg.autoStart) "True" else "False"
            KEY_PORT -> cfg.port.toString()
            KEY_DC2_IP -> cfg.dc2Ip
            KEY_DC4_IP -> cfg.dc4Ip
            KEY_POOL_SIZE -> cfg.poolSize.toString()
            KEY_TCP_FALLBACK -> if (cfg.tcpFallback) "True" else "False"
            else -> ""
        }
    }

    @JvmStatic
    fun saveSetting(key: String, rawValue: String) {
        val ctx = ApplicationLoader.applicationContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        when (key) {
            KEY_AUTO_START -> editor.putBoolean(KEY_AUTO_START, parseBool(rawValue, true))
            KEY_PORT -> {
                val p = rawValue.trim().toIntOrNull()
                if (p != null && p in 1024..65535) {
                    editor.putInt(KEY_PORT, p)
                }
            }
            KEY_DC2_IP -> {
                val ip = rawValue.trim()
                if (ip.isNotEmpty()) editor.putString(KEY_DC2_IP, ip)
            }
            KEY_DC4_IP -> {
                val ip = rawValue.trim()
                if (ip.isNotEmpty()) editor.putString(KEY_DC4_IP, ip)
            }
            KEY_POOL_SIZE -> {
                val n = rawValue.trim().toIntOrNull()
                if (n != null) editor.putInt(KEY_POOL_SIZE, n.coerceIn(0, 12))
            }
            KEY_TCP_FALLBACK -> editor.putBoolean(KEY_TCP_FALLBACK, parseBool(rawValue, true))
        }
        editor.apply()
        if (running.get()) {
            stop(disableProxy = false)
            start()
        }
    }

    private fun parseBool(raw: String, fallback: Boolean): Boolean = when {
        raw.equals("true", ignoreCase = true) || raw == "1" -> true
        raw.equals("false", ignoreCase = true) || raw == "0" -> false
        else -> fallback
    }

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        if (enabled) {
            start()
        } else {
            stop(disableProxy = true)
        }
    }

    @JvmStatic
    fun start() {
        val cfg = getConfig()
        if (running.getAndSet(true)) {
            enableClientProxy(activePort)
            return
        }
        activePort = cfg.port
        dcFailUntil.clear()
        executor.execute {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("127.0.0.1", cfg.port), 64)
                serverSocket = ss
                warmupPool(cfg)
                AndroidUtilities.runOnUIThread({ enableClientProxy(cfg.port) }, 300)
                while (running.get() && !ss.isClosed) {
                    val client = try {
                        ss.accept()
                    } catch (_: Throwable) {
                        if (!running.get()) break
                        continue
                    }
                    executor.execute { handleClient(client, cfg) }
                }
            } catch (t: Throwable) {
                FileLog.e(t)
                running.set(false)
                AndroidUtilities.runOnUIThread { disableClientProxy() }
            } finally {
                closeServerSocket()
            }
        }
    }

    @JvmStatic
    fun onAppResume(pluginEnabled: Boolean) {
        if (!pluginEnabled) return
        val cfg = getConfig()
        if (!cfg.autoStart) return
        if (!running.get()) {
            start()
        } else {
            enableClientProxy(activePort)
        }
    }

    @JvmStatic
    fun stop(disableProxy: Boolean = true) {
        running.set(false)
        closeServerSocket()
        clearPool()
        if (disableProxy) {
            disableClientProxy()
        }
    }

    private fun closeServerSocket() {
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
        }
        serverSocket = null
    }

    private fun clearPool() {
        wsPool.values.forEach { queue ->
            synchronized(queue) {
                while (queue.isNotEmpty()) {
                    queue.removeFirst().ws.closeQuietly()
                }
            }
        }
        wsPool.clear()
        refilling.clear()
    }

    private fun enableClientProxy(port: Int) {
        try {
            val settings = ProxySettings.builder()
                .setAddress("127.0.0.1")
                .setPort(port)
                .setUser("")
                .setPassword("")
                .setSecret("")
                .setType(ProxySettings.Type.SOCKS5)
                .build()
            SharedConfig.loadProxyList()
            val added = SharedConfig.addProxy(SharedConfig.ProxyInfo(settings))
            SharedConfig.currentProxy = added
            MessagesController.getGlobalMainSettings().edit()
                .putBoolean("proxy_enabled", true)
                .putString("proxy_ip", "127.0.0.1")
                .putInt("proxy_port", port)
                .putString("proxy_user", "")
                .putString("proxy_pass", "")
                .putString("proxy_secret", "")
                .apply()
            SharedConfig.saveConfig()
            ConnectionsManager.setProxySettings(true, settings)
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    private fun disableClientProxy() {
        try {
            if (SharedConfig.currentProxy?.settings?.address == "127.0.0.1") {
                SharedConfig.currentProxy = null
                MessagesController.getGlobalMainSettings().edit()
                    .putBoolean("proxy_enabled", false)
                    .apply()
                SharedConfig.saveConfig()
                ConnectionsManager.setProxySettings(false, null)
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
            }
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    private fun warmupPool(cfg: Config) {
        if (cfg.poolSize <= 0) return
        for ((dc, targetIp) in cfg.dcOpt()) {
            for (isMedia in booleanArrayOf(false, true)) {
                scheduleRefill(dc to isMedia, targetIp, wsDomains(dc, isMedia), cfg.poolSize)
            }
        }
    }

    private fun scheduleRefill(key: Pair<Int, Boolean>, targetIp: String, domains: List<String>, poolSize: Int) {
        if (poolSize <= 0 || !running.get()) return
        if (!refilling.add(key)) return
        scheduler.schedule({
            try {
                val queue = wsPool.getOrPut(key) { ArrayDeque() }
                val needed = synchronized(queue) { (poolSize - queue.size).coerceAtLeast(0) }
                for (i in 0 until needed) {
                    if (!running.get()) break
                    val ws = connectAnyDomain(targetIp, domains, 8_000)
                    if (ws != null) {
                        synchronized(queue) {
                            if (running.get() && queue.size < poolSize) {
                                queue.addLast(PooledWs(ws, System.currentTimeMillis()))
                            } else {
                                ws.closeQuietly()
                            }
                        }
                    }
                }
            } finally {
                refilling.remove(key)
            }
        }, 0, TimeUnit.MILLISECONDS)
    }

    private fun pollPool(key: Pair<Int, Boolean>, targetIp: String, domains: List<String>, poolSize: Int): RawWebSocket? {
        val now = System.currentTimeMillis()
        val queue = wsPool[key]
        if (queue != null) {
            synchronized(queue) {
                while (queue.isNotEmpty()) {
                    val item = queue.removeFirst()
                    if (now - item.createdMs > WS_POOL_MAX_AGE_MS || item.ws.isClosed) {
                        item.ws.closeQuietly()
                        continue
                    }
                    scheduleRefill(key, targetIp, domains, poolSize)
                    return item.ws
                }
            }
        }
        scheduleRefill(key, targetIp, domains, poolSize)
        return null
    }

    private fun handleClient(socket: Socket, cfg: Config) {
        try {
            configureSocket(socket)
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream(), 65536)
            val output = socket.getOutputStream()

            val ver = input.read()
            if (ver != 5) return
            val nMethods = input.read()
            if (nMethods < 0) return
            readFully(input, ByteArray(nMethods))

            output.write(byteArrayOf(0x05, 0x00))
            output.flush()

            val req = ByteArray(4)
            readFully(input, req)
            val cmd = req[1].toInt() and 0xFF
            val atyp = req[3].toInt() and 0xFF
            if (cmd != 1) {
                output.write(socks5Reply(0x07))
                output.flush()
                return
            }

            val dstHost: String = when (atyp) {
                1 -> {
                    val raw = ByteArray(4)
                    readFully(input, raw)
                    InetAddress.getByAddress(raw).hostAddress ?: return
                }
                3 -> {
                    val len = input.read()
                    if (len <= 0) return
                    val raw = ByteArray(len)
                    readFully(input, raw)
                    String(raw, Charsets.UTF_8)
                }
                4 -> {
                    val raw = ByteArray(16)
                    readFully(input, raw)
                    InetAddress.getByAddress(raw).hostAddress ?: return
                }
                else -> {
                    output.write(socks5Reply(0x08))
                    output.flush()
                    return
                }
            }
            val portBuf = ByteArray(2)
            readFully(input, portBuf)
            val dstPort = ((portBuf[0].toInt() and 0xFF) shl 8) or (portBuf[1].toInt() and 0xFF)

            if (!isTelegramIp(dstHost)) {
                val remote = try {
                    Socket().apply {
                        configureSocket(this)
                        connect(InetSocketAddress(dstHost, dstPort), 10_000)
                        soTimeout = 0
                    }
                } catch (_: Throwable) {
                    output.write(socks5Reply(0x05))
                    output.flush()
                    return
                }
                socket.soTimeout = 0
                output.write(socks5Reply(0x00))
                output.flush()
                remote.use { bridgeTcp(socket, input, output, it) }
                return
            }

            output.write(socks5Reply(0x00))
            output.flush()

            var initData = ByteArray(64)
            try {
                readFully(input, initData)
            } catch (_: EOFException) {
                return
            }
            socket.soTimeout = 0

            if (isHttpTransport(initData)) {
                return
            }

            val dcOpt = cfg.dcOpt()
            var (dc, isMedia) = dcFromInit(initData)
            var initPatched = false
            val ipMapping = IP_TO_DC[dstHost]
            if (ipMapping != null && dcOpt.containsKey(ipMapping.first)) {
                dc = ipMapping.first
                isMedia = ipMapping.second
                initData = patchInitDc(initData, if (isMedia) -dc else dc)
                initPatched = true
            }

            if (dc == null || !dcOpt.containsKey(dc)) {
                if (cfg.tcpFallback) {
                    tcpFallback(socket, input, output, dstHost, dstPort, initData)
                }
                return
            }

            val dcKey = dc to isMedia
            val now = System.currentTimeMillis()
            val failUntil = dcFailUntil[dcKey] ?: 0L
            if (now < failUntil) {
                if (cfg.tcpFallback) {
                    tcpFallback(socket, input, output, dstHost, dstPort, initData)
                }
                return
            }

            val targetIp = dcOpt.getValue(dc)
            val domains = wsDomains(dc, isMedia)
            var ws = pollPool(dcKey, targetIp, domains, cfg.poolSize)
            if (ws == null) {
                ws = connectAnyDomain(targetIp, domains, 8_000)
            }
            if (ws == null) {
                dcFailUntil[dcKey] = now + DC_FAIL_COOLDOWN_MS
                if (cfg.tcpFallback) {
                    tcpFallback(socket, input, output, dstHost, dstPort, initData)
                }
                return
            }

            val splitter = if (initPatched) runCatching { MsgSplitter(initData) }.getOrNull() else null
            ws.use {
                it.sendBinary(initData)
                bridgeWs(input, output, it, splitter)
            }
        } catch (_: Throwable) {
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun bridgeWs(
        localIn: InputStream,
        localOut: OutputStream,
        ws: RawWebSocket,
        splitter: MsgSplitter?,
    ) {
        val done = AtomicBoolean(false)
        val upstream = executor.submit {
            val buf = ByteArray(65536)
            try {
                while (!done.get() && running.get()) {
                    val n = localIn.read(buf)
                    if (n <= 0) break
                    val chunk = buf.copyOf(n)
                    if (splitter != null) {
                        for (part in splitter.split(chunk)) {
                            ws.sendBinary(part)
                        }
                    } else {
                        ws.sendBinary(chunk)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                done.set(true)
                ws.closeQuietly()
            }
        }
        try {
            while (!done.get() && running.get()) {
                val data = ws.recvBinary() ?: break
                localOut.write(data)
                localOut.flush()
            }
        } catch (_: Throwable) {
        } finally {
            done.set(true)
            ws.closeQuietly()
            upstream.cancel(true)
        }
    }

    private fun tcpFallback(
        localSocket: Socket,
        localIn: InputStream,
        localOut: OutputStream,
        dstHost: String,
        dstPort: Int,
        initialData: ByteArray,
    ) {
        try {
            Socket().use { remote ->
                configureSocket(remote)
                remote.connect(InetSocketAddress(dstHost, dstPort), 10_000)
                remote.soTimeout = 0
                val remoteOut = remote.getOutputStream()
                remoteOut.write(initialData)
                remoteOut.flush()
                bridgeTcp(localSocket, localIn, localOut, remote)
            }
        } catch (_: Throwable) {
        }
    }

    private fun bridgeTcp(local: Socket, localIn: InputStream, localOut: OutputStream, remote: Socket) {
        val remoteIn = remote.getInputStream()
        val remoteOut = remote.getOutputStream()
        val t = executor.submit {
            pipe(localIn, remoteOut)
            runCatching { remote.shutdownOutput() }
        }
        pipe(remoteIn, localOut)
        runCatching { local.shutdownOutput() }
        t.cancel(true)
    }

    private fun pipe(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(65536)
        try {
            while (running.get()) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Throwable) {
        }
    }

    private fun connectAnyDomain(targetIp: String, domains: List<String>, timeoutMs: Int): RawWebSocket? {
        for (domain in domains) {
            try {
                return RawWebSocket.connect(targetIp, domain, "/apiws", timeoutMs)
            } catch (e: WsHandshakeException) {
                if (e.isRedirect) continue
                return null
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    private fun wsDomains(dc: Int, isMedia: Boolean): List<String> = if (isMedia) {
        listOf("kws$dc-1.web.telegram.org", "kws$dc.web.telegram.org")
    } else {
        listOf("kws$dc.web.telegram.org", "kws$dc-1.web.telegram.org")
    }

    private fun isHttpTransport(data: ByteArray): Boolean {
        val head = String(data, 0, minOf(data.size, 8), Charsets.US_ASCII)
        return head.startsWith("POST ") || head.startsWith("GET ") ||
            head.startsWith("HEAD ") || head.startsWith("OPTIONS ")
    }

    private fun isTelegramIp(ip: String): Boolean {
        return try {
            val addr = InetAddress.getByName(ip)
            if (addr !is Inet4Address) return false
            val num = bytesToUnsignedInt(addr.address)
            TG_RANGES.any { num in it.first..it.second }
        } catch (_: Throwable) {
            false
        }
    }

    private fun ipToLong(ip: String): Long {
        val parts = ip.split(".")
        var out = 0L
        for (p in parts) {
            out = (out shl 8) or (p.toLong() and 0xFFL)
        }
        return out
    }

    private fun bytesToUnsignedInt(b: ByteArray): Long {
        return ((b[0].toLong() and 0xFFL) shl 24) or
            ((b[1].toLong() and 0xFFL) shl 16) or
            ((b[2].toLong() and 0xFFL) shl 8) or
            (b[3].toLong() and 0xFFL)
    }

    private fun configureSocket(s: Socket) {
        runCatching { s.tcpNoDelay = true }
        runCatching { s.keepAlive = true }
    }

    private fun socks5Reply(status: Int): ByteArray = byteArrayOf(
        0x05, status.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0
    )

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw EOFException()
            off += n
        }
    }

    private fun aesCtrCipher(key: ByteArray, iv: ByteArray): Cipher {
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c
    }

    private fun dcFromInit(data: ByteArray): Pair<Int?, Boolean> {
        if (data.size < 64) return null to false
        return try {
            val cipher = aesCtrCipher(data.copyOfRange(8, 40), data.copyOfRange(40, 56))
            val ks = cipher.update(ByteArray(64)) ?: return null to false
            val plain = ByteArray(8) { i -> (data[56 + i].toInt() xor ks[56 + i].toInt()).toByte() }
            val bb = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
            val proto = bb.int.toLong() and 0xFFFFFFFFL
            val dcRaw = bb.short.toInt()
            if (proto == 0xEFEFEFEFL || proto == 0xEEEEEEEEL || proto == 0xDDDDDDDDL) {
                val dc = kotlin.math.abs(dcRaw)
                if (dc in 1..1000) {
                    return dc to (dcRaw < 0)
                }
            }
            null to false
        } catch (_: Throwable) {
            null to false
        }
    }

    private fun patchInitDc(data: ByteArray, dc: Int): ByteArray {
        if (data.size < 64) return data
        return try {
            val cipher = aesCtrCipher(data.copyOfRange(8, 40), data.copyOfRange(40, 56))
            val ks = cipher.update(ByteArray(64)) ?: return data
            val out = data.copyOf()
            val dcLo = (dc and 0xFF).toByte()
            val dcHi = ((dc shr 8) and 0xFF).toByte()
            out[60] = (ks[60].toInt() xor dcLo.toInt()).toByte()
            out[61] = (ks[61].toInt() xor dcHi.toInt()).toByte()
            out
        } catch (_: Throwable) {
            data
        }
    }

    private class MsgSplitter(initData: ByteArray) {
        private val cipher: Cipher = aesCtrCipher(
            initData.copyOfRange(8, 40),
            initData.copyOfRange(40, 56)
        ).also { it.update(ByteArray(64)) }

        fun split(chunk: ByteArray): List<ByteArray> {
            val plain = try {
                cipher.update(chunk) ?: return listOf(chunk)
            } catch (_: Throwable) {
                return listOf(chunk)
            }
            val boundaries = ArrayList<Int>()
            var pos = 0
            while (pos < plain.size) {
                val first = plain[pos].toInt() and 0xFF
                val msgLen: Int
                if (first == 0x7F) {
                    if (pos + 4 > plain.size) break
                    msgLen = (
                        (plain[pos + 1].toInt() and 0xFF) or
                            ((plain[pos + 2].toInt() and 0xFF) shl 8) or
                            ((plain[pos + 3].toInt() and 0xFF) shl 16)
                        ) * 4
                    pos += 4
                } else {
                    msgLen = first * 4
                    pos += 1
                }
                if (msgLen == 0 || pos + msgLen > plain.size) break
                pos += msgLen
                boundaries.add(pos)
            }
            if (boundaries.size <= 1) return listOf(chunk)
            val parts = ArrayList<ByteArray>(boundaries.size + 1)
            var prev = 0
            for (b in boundaries) {
                parts.add(chunk.copyOfRange(prev, b))
                prev = b
            }
            if (prev < chunk.size) {
                parts.add(chunk.copyOfRange(prev, chunk.size))
            }
            return parts
        }
    }

    private class WsHandshakeException(val statusCode: Int, message: String) : Exception(message) {
        val isRedirect: Boolean get() = statusCode in intArrayOf(301, 302, 303, 307, 308)
    }

    private class RawWebSocket(
        private val socket: SSLSocket,
        private val input: DataInputStream,
        private val output: OutputStream,
    ) : AutoCloseable {
        @Volatile var isClosed = false
            private set
        private val writeLock = Any()

        companion object {
            const val OP_TEXT = 0x1
            const val OP_BINARY = 0x2
            const val OP_CLOSE = 0x8
            const val OP_PING = 0x9
            const val OP_PONG = 0xA

            fun connect(ip: String, domain: String, path: String, timeoutMs: Int): RawWebSocket {
                val raw = Socket()
                raw.tcpNoDelay = true
                raw.keepAlive = true
                raw.connect(InetSocketAddress(ip, 443), timeoutMs)
                raw.soTimeout = timeoutMs

                val ssl = sslContext.socketFactory.createSocket(raw, domain, 443, true) as SSLSocket
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                    runCatching {
                        val params = ssl.sslParameters
                        params.serverNames = listOf(SNIHostName(domain))
                        ssl.sslParameters = params
                    }
                }
                ssl.startHandshake()

                val keyBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
                val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
                val req = buildString {
                    append("GET $path HTTP/1.1\r\n")
                    append("Host: $domain\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: $wsKey\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    append("Sec-WebSocket-Protocol: binary\r\n")
                    append("Origin: https://web.telegram.org\r\n")
                    append("User-Agent: Mozilla/5.0 (Android 14; Mobile; rv:125.0) Gecko/125.0 Firefox/125.0\r\n\r\n")
                }
                val out = ssl.outputStream
                out.write(req.toByteArray(Charsets.US_ASCII))
                out.flush()

                val inp = DataInputStream(BufferedInputStream(ssl.inputStream, 65536))
                val statusLine = readAsciiLine(inp) ?: run {
                    ssl.close()
                    throw WsHandshakeException(0, "empty response")
                }
                while (true) {
                    val line = readAsciiLine(inp)
                    if (line.isNullOrEmpty()) break
                }
                val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                if (code != 101) {
                    ssl.close()
                    throw WsHandshakeException(code, statusLine)
                }
                ssl.soTimeout = 0
                return RawWebSocket(ssl, inp, out)
            }

            private fun readAsciiLine(inp: InputStream): String? {
                val out = ByteArrayOutputStream(64)
                while (true) {
                    val b = inp.read()
                    if (b < 0) {
                        return if (out.size() == 0) null else out.toString("US-ASCII")
                    }
                    if (b == '\n'.code) {
                        val arr = out.toByteArray()
                        val end = if (arr.isNotEmpty() && arr.last() == '\r'.code.toByte()) arr.size - 1 else arr.size
                        return String(arr, 0, end, Charsets.US_ASCII)
                    }
                    out.write(b)
                }
            }
        }

        fun sendBinary(data: ByteArray) {
            sendFrame(OP_BINARY, data)
        }

        private fun sendFrame(opcode: Int, data: ByteArray) {
            if (isClosed) throw EOFException("WebSocket closed")
            val mask = ByteArray(4).also { secureRandom.nextBytes(it) }
            val len = data.size
            val headerSize = 2 + (if (len < 126) 0 else if (len < 65536) 2 else 8) + 4
            val frame = ByteArray(headerSize + len)
            var idx = 0
            frame[idx++] = (0x80 or opcode).toByte()
            when {
                len < 126 -> frame[idx++] = (0x80 or len).toByte()
                len < 65536 -> {
                    frame[idx++] = (0x80 or 126).toByte()
                    frame[idx++] = ((len shr 8) and 0xFF).toByte()
                    frame[idx++] = (len and 0xFF).toByte()
                }
                else -> {
                    frame[idx++] = (0x80 or 127).toByte()
                    val longLen = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        frame[idx++] = ((longLen ushr shift) and 0xFFL).toByte()
                    }
                }
            }
            System.arraycopy(mask, 0, frame, idx, 4)
            idx += 4
            for (i in 0 until len) {
                frame[idx + i] = (data[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            synchronized(writeLock) {
                output.write(frame)
                output.flush()
            }
        }

        fun recvBinary(): ByteArray? {
            while (!isClosed) {
                val b0 = input.read()
                if (b0 < 0) return null
                val b1 = input.read()
                if (b1 < 0) return null
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    len = input.readUnsignedShort().toLong()
                } else if (len == 127L) {
                    len = input.readLong()
                }
                if (len < 0 || len > 16L * 1024L * 1024L) return null
                val maskKey = if (masked) ByteArray(4).also { input.readFully(it) } else null
                val payload = ByteArray(len.toInt())
                input.readFully(payload)
                if (maskKey != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                    }
                }
                when (opcode) {
                    OP_CLOSE -> {
                        runCatching {
                            val reply = if (payload.size >= 2) payload.copyOf(2) else ByteArray(0)
                            sendFrame(OP_CLOSE, reply)
                        }
                        closeQuietly()
                        return null
                    }
                    OP_PING -> runCatching { sendFrame(OP_PONG, payload) }
                    OP_PONG -> Unit
                    OP_BINARY, OP_TEXT -> return payload
                }
            }
            return null
        }

        override fun close() {
            closeQuietly()
        }

        fun closeQuietly() {
            if (isClosed) return
            isClosed = true
            runCatching { socket.close() }
        }
    }
}
