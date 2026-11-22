package ru.sibsiu.meshchat.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class MeshDb(context: Context) : SQLiteOpenHelper(context, NAME, null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE profile (
                profile_id        INTEGER PRIMARY KEY AUTOINCREMENT,
                node_id           TEXT    NOT NULL UNIQUE,
                ed25519_public    TEXT    NOT NULL,
                x25519_public     TEXT    NOT NULL,
                private_key_alias TEXT    NOT NULL,
                display_name      TEXT    NOT NULL,
                created_at        INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE setting (
                profile_id    INTEGER NOT NULL,
                setting_key   TEXT    NOT NULL,
                setting_value TEXT    NOT NULL,
                PRIMARY KEY (profile_id, setting_key),
                FOREIGN KEY (profile_id) REFERENCES profile(profile_id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE contact (
                contact_id         INTEGER PRIMARY KEY AUTOINCREMENT,
                node_id            TEXT    NOT NULL UNIQUE,
                display_name       TEXT    NOT NULL,
                ed25519_public     TEXT    NOT NULL,
                x25519_public      TEXT    NOT NULL,
                trust_status       TEXT    NOT NULL DEFAULT 'TRUSTED'
                                   CHECK (trust_status IN ('TRUSTED','UNKNOWN','BLOCKED')),
                paired_at          INTEGER NOT NULL,
                last_seen_at       INTEGER
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE message (
                message_id   TEXT    PRIMARY KEY,
                contact_id   INTEGER,
                direction    TEXT    NOT NULL CHECK (direction IN ('INCOMING','OUTGOING')),
                content_type TEXT    NOT NULL,
                plaintext    TEXT,
                payload      TEXT,
                salt         TEXT,
                nonce        TEXT,
                signature    TEXT,
                status       TEXT    NOT NULL CHECK (status IN ('QUEUED','SENT','DELIVERED','FAILED')),
                created_at   INTEGER NOT NULL,
                delivered_at INTEGER,
                FOREIGN KEY (contact_id) REFERENCES contact(contact_id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE transit_packet (
                packet_id   TEXT    PRIMARY KEY,
                contact_id  INTEGER,
                ttl         INTEGER NOT NULL CHECK (ttl >= 0),
                payload     TEXT,
                signature   TEXT,
                raw         TEXT    NOT NULL,
                received_at INTEGER NOT NULL,
                expires_at  INTEGER NOT NULL,
                FOREIGN KEY (contact_id) REFERENCES contact(contact_id) ON DELETE SET NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE receipt (
                message_id   TEXT    NOT NULL,
                contact_id   INTEGER NOT NULL,
                receipt_type TEXT    NOT NULL CHECK (receipt_type IN ('ACK')),
                received_at  INTEGER NOT NULL,
                signature    TEXT,
                PRIMARY KEY (message_id, contact_id)
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE seen_packet (
                packet_id   TEXT    PRIMARY KEY,
                received_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL("CREATE INDEX idx_message_contact ON message(contact_id, created_at)")
        db.execSQL("CREATE INDEX idx_seen_received_at ON seen_packet(received_at)")
        db.execSQL("CREATE INDEX idx_transit_expires ON transit_packet(expires_at)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {

        listOf(
            "receipt", "transit_packet", "seen_packet", "message", "contact", "setting", "profile",
        ).forEach { db.execSQL("DROP TABLE IF EXISTS $it") }
        onCreate(db)
    }

    companion object {
        const val NAME = "meshchat.db"
        const val VERSION = 1
    }
}
