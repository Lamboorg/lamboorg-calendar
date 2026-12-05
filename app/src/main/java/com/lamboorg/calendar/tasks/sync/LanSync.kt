package com.lamboorg.calendar.tasks.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.lamboorg.calendar.AppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

data class LanPeer(val id: String, val name: String, val host: String, val port: Int)

/**
 * Direct sync with other Lamboorg devices on the same Wi-Fi, found with mDNS (NSD).
 * Each device runs a tiny HTTP endpoint while the app is open; a peer sends its
 * encrypted to-dos, we merge and answer with the merged (encrypted) list. Anything
 * that isn't encrypted with the shared passphrase is refused.
 */
class LanSync(private val g: AppGraph) {
    private val nsd: NsdManager get() = g.context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pool = Executors.newCachedThreadPool()
    private val resolveQueue = LinkedBlockingQueue<NsdServiceInfo>()
    @Volatile private var running = false

    private val _peers = MutableStateFlow<List<LanPeer>>(emptyList())
    val peers: StateFlow<List<LanPeer>> = _peers.asStateFlow()

    @Synchronized
    fun start() {
        if (running || !g.taskSync.hasPassphrase() || !g.prefs.taskSync.value.lan) return
        running = true
        try {
            val ss = ServerSocket(0)
            server = ss
            pool.execute { acceptLoop(ss) }
            register(ss.localPort)
            discover()
            pool.execute { resolveLoop() }
        } catch (e: Exception) {
            running = false
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        runCatching { registration?.let { nsd.unregisterService(it) } }
        runCatching { discovery?.let { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        runCatching { server?.close() }
        server = null
        resolveQueue.clear()
        _peers.value = emptyList()
    }

    fun restart() { stop(); start() }

    // ---- server -----------------------------------------------------------------

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val s = try { ss.accept() } catch (e: IOException) { break }
            pool.execute { handle(s) }
        }
    }

    private fun handle(s: Socket) {
        s.use { sock ->
            sock.soTimeout = 15_000
            val input = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            fun reply(code: Int, text: String, body: ByteArray = ByteArray(0)) {
                out.write("HTTP/1.1 $code $text\r\nContent-Type: application/octet-stream\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(body)
                out.flush()
            }
            try {
                val requestLine = readLine(input) ?: return
                var length = 0
                while (true) {
                    val h = readLine(input) ?: return
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i > 0 && h.substring(0, i).trim().equals("Content-Length", true)) length = h.substring(i + 1).trim().toIntOrNull() ?: 0
                }
                val parts = requestLine.split(' ')
                when {
                    parts.size >= 2 && parts[0] == "GET" && parts[1] == "/lamboorg/hello" -> reply(200, "OK", "lamboorg ${g.prefs.deviceId}".toByteArray())
                    parts.size >= 2 && parts[0] == "PUT" && parts[1] == "/lamboorg/tasks" -> {
                        if (length <= 0 || length > 5_000_000) return reply(413, "Too Large")
                        val body = ByteArray(length)
                        var read = 0
                        while (read < length) {
                            val n = input.read(body, read, length - read)
                            if (n < 0) return
                            read += n
                        }
                        val answer = try {
                            runBlocking { g.taskSync.mergeIncoming(body) }
                        } catch (e: WrongPassphraseException) {
                            return reply(403, "Forbidden")
                        } catch (e: IllegalArgumentException) {
                            return reply(400, "Bad Request")
                        }
                        reply(200, "OK", answer)
                    }
                    else -> reply(404, "Not Found")
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
            if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
            b.write(c)
            if (b.size() > 8192) return null
        }
    }

    // ---- client -----------------------------------------------------------------

    suspend fun exchange(peer: LanPeer, blob: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val host = if (peer.host.contains(':')) "[${peer.host}]" else peer.host
        val req = Request.Builder()
            .url("http://$host:${peer.port}/lamboorg/tasks")
            .put(blob.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        g.api.http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
            when {
                r.code == 403 -> throw WrongPassphraseException()
                !r.isSuccessful -> throw IOException("answered ${r.code}")
                else -> r.body?.bytes() ?: throw IOException("empty answer")
            }
        }
    }

    // ---- discovery ----------------------------------------------------------------

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = "Lamboorg " + (Build.MODEL ?: "phone")
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("id", g.prefs.deviceId)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registration = l
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
    }

    private fun discover() {
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) { resolveQueue.offer(serviceInfo) }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                _peers.value = _peers.value.filterNot { it.name == serviceInfo.serviceName }
            }
        }
        discovery = l
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    /** Older Android versions resolve one service at a time, so resolve sequentially. */
    @Suppress("DEPRECATION")
    private fun resolveLoop() {
        while (running) {
            val info = resolveQueue.poll(2, TimeUnit.SECONDS) ?: continue
            val done = LinkedBlockingQueue<Boolean>()
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done.offer(false) }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val id = serviceInfo.attributes["id"]?.let { String(it, Charsets.UTF_8) }
                    val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= 34) serviceInfo.hostAddresses else listOfNotNull(serviceInfo.host)
                    val addr = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
                    if (id != null && id != g.prefs.deviceId && addr != null) {
                        val peer = LanPeer(id, serviceInfo.serviceName, addr.hostAddress ?: "", serviceInfo.port)
                        _peers.value = _peers.value.filterNot { it.id == id } + peer
                        g.taskSync.requestSync(500)
                    }
                    done.offer(true)
                }
            })
            done.poll(10, TimeUnit.SECONDS)
        }
    }

    companion object {
        const val SERVICE_TYPE = "_lamboorg._tcp"
    }
}
