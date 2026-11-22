package ru.sibsiu.meshchat.mesh

import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.crypto.Identity
import ru.sibsiu.meshchat.crypto.SealedMessage
import ru.sibsiu.meshchat.protocol.Base64Url
import ru.sibsiu.meshchat.protocol.CONTENT_ACK
import ru.sibsiu.meshchat.protocol.CONTENT_TEXT
import ru.sibsiu.meshchat.protocol.DEFAULT_TTL
import ru.sibsiu.meshchat.protocol.MeshPacket
import ru.sibsiu.meshchat.protocol.PacketCodec
import ru.sibsiu.meshchat.protocol.PacketSigner
import ru.sibsiu.meshchat.protocol.SEEN_RETENTION_MS
import ru.sibsiu.meshchat.protocol.TYPE_ACK
import ru.sibsiu.meshchat.protocol.TYPE_MSG
import java.util.UUID

const val MAX_ATTEMPTS = 3

const val ACK_TIMEOUT_MS = 5_000L

class MeshRouter(
    private val identity: Identity,
    private val clock: Clock,
    private val seen: SeenStore,
    private val transit: TransitStore,
    private val sink: PacketSink,
    private val callbacks: RouterCallbacks,
) {

    private class Attempt(var count: Int, var lastSentAt: Long)

    private val attempts = HashMap<String, Attempt>()

    fun composeText(receiver: ContactCard, text: String): MeshPacket {
        val now = clock.now()
        val base = newPacket(
            type = TYPE_MSG,
            receiverId = receiver.nodeId,
            createdAt = now,
            expiresAt = now + SEEN_RETENTION_MS,
            contentType = CONTENT_TEXT,
            payload = null,
            salt = null,
            nonce = null,
            ackFor = null,
        )

        val sealed = identity.sealFor(
            peerX25519Public = Base64Url.decode(receiver.x25519Public),
            plaintext = text.toByteArray(Charsets.UTF_8),
            aad = base.aad(),
        )

        val signed = PacketSigner.sign(
            base.copy(
                payload = Base64Url.encode(sealed.ciphertext),
                salt = Base64Url.encode(sealed.salt),
                nonce = Base64Url.encode(sealed.nonce),
            ),
            identity,
        )

        seen.markSeen(signed.packetId, now)
        transit.put(signed)

        val delivered = sink.broadcast(PacketCodec.encodeToBytes(signed))
        attempts[signed.packetId] = Attempt(if (delivered) 1 else 0, now)
        callbacks.onOutgoingAccepted(signed)
        return signed
    }

    fun handleIncoming(raw: ByteArray): Outcome {
        val now = clock.now()
        val packet = PacketCodec.decode(raw) ?: return Outcome.DROPPED_MALFORMED
        if (!PacketSigner.verify(packet)) return Outcome.DROPPED_BAD_SIGNATURE
        if (packet.expiresAt < now) return Outcome.DROPPED_EXPIRED

        if (packet.receiverId == identity.nodeId) {
            if (seen.isSeen(packet.packetId)) return Outcome.DROPPED_DUPLICATE
            seen.markSeen(packet.packetId, now)
            return if (packet.isAck) {
                packet.ackFor?.let {
                    transit.remove(it)
                    attempts.remove(it)
                }
                callbacks.onAckReceived(packet.ackFor, packet.senderId)
                Outcome.DELIVERED
            } else {
                val plaintext = runCatching { openPayload(packet) }
                    .map { String(it, Charsets.UTF_8) }
                    .getOrNull()
                callbacks.onMessageReceived(packet, plaintext)
                sendAckFor(packet, now)
                Outcome.DELIVERED
            }
        }

        if (seen.isSeen(packet.packetId)) return Outcome.DROPPED_DUPLICATE
        if (packet.ttl <= 0) {
            seen.markSeen(packet.packetId, now)
            return Outcome.DROPPED_TTL
        }
        seen.markSeen(packet.packetId, now)

        val forwarded = packet.copy(ttl = packet.ttl - 1)
        transit.put(forwarded)
        sink.broadcast(PacketCodec.encodeToBytes(forwarded))
        return Outcome.FORWARDED
    }

    fun openPayload(packet: MeshPacket): ByteArray {
        val salt = Base64Url.decode(requireNotNull(packet.salt) { "нет salt" })
        val nonce = Base64Url.decode(requireNotNull(packet.nonce) { "нет nonce" })
        val ciphertext = Base64Url.decode(requireNotNull(packet.payload) { "нет payload" })
        return identity.openFrom(
            peerX25519Public = Base64Url.decode(packet.senderX25519Pub),
            sealed = SealedMessage(salt, nonce, ciphertext),
            aad = packet.aad(),
        )
    }

    fun tick() {
        val now = clock.now()
        transit.purgeExpired(now)

        for (packet in transit.all()) {
            if (packet.expiresAt < now) {
                transit.remove(packet.packetId)
                attempts.remove(packet.packetId)
                continue
            }
            val mine = packet.senderId == identity.nodeId
            val attempt = attempts.getOrPut(packet.packetId) { Attempt(0, 0L) }
            val backoff = ACK_TIMEOUT_MS shl attempt.count.coerceAtMost(4)
            if (now - attempt.lastSentAt < backoff) continue
            if (mine && attempt.count >= MAX_ATTEMPTS) {
                transit.remove(packet.packetId)
                attempts.remove(packet.packetId)
                continue
            }

            if (sink.broadcast(PacketCodec.encodeToBytes(packet))) {
                attempt.count += 1
                attempt.lastSentAt = now
            }
        }
    }

    fun flushBuffer(): Int {
        var sent = 0
        val now = clock.now()
        for (packet in transit.all()) {
            if (packet.expiresAt < now) continue
            if (sink.broadcast(PacketCodec.encodeToBytes(packet))) {
                sent += 1
                attempts.getOrPut(packet.packetId) { Attempt(0, 0L) }.lastSentAt = now
            }
        }
        return sent
    }

    fun pendingCount(): Int = transit.all().size

    private fun sendAckFor(received: MeshPacket, now: Long) {
        val ack = PacketSigner.sign(
            newPacket(
                type = TYPE_ACK,
                receiverId = received.senderId,
                createdAt = now,
                expiresAt = received.expiresAt,
                contentType = CONTENT_ACK,
                payload = null,
                salt = null,
                nonce = null,
                ackFor = received.packetId,
            ),
            identity,
        )
        seen.markSeen(ack.packetId, now)
        transit.put(ack)
        sink.broadcast(PacketCodec.encodeToBytes(ack))
    }

    private fun newPacket(
        type: String,
        receiverId: String,
        createdAt: Long,
        expiresAt: Long,
        contentType: String,
        payload: String?,
        salt: String?,
        nonce: String?,
        ackFor: String?,
    ): MeshPacket = MeshPacket(
        packetId = UUID.randomUUID().toString(),
        type = type,
        senderId = identity.nodeId,
        senderEd25519Pub = Base64Url.encode(identity.ed25519Public),
        senderX25519Pub = Base64Url.encode(identity.x25519Public),
        receiverId = receiverId,
        createdAt = createdAt,
        expiresAt = expiresAt,
        contentType = contentType,
        payload = payload,
        salt = salt,
        nonce = nonce,
        ackFor = ackFor,
        ttl = DEFAULT_TTL,
        signature = null,
    )
}
