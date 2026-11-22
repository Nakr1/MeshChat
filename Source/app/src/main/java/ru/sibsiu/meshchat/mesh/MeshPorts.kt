package ru.sibsiu.meshchat.mesh

import ru.sibsiu.meshchat.protocol.MeshPacket

interface Clock {
    fun now(): Long
}

object SystemClock : Clock {
    override fun now(): Long = System.currentTimeMillis()
}

interface PacketSink {
    fun broadcast(packetBytes: ByteArray): Boolean
}

interface SeenStore {
    fun isSeen(packetId: String): Boolean
    fun markSeen(packetId: String, at: Long)
}

interface TransitStore {
    fun put(packet: MeshPacket)
    fun all(): List<MeshPacket>
    fun remove(packetId: String)
    fun purgeExpired(now: Long)
}

interface RouterCallbacks {

    fun onMessageReceived(packet: MeshPacket, plaintext: String?)

    fun onAckReceived(ackFor: String?, from: String)

    fun onOutgoingAccepted(packet: MeshPacket)
}

enum class Outcome {
    DELIVERED,
    FORWARDED,
    DROPPED_MALFORMED,
    DROPPED_BAD_SIGNATURE,
    DROPPED_EXPIRED,
    DROPPED_DUPLICATE,
    DROPPED_TTL,
}
