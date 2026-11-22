package ru.sibsiu.meshchat.runtime

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.crypto.ContactQr
import ru.sibsiu.meshchat.crypto.Identity
import ru.sibsiu.meshchat.crypto.KeystoreVault
import ru.sibsiu.meshchat.data.MeshDb
import ru.sibsiu.meshchat.data.MeshRepository
import ru.sibsiu.meshchat.mesh.MeshRouter
import ru.sibsiu.meshchat.mesh.RouterCallbacks
import ru.sibsiu.meshchat.mesh.SystemClock
import ru.sibsiu.meshchat.protocol.Base64Url
import ru.sibsiu.meshchat.protocol.MeshPacket
import ru.sibsiu.meshchat.transport.BleAdvertCodec
import ru.sibsiu.meshchat.transport.BleMeshTransport
import ru.sibsiu.meshchat.transport.LanTransport
import ru.sibsiu.meshchat.transport.MeshTransport
import ru.sibsiu.meshchat.transport.RadioEnvironment
import ru.sibsiu.meshchat.transport.TransportStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object MeshRuntime {

    private const val SERVICE_NAME = "MeshChat"
    private const val KEY_ALIAS = "meshchat.identity.v1"
    private const val LOG_LIMIT = 200

    private lateinit var appContext: Context
    lateinit var identity: Identity
        private set
    lateinit var repository: MeshRepository
        private set
    lateinit var router: MeshRouter
        private set

    enum class TransportMode { BLE, LAN }

    private var transport: MeshTransport? = null
    private var mode = TransportMode.BLE
    private var multicastLock: WifiManager.MulticastLock? = null
    private var initialized = false

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision

    private val _radioOn = MutableStateFlow(false)
    val radioOn: StateFlow<Boolean> = _radioOn

    private val _transport = MutableStateFlow(TransportStatus())
    val transportStatus: StateFlow<TransportStatus> = _transport

    private val _transportMode = MutableStateFlow(TransportMode.BLE)
    val transportMode: StateFlow<TransportMode> = _transportMode

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private const val DEFAULT_NAME = "Полевой узел"

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext

        identity = KeystoreVault.load(appContext) ?: Identity.generate().also {
            KeystoreVault.save(appContext, it)
        }

        val db = MeshDb(appContext)
        repository = MeshRepository(db)
        repository.saveProfile(
            nodeId = identity.nodeId,
            ed25519Public = Base64Url.encode(identity.ed25519Public),
            x25519Public = Base64Url.encode(identity.x25519Public),
            keyAlias = KEY_ALIAS,
            displayName = DEFAULT_NAME,
            createdAt = System.currentTimeMillis(),
        )

        router = MeshRouter(
            identity = identity,
            clock = SystemClock,
            seen = repository,
            transit = repository,
            sink = object : ru.sibsiu.meshchat.mesh.PacketSink {
                override fun broadcast(packetBytes: ByteArray): Boolean =
                    transport?.broadcast(packetBytes) ?: false
            },
            callbacks = Callbacks(this),
        )
        initialized = true
        log("Профиль узла инициализирован: ${identity.nodeId}")

        _transport.value = RadioEnvironment.apply(appContext, TransportStatus())
    }

    fun myCard(): ContactCard = ContactQr.cardOf(identity, displayName())

    fun myQrPayload(): String = ContactQr.encode(myCard())

    fun displayName(): String = repository.profileDisplayName() ?: DEFAULT_NAME

    fun radioEnabled(): Boolean = _radioOn.value

    fun setTransportMode(newMode: TransportMode) {
        if (mode == newMode) return
        val wasOn = _radioOn.value
        if (wasOn) stopRadio()
        transport = null
        mode = newMode
        _transportMode.value = newMode
        log(
            when (newMode) {
                TransportMode.BLE -> "Транспорт: BLE + RFCOMM (без сервисов Google)"
                TransportMode.LAN -> "Транспорт: локальная сеть Wi-Fi / хотспот (TCP)"
            }
        )
        if (wasOn) startRadio()
    }

    fun toggleRadio() {
        if (_radioOn.value) stopRadio() else startRadio()
    }

    fun restartRadio() {
        if (!_radioOn.value) {
            startRadio()
            return
        }
        transport?.restart()
    }

    fun startRadio() {
        if (transport == null) {
            transport = when (mode) {
                TransportMode.BLE -> BleMeshTransport(
                    context = appContext,
                    serviceName = SERVICE_NAME,
                    localTag = BleAdvertCodec.tagOf(identity.nodeId),
                    onPayload = { bytes -> router.handleIncoming(bytes) },
                    onStatus = ::applyStatus,
                    onConnected = ::onLinkUp,
                    onLog = { message -> log(message) },
                )
                TransportMode.LAN -> LanTransport(
                    nodeLabel = "${displayName()}-${identity.nodeId.take(4)}",
                    onPayload = { bytes -> router.handleIncoming(bytes) },
                    onStatus = ::applyStatus,
                    onConnected = ::onLinkUp,
                    onLog = { message -> log(message) },
                )
            }
        }
        transport?.start()
        if (mode == TransportMode.LAN) acquireMulticastLock()
        _radioOn.value = true
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        try {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("meshchat-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            log("Не удалось включить multicast: ${e.message}")
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    fun connectLanPeer(address: String): Boolean {
        val lan = transport as? LanTransport ?: run {
            log("Сначала включите радио в режиме «Wi-Fi / TCP»")
            return false
        }
        val parts = address.trim().split(":")
        val host = parts.getOrNull(0)?.trim().orEmpty()
        val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: LanTransport.DEFAULT_TCP_PORT
        if (host.isEmpty()) {
            log("Укажите адрес вида 192.168.0.10:45789")
            return false
        }
        val ok = lan.connectTo(host, port, host)
        log(if (ok) "Подключаюсь к $host:$port" else "Не удалось подключиться к $host:$port")
        bump()
        return ok
    }

    private fun applyStatus(status: TransportStatus) {
        _transport.value = RadioEnvironment.apply(appContext, status)
    }

    private fun onLinkUp() {
        val sent = router.flushBuffer()
        log("Связь установлена: отправлено из буфера пакетов — $sent")
        bump()
    }

    fun stopRadio() {
        transport?.stop()
        releaseMulticastLock()
        _radioOn.value = false
        _transport.value = RadioEnvironment.apply(appContext, TransportStatus())
    }

    fun tick() {
        if (!initialized) return
        router.tick()
        bump()
    }

    fun addContactFromQr(raw: String): ContactCard? {
        val card = ContactQr.decode(raw) ?: run {
            log("QR-код не распознан как ключ MeshChat")
            return null
        }
        if (card.nodeId == identity.nodeId) {
            log("Это ваш собственный ключ")
            return null
        }
        repository.upsertContact(card, System.currentTimeMillis())
        log("Контакт добавлен: ${card.displayName}")
        bump()
        return card
    }

    fun sendText(contactId: Long, text: String): Boolean {
        val card = repository.cardOf(contactId) ?: run {
            log("Контакт не найден")
            return false
        }
        if (text.isBlank()) return false
        val packet = router.composeText(card, text)
        repository.insertMessage(
            packet = packet,
            contactId = contactId,
            direction = "OUTGOING",
            plaintext = text,
            status = "QUEUED",
            now = packet.createdAt,
        )
        log("Сообщение зашифровано и поставлено в очередь (TTL=${packet.ttl})")
        bump()
        return true
    }

    fun bump() {
        _revision.value = _revision.value + 1
    }

    fun log(message: String) {
        val line = "${timeFormat.format(Date())}  $message"
        _log.value = (_log.value + line).takeLast(LOG_LIMIT)
    }

    private class Callbacks(private val runtime: MeshRuntime) : RouterCallbacks {
        override fun onMessageReceived(packet: MeshPacket, plaintext: String?) {
            val repo = runtime.repository
            var contactId: Long? = repo.contactByNodeId(packet.senderId)?.contactId
            if (contactId == null) {

                val card = ContactCard(
                    nodeId = packet.senderId,
                    x25519Public = packet.senderX25519Pub,
                    ed25519Public = packet.senderEd25519Pub,
                    displayName = "Узел ${packet.senderId.take(6)}",
                )
                contactId = repo.upsertContact(card, System.currentTimeMillis())
                runtime.log("Новый собеседник: ${card.displayName}")
            }
            val validContactId = contactId?.takeIf { it > 0 }
            repo.insertMessage(
                packet = packet,
                contactId = validContactId,
                direction = "INCOMING",
                plaintext = plaintext ?: "«не удалось расшифровать»",
                status = "DELIVERED",
                now = System.currentTimeMillis(),
            )
            runtime.log("Получено сообщение от ${packet.senderId.take(6)} (TTL=${packet.ttl})")
            runtime.bump()
        }

        override fun onAckReceived(ackFor: String?, from: String) {
            if (ackFor == null) return
            val now = System.currentTimeMillis()
            runtime.repository.markDelivered(ackFor, now)
            runtime.repository.contactByNodeId(from)?.let { contact ->
                runtime.repository.addReceipt(ackFor, contact.contactId, now, null)
            }
            runtime.log("Квитанция ACK от ${from.take(6)}: доставлено")
            runtime.bump()
        }

        override fun onOutgoingAccepted(packet: MeshPacket) = Unit
    }
}
