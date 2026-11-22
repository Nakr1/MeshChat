package ru.sibsiu.meshchat.protocol

import org.json.JSONObject

object PacketCodec {

    fun encode(p: MeshPacket): String {
        val o = JSONObject()
        o.put("v", p.version)
        o.put("id", p.packetId)
        o.put("type", p.type)
        o.put("s", p.senderId)
        o.put("spk", p.senderEd25519Pub)
        o.put("xpk", p.senderX25519Pub)
        o.put("r", p.receiverId)
        o.put("created", p.createdAt)
        o.put("expires", p.expiresAt)
        o.put("ct", p.contentType)
        o.put("payload", p.payload ?: JSONObject.NULL)
        o.put("salt", p.salt ?: JSONObject.NULL)
        o.put("nonce", p.nonce ?: JSONObject.NULL)
        o.put("ackFor", p.ackFor ?: JSONObject.NULL)
        o.put("ttl", p.ttl)
        o.put("sig", p.signature ?: JSONObject.NULL)
        return o.toString()
    }

    fun encodeToBytes(p: MeshPacket): ByteArray = encode(p).toByteArray(Charsets.UTF_8)

    fun decode(raw: String): MeshPacket? = try {
        val o = JSONObject(raw)
        fun optStr(key: String): String? = if (o.isNull(key)) null else o.getString(key)
        MeshPacket(
            version = o.optInt("v", PACKET_VERSION),
            packetId = o.getString("id"),
            type = o.getString("type"),
            senderId = o.getString("s"),
            senderEd25519Pub = o.getString("spk"),
            senderX25519Pub = o.getString("xpk"),
            receiverId = o.getString("r"),
            createdAt = o.getLong("created"),
            expiresAt = o.getLong("expires"),
            contentType = o.getString("ct"),
            payload = optStr("payload"),
            salt = optStr("salt"),
            nonce = optStr("nonce"),
            ackFor = optStr("ackFor"),
            ttl = o.getInt("ttl"),
            signature = optStr("sig"),
        ).takeIf { it.version == PACKET_VERSION }
    } catch (e: Exception) {
        null
    }

    fun decode(raw: ByteArray): MeshPacket? = decode(String(raw, Charsets.UTF_8))
}
