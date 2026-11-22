package ru.sibsiu.meshchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.crypto.Identity
import ru.sibsiu.meshchat.mesh.ACK_TIMEOUT_MS
import ru.sibsiu.meshchat.mesh.Clock
import ru.sibsiu.meshchat.mesh.MAX_ATTEMPTS
import ru.sibsiu.meshchat.mesh.MeshRouter
import ru.sibsiu.meshchat.mesh.Outcome
import ru.sibsiu.meshchat.mesh.PacketSink
import ru.sibsiu.meshchat.mesh.RouterCallbacks
import ru.sibsiu.meshchat.mesh.SeenStore
import ru.sibsiu.meshchat.mesh.TransitStore
import ru.sibsiu.meshchat.protocol.Base64Url
import ru.sibsiu.meshchat.protocol.DEFAULT_TTL
import ru.sibsiu.meshchat.protocol.MeshPacket
import ru.sibsiu.meshchat.protocol.PacketCodec

class MeshRouterTest {

    private class TestClock(var t: Long = 1_700_000_000_000L) : Clock {
        override fun now(): Long = t
    }

    private class MemSeen : SeenStore {
        private val ids = HashMap<String, Long>()
        override fun isSeen(packetId: String): Boolean = ids.containsKey(packetId)
        override fun markSeen(packetId: String, at: Long) {
            ids[packetId] = at
        }
        fun size(): Int = ids.size
    }

    private class MemTransit : TransitStore {
        private val items = LinkedHashMap<String, MeshPacket>()
        override fun put(packet: MeshPacket) {
            items[packet.packetId] = packet
        }
        override fun all(): List<MeshPacket> = items.values.toList()
        override fun remove(packetId: String) {
            items.remove(packetId)
        }
        override fun purgeExpired(now: Long) {
            val stale = items.values.filter { it.expiresAt < now }.map { it.packetId }
            stale.forEach { items.remove(it) }
        }
        fun size(): Int = items.size
    }

    private class TestNode(private val clock: TestClock, private val label: String) {
        val identity: Identity = Identity.generate()
        val seen = MemSeen()
        val transit = MemTransit()
        val inbox = mutableListOf<String?>()
        val acks = mutableListOf<String>()
        val outbox = mutableListOf<ByteArray>()

        var hasLink: Boolean = true

        val router: MeshRouter = MeshRouter(
            identity = identity,
            clock = clock,
            seen = seen,
            transit = transit,
            sink = object : PacketSink {
                override fun broadcast(packetBytes: ByteArray): Boolean {
                    if (!hasLink) return false
                    outbox.add(packetBytes)
                    return true
                }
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

        fun lastBroadcast(): ByteArray = outbox[outbox.size - 1]
    }

    private fun network(): Triple<TestNode, TestNode, TestNode> {
        val clock = TestClock()
        return Triple(
            TestNode(clock, "Узел-1"),
            TestNode(clock, "Узел-2"),
            TestNode(clock, "Узел-3"),
        )
    }

    @Test
    fun messageTravelsThroughRelayAndAckReturns() {
        val (a, b, c) = network()
        val text = "Координаты: 53.76N 87.13E"

        val packet = a.router.composeText(c.card(), text)
        assertEquals("прямой радиосвязи A и C нет — пакет ушёл в эфир", 1, a.outbox.size)
        assertEquals(DEFAULT_TTL, packet.ttl)

        assertEquals(Outcome.FORWARDED, b.router.handleIncoming(a.lastBroadcast()))
        assertEquals("пакет сохранён в транзитном буфере", 1, b.transit.size())

        assertEquals(Outcome.DELIVERED, c.router.handleIncoming(a.lastBroadcast()))
        assertEquals(listOf(text), c.inbox)

        val ack = c.lastBroadcast()
        assertEquals(Outcome.FORWARDED, b.router.handleIncoming(ack))
        assertEquals(Outcome.DELIVERED, a.router.handleIncoming(ack))
        assertEquals(listOf(packet.packetId), a.acks)
        assertEquals("после ACK исходящий пакет убран из буфера", 0, a.transit.size())
    }

    @Test
    fun relayCannotReadPlaintext() {
        val (a, b, c) = network()
        a.router.composeText(c.card(), "совершенно секретно")
        val onWire = String(a.lastBroadcast(), Charsets.UTF_8)
        assertFalse("ретранслятор не должен видеть открытый текст", onWire.contains("совершенно секретно"))
        b.router.handleIncoming(a.lastBroadcast())
        assertTrue(b.inbox.isEmpty())
    }

    @Test
    fun duplicatePacketIsDropped() {
        val (a, _, c) = network()
        a.router.composeText(c.card(), "одно и то же")
        val raw = a.lastBroadcast()
        assertEquals(Outcome.DELIVERED, c.router.handleIncoming(raw))
        assertEquals(Outcome.DROPPED_DUPLICATE, c.router.handleIncoming(raw))
        assertEquals(1, c.inbox.size)
    }

    @Test
    fun ownPacketReturningThroughLoopIsDropped() {
        val (a, _, c) = network()
        a.router.composeText(c.card(), "петля")

        assertEquals(Outcome.DROPPED_DUPLICATE, a.router.handleIncoming(a.lastBroadcast()))
    }

    @Test
    fun exhaustedTtlIsDropped() {
        val (a, b, c) = network()
        val packet = a.router.composeText(c.card(), "на пределе")
        val zeroTtl = PacketCodec.encodeToBytes(packet.copy(ttl = 0))
        assertEquals(Outcome.DROPPED_TTL, b.router.handleIncoming(zeroTtl))
        assertEquals(0, b.transit.size())
    }

    @Test
    fun forgedPayloadIsRejected() {
        val (a, b, c) = network()
        val packet = a.router.composeText(c.card(), "подлинное")
        val forged = PacketCodec.encodeToBytes(
            packet.copy(payload = Base64Url.encode(ByteArray(32) { 9 }))
        )
        assertEquals(Outcome.DROPPED_BAD_SIGNATURE, b.router.handleIncoming(forged))
        assertEquals(Outcome.DROPPED_BAD_SIGNATURE, c.router.handleIncoming(forged))
    }

    @Test
    fun expiredPacketIsDropped() {
        val (a, _, c) = network()
        val packet = a.router.composeText(c.card(), "устаревшее")
        val clock = TestClock()

        clock.t = packet.expiresAt + 1
        val node = TestNode(clock, "Узел-4")
        assertEquals(Outcome.DROPPED_EXPIRED, node.router.handleIncoming(a.lastBroadcast()))
    }

    @Test
    fun unacknowledgedPacketIsRetriedThenDropped() {
        val clock = TestClock()
        val a = TestNode(clock, "Узел-1")
        val b = TestNode(clock, "Узел-2")
        a.router.composeText(b.card(), "без квитанции")
        assertEquals(1, a.outbox.size)

        clock.t += ACK_TIMEOUT_MS * 2 + 1
        a.router.tick()
        assertTrue("ожидался повтор передачи", a.outbox.size >= 2)

        repeat(MAX_ATTEMPTS + 2) {
            clock.t += ACK_TIMEOUT_MS * 32
            a.router.tick()
        }
        assertEquals("после исчерпания попыток пакет убирается из буфера", 0, a.transit.size())
    }

    @Test
    fun packetSurvivesWithoutLinkAndIsFlushedWhenLinkAppears() {
        val clock = TestClock()
        val a = TestNode(clock, "Узел-1")
        val b = TestNode(clock, "Узел-2")

        a.hasLink = false
        a.router.composeText(b.card(), "в очереди без связи")
        assertEquals("в эфир ничего не ушло", 0, a.outbox.size)
        assertEquals(1, a.transit.size())

        repeat(10) {
            clock.t += ACK_TIMEOUT_MS * 32
            a.router.tick()
        }
        assertEquals("без связи пакет остаётся в буфере", 1, a.transit.size())

        a.hasLink = true
        assertEquals(1, a.router.flushBuffer())
        assertEquals(Outcome.DELIVERED, b.router.handleIncoming(a.outbox[0]))
        assertEquals(listOf("в очереди без связи"), b.inbox)
    }
}
