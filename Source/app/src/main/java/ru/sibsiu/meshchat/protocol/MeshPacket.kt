package ru.sibsiu.meshchat.protocol

import ru.sibsiu.meshchat.crypto.Identity
import java.util.Base64

const val PACKET_VERSION = 1
const val TYPE_MSG = "MSG"
const val TYPE_ACK = "ACK"
const val CONTENT_TEXT = "text/plain"
const val CONTENT_ACK = "ack"

const val DEFAULT_TTL = 5

const val SEEN_RETENTION_MS = 24L * 60 * 60 * 1000

data class MeshPacket(
    val packetId: String,
    val type: String,
    val senderId: String,
    val senderEd25519Pub: String,
    val senderX25519Pub: String,
    val receiverId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val contentType: String,
    val payload: String?,
    val salt: String?,
    val nonce: String?,
    val ackFor: String?,
    val ttl: Int,
    val signature: String?,
    val version: Int = PACKET_VERSION,
) {
    val isAck: Boolean get() = type == TYPE_ACK

    fun signingInput(): ByteArray {
        val sb = StringBuilder()
        fun f(name: String, value: String?) {
            val v = value ?: ""
            sb.append(name).append('=').append(v.length).append(':').append(v).append('\n')
        }
        f("v", version.toString())
        f("id", packetId)
        f("type", type)
        f("s", senderId)
        f("spk", senderEd25519Pub)
        f("xpk", senderX25519Pub)
        f("r", receiverId)
        f("created", createdAt.toString())
        f("expires", expiresAt.toString())
        f("ct", contentType)
        f("payload", payload)
        f("salt", salt)
        f("nonce", nonce)
        f("ackFor", ackFor)
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun aad(): ByteArray =
        "$packetId|$senderId|$receiverId".toByteArray(Charsets.UTF_8)
}

object Base64Url {
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun encode(bytes: ByteArray): String = enc.encodeToString(bytes)
    fun decode(s: String): ByteArray = dec.decode(s)
}

object PacketSigner {

    @Throws(Exception::class)
    fun sign(packet: MeshPacket, identity: Identity): MeshPacket {
        val sig = identity.sign(packet.signingInput())
        return packet.copy(signature = Base64Url.encode(sig))
    }

    fun verify(packet: MeshPacket): Boolean {
        val sigB64 = packet.signature ?: return false
        return try {
            val edPub = Base64Url.decode(packet.senderEd25519Pub)
            if (edPub.size != 32) return false
            if (Identity.nodeIdOf(edPub) != packet.senderId) return false
            Identity.verify(edPub, Base64Url.decode(sigB64), packet.signingInput())
        } catch (e: Exception) {
            false
        }
    }
}
