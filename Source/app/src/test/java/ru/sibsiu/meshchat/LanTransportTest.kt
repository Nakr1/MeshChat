package ru.sibsiu.meshchat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.crypto.Identity
import ru.sibsiu.meshchat.mesh.Clock
import ru.sibsiu.meshchat.mesh.MeshRouter
import ru.sibsiu.meshchat.mesh.PacketSink
import ru.sibsiu.meshchat.mesh.RouterCallbacks
import ru.sibsiu.meshchat.mesh.SeenStore
import ru.sibsiu.meshchat.mesh.TransitStore
import ru.sibsiu.meshchat.protocol.Base64Url
import ru.sibsiu.meshchat.protocol.MeshPacket
import ru.sibsiu.meshchat.transport.FrameCodec
import ru.sibsiu.meshchat.transport.LanTransport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class LanTransportTest {

    @Test
    fun frameCodecRoundTrip() {
        val payload = "пакет с кириллицей".toByteArray(Charsets.UTF_8)
        val framed = FrameCodec.frame(payload)
        assertEquals(FrameCodec.HEADER_SIZE + payload.size, framed.size)
        assertArrayEquals(payload, FrameCodec.readFrame(ByteArrayInputStream(framed)))
    }

    @Test
    fun frameCodecReadsSeveralFramesInARow() {
        val stream = ByteArrayOutputStream()
        FrameCodec.writeFrame(stream, "раз".toByteArray(Charsets.UTF_8))
        FrameCodec.writeFrame(stream, "два".toByteArray(Charsets.UTF_8))
        val input = ByteArrayInputStream(stream.toByteArray())
        assertEquals("раз", String(FrameCodec.readFrame(input)!!, Charsets.UTF_8))
        assertEquals("два", String(FrameCodec.readFrame(input)!!, Charsets.UTF_8))
        assertNull("поток закончился", FrameCodec.readFrame(input))
    }

    @Test
    fun frameCodecRejectsInsaneLength() {
        val broken = byteArrayOf(0x7F, -1, -1, -1, 1, 2, 3)
        var failed = false
        try {
            FrameCodec.readFrame(ByteArrayInputStream(broken))
        } catch (e: Exception) {
            failed = true
        }
        assertTrue("мусорная длина кадра должна отвергаться", failed)
    }

    private class TestClock(var t: Long = 1_700_000_000_000L) : Clock {
        override fun now(): Long = t
    }

    private class MemoryStore : SeenStore, TransitStore {
        private val seen = HashMap<String, Long>()
        private val transit = LinkedHashMap<String, MeshPacket>()

        override fun isSeen(packetId: String) = seen.containsKey(packetId)
        override fun markSeen(packetId: String, at: Long) {
            seen[packetId] = at
        }
        override fun put(packet: MeshPacket) {
            transit[packet.packetId] = packet
        }
        override fun all(): List<MeshPacket> = transit.values.toList()
        override fun remove(packetId: String) {
            transit.remove(packetId)
        }
        override fun purgeExpired(now: Long) {
            transit.values.filter { it.expiresAt < now }.map { it.packetId }
                .forEach { transit.remove(it) }
        }
    }

    private class Node(private val label: String, private val clock: TestClock) {
        val identity: Identity = Identity.generate()
        val store = MemoryStore()
        val inbox = mutableListOf<String?>()
        val acks = mutableListOf<String>()

        @Volatile
        var transport: LanTransport? = null

        val router: MeshRouter = MeshRouter(
            identity = identity,
            clock = clock,
            seen = store,
            transit = store,
            sink = object : PacketSink {
                override fun broadcast(packetBytes: ByteArray): Boolean =
                    transport?.broadcast(packetBytes) ?: false
            },
            callbacks = object : RouterCallbacks {
                override fun onMessageReceived(packet: MeshPacket, plaintext: String?) {
                    inbox.add(plaintext)
                }
                override fun onAckReceived(ackFor: String?, from: String) {
                    ackFor?.let { acks.add(it) }
                }
                override fun onOutgoingAccepted(packet: MeshPacket) = Unit
            },
        )

        fun card(): ContactCard = ContactCard(
            nodeId = identity.nodeId,
            x25519Public = Base64Url.encode(identity.x25519Public),
            ed25519Public = Base64Url.encode(identity.ed25519Public),
            displayName = label,
        )

        fun attachTransport(): LanTransport {
            val created = LanTransport(
                nodeLabel = label,
                tcpPort = 0,
                udpPort = 0,
                onPayload = { bytes -> router.handleIncoming(bytes) },
                onStatus = { },
                onConnected = { },
                onLog = { },
            )
            transport = created
            return created
        }
    }

    @Test
    fun messageAndAckTravelOverRealTcpSockets() {
        val clock = TestClock()
        val a = Node("Узел-A", clock)
        val b = Node("Узел-B", clock)

        val transportA = a.attachTransport()
        val transportB = b.attachTransport()
        transportA.start()
        transportB.start()
        assertTrue("транспорт A должен слушать порт", transportA.listeningPort > 0)

        assertTrue(
            "не удалось соединиться по loopback",
            transportB.connectTo("127.0.0.1", transportA.listeningPort, "A"),
        )

        val packet = a.router.composeText(b.card(), "привет по TCP")

        await("сообщение не дошло до B") { b.inbox.isNotEmpty() }
        assertEquals(listOf("привет по TCP"), b.inbox)

        await("квитанция не вернулась к A") { a.acks.isNotEmpty() }
        assertEquals(listOf(packet.packetId), a.acks)

        await("буфер отправителя не очистился") {
            a.store.all().none { it.packetId == packet.packetId }
        }

        transportA.stop()
        transportB.stop()
    }

    @Test
    fun withoutConnectionPacketStaysInBuffer() {
        val clock = TestClock()
        val a = Node("Узел-A", clock)
        val b = Node("Узел-B", clock)
        val transportA = a.attachTransport()
        transportA.start()

        a.router.composeText(b.card(), "в буфере")
        assertEquals("пакет должен остаться в буфере", 1, a.store.all().size)
        assertTrue(b.inbox.isEmpty())
        transportA.stop()
    }

    private fun await(reason: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(25)
        }
        throw AssertionError(reason)
    }
}
