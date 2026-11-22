package ru.sibsiu.meshchat.transport

import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class LanTransport(
    private val nodeLabel: String,
    private val tcpPort: Int = DEFAULT_TCP_PORT,
    private val udpPort: Int = DEFAULT_UDP_PORT,
    private val onPayload: (ByteArray) -> Unit,
    private val onStatus: (TransportStatus) -> Unit,
    private val onConnected: () -> Unit,
    private val onLog: (String) -> Unit,
) : MeshTransport {

    private class Link(val socket: Socket, val output: OutputStream) {
        val key: String get() = "${socket.inetAddress.hostAddress}:${socket.port}"
    }

    private val running = AtomicBoolean(false)
    private val links = ConcurrentHashMap<String, Link>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private val threads = mutableListOf<Thread>()

    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null

    @Volatile
    var listeningPort: Int = 0
        private set

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var discoveryState: String = "выключен"

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        lastError = null
        openServer()
        if (udpPort > 0) openDiscovery() else discoveryState = "выключен"
        publish()
    }

    private fun openServer() {
        try {
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(tcpPort))
            }
            server = socket
            listeningPort = socket.localPort
            onLog("Локальная сеть: приём на TCP-порту $listeningPort")
            startThread("mesh-lan-accept") { acceptLoop(socket) }
        } catch (e: Exception) {
            lastError = "Приём TCP — ${e.message}"
            onLog("Не удалось открыть TCP-порт: ${e.message}")
        }
    }

    private fun openDiscovery() {
        try {
            val socket = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(udpPort))
                soTimeout = 1_000
            }
            udp = socket
            discoveryState = "включён (UDP $udpPort)"
            startThread("mesh-lan-announce") { announceLoop(socket) }
            startThread("mesh-lan-listen") { discoveryLoop(socket) }
        } catch (e: Exception) {
            discoveryState = "ошибка"
            lastError = "Поиск в сети — ${e.message}"
            onLog("Не удалось открыть UDP-порт $udpPort: ${e.message}")
        }
    }

    private fun announceLoop(socket: DatagramSocket) {
        val marker = "MESH1|$listeningPort|$nodeLabel".toByteArray(Charsets.UTF_8)
        val targets = listOfNotNull(
            runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull(),
            runCatching { InetAddress.getByName("127.0.0.1") }.getOrNull(),
        )
        while (running.get()) {
            for (address in targets) {
                runCatching {
                    socket.send(DatagramPacket(marker, marker.size, address, udpPort))
                }
            }
            sleepQuietly(ANNOUNCE_INTERVAL_MS)
        }
    }

    private fun discoveryLoop(socket: DatagramSocket) {
        val buffer = ByteArray(256)
        while (running.get()) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (e: java.net.SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                if (running.get()) lastError = "Поиск в сети — ${e.message}"
                break
            }
            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
            val parts = text.split("|")
            if (parts.size < 2 || parts[0] != "MESH1") continue
            val port = parts[1].toIntOrNull() ?: continue
            if (port == listeningPort) continue
            val host = packet.address.hostAddress ?: continue
            val label = parts.getOrElse(2) { host }
            connectTo(host, port, label)
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            try {
                val client = socket.accept()
                attach(client, client.inetAddress?.hostAddress ?: "входящее соединение")
            } catch (e: Exception) {
                if (running.get()) lastError = "Приём TCP — ${e.message}"
                if (socket.isClosed) break
            }
        }
    }

    fun connectTo(host: String, port: Int, label: String = host): Boolean {
        val key = "$host:$port"
        if (links.containsKey(key) || !connecting.add(key)) return false
        return try {
            val socket = Socket()
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = 0
            attach(socket, label)
            true
        } catch (e: Exception) {
            lastError = "Подключение к $label — ${e.message}"
            false
        } finally {
            connecting.remove(key)
        }
    }

    private fun attach(socket: Socket, label: String) {
        val link = Link(socket, socket.getOutputStream())
        val previous = links.put(link.key, link)
        previous?.let { runCatching { it.socket.close() } }
        onLog("Локальная сеть: соединение с $label")
        publish()
        onConnected()
        startThread("mesh-lan-read-${socket.port}") { readLoop(link) }
    }

    private fun readLoop(link: Link) {
        try {
            link.socket.getInputStream().use { input ->
                while (running.get() && !link.socket.isClosed) {
                    val frame = FrameCodec.readFrame(input) ?: break
                    onPayload(frame)
                }
            }
        } catch (e: Exception) {
            if (running.get()) lastError = "Приём данных — ${e.message}"
        } finally {
            links.remove(link.key)
            runCatching { link.socket.close() }
            publish()
        }
    }

    override fun broadcast(packetBytes: ByteArray): Boolean {
        if (links.isEmpty()) return false
        var sent = 0
        for (link in links.values.toList()) {
            try {
                FrameCodec.writeFrame(link.output, packetBytes)
                sent++
            } catch (e: Exception) {
                links.remove(link.key)
                runCatching { link.socket.close() }
                lastError = "Отправка — ${e.message}"
            }
        }
        publish()
        return sent > 0
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { server?.close() }
        runCatching { udp?.close() }
        server = null
        udp = null
        links.values.forEach { runCatching { it.socket.close() } }
        links.clear()
        discoveryState = "выключен"
        publish()
        onLog("Локальная сеть: остановлено")
    }

    override fun restart() {
        stop()
        sleepQuietly(400)
        start()
    }

    private fun publish() {
        onStatus(
            TransportStatus(
                advertising = if (listeningPort > 0) "TCP-порт $listeningPort" else "ошибка",
                discovering = discoveryState,
                discovered = links.size,
                connected = links.size,
                lastError = lastError,
            )
        )
    }

    private fun startThread(name: String, body: () -> Unit) {
        val thread = Thread({
            runCatching(body).onFailure { e ->
                if (running.get()) lastError = "$name — ${e.message}"
            }
        }, name).apply { isDaemon = true }
        threads += thread
        thread.start()
    }

    private fun sleepQuietly(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {

        const val DEFAULT_TCP_PORT = 45_789

        const val DEFAULT_UDP_PORT = 45_790

        private const val ANNOUNCE_INTERVAL_MS = 2_000L
        private const val CONNECT_TIMEOUT_MS = 3_000
    }
}
