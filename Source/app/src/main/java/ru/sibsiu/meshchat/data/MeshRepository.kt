package ru.sibsiu.meshchat.data

import android.content.ContentValues
import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.mesh.SeenStore
import ru.sibsiu.meshchat.mesh.TransitStore
import ru.sibsiu.meshchat.protocol.MeshPacket
import ru.sibsiu.meshchat.protocol.PacketCodec

data class MessageRow(
    val messageId: String,
    val nodeId: String?,
    val direction: String,
    val text: String,
    val status: String,
    val createdAt: Long,
)

data class ContactRow(
    val contactId: Long,
    val nodeId: String,
    val displayName: String,
    val ed25519Public: String,
    val x25519Public: String,
)

class MeshRepository(private val db: MeshDb) : SeenStore, TransitStore {

    fun saveProfile(
        nodeId: String,
        ed25519Public: String,
        x25519Public: String,
        keyAlias: String,
        displayName: String,
        createdAt: Long,
    ) {

        val exists = db.readableDatabase
            .rawQuery("SELECT 1 FROM profile WHERE node_id = ? LIMIT 1", arrayOf(nodeId))
            .use { it.moveToFirst() }
        if (exists) return
        val values = ContentValues().apply {
            put("node_id", nodeId)
            put("ed25519_public", ed25519Public)
            put("x25519_public", x25519Public)
            put("private_key_alias", keyAlias)
            put("display_name", displayName)
            put("created_at", createdAt)
        }
        db.writableDatabase.insertWithOnConflict(
            "profile", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    fun profileDisplayName(): String? = db.readableDatabase
        .rawQuery("SELECT display_name FROM profile LIMIT 1", null)
        .use { if (it.moveToFirst()) it.getString(0) else null }

    fun upsertContact(card: ContactCard, now: Long): Long {

        val existing = contactByNodeId(card.nodeId)
        if (existing != null) {
            val update = ContentValues().apply {
                put("display_name", card.displayName)
                put("ed25519_public", card.ed25519Public)
                put("x25519_public", card.x25519Public)
                put("trust_status", "TRUSTED")
            }
            db.writableDatabase.update("contact", update, "contact_id = ?", arrayOf(existing.contactId.toString()))
            return existing.contactId
        }
        val values = ContentValues().apply {
            put("node_id", card.nodeId)
            put("display_name", card.displayName)
            put("ed25519_public", card.ed25519Public)
            put("x25519_public", card.x25519Public)
            put("trust_status", "TRUSTED")
            put("paired_at", now)
        }
        val inserted = db.writableDatabase.insertWithOnConflict(
            "contact", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE,
        )
        return if (inserted > 0) inserted else (contactByNodeId(card.nodeId)?.contactId ?: -1L)
    }

    fun contacts(): List<ContactRow> {
        val sql = "SELECT contact_id, node_id, display_name, ed25519_public, x25519_public " +
            "FROM contact ORDER BY display_name"
        return db.readableDatabase.rawQuery(sql, null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ContactRow(
                            contactId = c.getLong(0),
                            nodeId = c.getString(1),
                            displayName = c.getString(2),
                            ed25519Public = c.getString(3),
                            x25519Public = c.getString(4),
                        )
                    )
                }
            }
        }
    }

    fun contactByNodeId(nodeId: String): ContactRow? {
        val sql = "SELECT contact_id, node_id, display_name, ed25519_public, x25519_public " +
            "FROM contact WHERE node_id = ? LIMIT 1"
        return db.readableDatabase.rawQuery(sql, arrayOf(nodeId)).use { c ->
            if (!c.moveToFirst()) return null
            ContactRow(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4))
        }
    }

    fun cardOf(contactId: Long): ContactCard? = db.readableDatabase
        .rawQuery(
            "SELECT node_id, x25519_public, ed25519_public, display_name FROM contact WHERE contact_id = ?",
            arrayOf(contactId.toString()),
        )
        .use { c ->
            if (!c.moveToFirst()) return null
            ContactCard(c.getString(0), c.getString(1), c.getString(2), c.getString(3))
        }

    fun insertMessage(
        packet: MeshPacket,
        contactId: Long?,
        direction: String,
        plaintext: String?,
        status: String,
        now: Long,
    ) {
        val values = ContentValues().apply {
            put("message_id", packet.packetId)
            if (contactId != null) put("contact_id", contactId)
            put("direction", direction)
            put("content_type", packet.contentType)
            put("plaintext", plaintext)
            put("payload", packet.payload)
            put("salt", packet.salt)
            put("nonce", packet.nonce)
            put("signature", packet.signature)
            put("status", status)
            put("created_at", now)
        }
        db.writableDatabase.insertWithOnConflict(
            "message", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    fun markDelivered(messageId: String, now: Long) {
        val values = ContentValues().apply {
            put("status", "DELIVERED")
            put("delivered_at", now)
        }
        db.writableDatabase.update("message", values, "message_id = ?", arrayOf(messageId))
    }

    fun markStatus(messageId: String, status: String) {
        val values = ContentValues().apply { put("status", status) }
        db.writableDatabase.update("message", values, "message_id = ?", arrayOf(messageId))
    }

    fun addReceipt(messageId: String, contactId: Long, now: Long, signature: String?) {
        val values = ContentValues().apply {
            put("message_id", messageId)
            put("contact_id", contactId)
            put("receipt_type", "ACK")
            put("received_at", now)
            put("signature", signature)
        }
        db.writableDatabase.insertWithOnConflict(
            "receipt", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun history(contactId: Long): List<MessageRow> {
        val sql = """
            SELECT m.message_id, c.node_id, m.direction, m.plaintext, m.status, m.created_at, m.payload
            FROM message m LEFT JOIN contact c ON c.contact_id = m.contact_id
            WHERE m.contact_id = ?
            ORDER BY m.created_at ASC
        """.trimIndent()
        return db.readableDatabase.rawQuery(sql, arrayOf(contactId.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        MessageRow(
                            messageId = c.getString(0),
                            nodeId = if (c.isNull(1)) null else c.getString(1),
                            direction = c.getString(2),
                            text = if (c.isNull(3)) "«зашифровано»" else c.getString(3),
                            status = c.getString(4),
                            createdAt = c.getLong(5),
                        )
                    )
                }
            }
        }
    }

    fun lastMessagePerContact(): Map<Long, MessageRow> {
        val sql = """
            SELECT m.contact_id, m.message_id, c.node_id, m.direction, m.plaintext, m.status, m.created_at
            FROM message m
            JOIN contact c ON c.contact_id = m.contact_id
            WHERE m.created_at = (
                SELECT MAX(m2.created_at) FROM message m2 WHERE m2.contact_id = m.contact_id
            )
        """.trimIndent()
        return db.readableDatabase.rawQuery(sql, null).use { c ->
            val out = LinkedHashMap<Long, MessageRow>()
            while (c.moveToNext()) {
                out[c.getLong(0)] = MessageRow(
                    messageId = c.getString(1),
                    nodeId = c.getString(2),
                    direction = c.getString(3),
                    text = if (c.isNull(4)) "«зашифровано»" else c.getString(4),
                    status = c.getString(5),
                    createdAt = c.getLong(6),
                )
            }
            out
        }
    }

    override fun isSeen(packetId: String): Boolean = db.readableDatabase
        .rawQuery("SELECT 1 FROM seen_packet WHERE packet_id = ? LIMIT 1", arrayOf(packetId))
        .use { it.moveToFirst() }

    override fun markSeen(packetId: String, at: Long) {
        val values = ContentValues().apply {
            put("packet_id", packetId)
            put("received_at", at)
        }
        db.writableDatabase.insertWithOnConflict(
            "seen_packet", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    override fun put(packet: MeshPacket) {
        val values = ContentValues().apply {
            put("packet_id", packet.packetId)
            put("ttl", packet.ttl)
            put("payload", packet.payload)
            put("signature", packet.signature)
            put("raw", PacketCodec.encode(packet))
            put("received_at", packet.createdAt)
            put("expires_at", packet.expiresAt)
        }
        db.writableDatabase.insertWithOnConflict(
            "transit_packet", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun all(): List<MeshPacket> = db.readableDatabase
        .rawQuery("SELECT raw FROM transit_packet ORDER BY received_at ASC", null)
        .use { c ->
            buildList {
                while (c.moveToNext()) {
                    PacketCodec.decode(c.getString(0))?.let { add(it) }
                }
            }
        }

    override fun remove(packetId: String) {
        db.writableDatabase.delete("transit_packet", "packet_id = ?", arrayOf(packetId))
    }

    override fun purgeExpired(now: Long) {
        db.writableDatabase.delete("transit_packet", "expires_at < ?", arrayOf(now.toString()))

        db.writableDatabase.delete(
            "seen_packet",
            "received_at < ?",
            arrayOf((now - ru.sibsiu.meshchat.protocol.SEEN_RETENTION_MS).toString()),
        )
    }
}
