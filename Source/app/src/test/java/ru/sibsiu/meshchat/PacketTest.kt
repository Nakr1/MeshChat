package ru.sibsiu.meshchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.crypto.ContactQr
import ru.sibsiu.meshchat.crypto.Identity
import ru.sibsiu.meshchat.protocol.Base64Url
import ru.sibsiu.meshchat.protocol.CONTENT_TEXT
import ru.sibsiu.meshchat.protocol.DEFAULT_TTL
import ru.sibsiu.meshchat.protocol.MeshPacket
import ru.sibsiu.meshchat.protocol.PacketCodec
import ru.sibsiu.meshchat.protocol.PacketSigner
import ru.sibsiu.meshchat.protocol.TYPE_MSG

class PacketTest {

    private fun samplePacket(identity: Identity): MeshPacket = MeshPacket(
        packetId = "11111111-2222-3333-4444-555555555555",
        type = TYPE_MSG,
        senderId = identity.nodeId,
        senderEd25519Pub = Base64Url.encode(identity.ed25519Public),
        senderX25519Pub = Base64Url.encode(identity.x25519Public),
        receiverId = "receiver-node-id",
        createdAt = 1_700_000_000_000,
        expiresAt = 1_700_086_400_000,
        contentType = CONTENT_TEXT,
        payload = Base64Url.encode(ByteArray(48) { it.toByte() }),
        salt = Base64Url.encode(ByteArray(32) { 1 }),
        nonce = Base64Url.encode(ByteArray(12) { 2 }),
        ackFor = null,
        ttl = DEFAULT_TTL,
        signature = null,
    )

    @Test
    fun jsonRoundTripPreservesFields() {
        val identity = Identity.generate()
        val signed = PacketSigner.sign(samplePacket(identity), identity)

        val restored = PacketCodec.decode(PacketCodec.encode(signed))
        assertNotNull(restored)
        assertEquals(signed, restored)
    }

    @Test
    fun signedPacketVerifies() {
        val identity = Identity.generate()
        assertTrue(PacketSigner.verify(PacketSigner.sign(samplePacket(identity), identity)))
    }

    @Test
    fun ttlIsNotPartOfSignature() {
        val identity = Identity.generate()
        val signed = PacketSigner.sign(samplePacket(identity), identity)
        val forwarded = signed.copy(ttl = signed.ttl - 1)
        assertTrue("уменьшение TTL не должно ломать подпись", PacketSigner.verify(forwarded))
    }

    @Test
    fun payloadTamperingBreaksSignature() {
        val identity = Identity.generate()
        val signed = PacketSigner.sign(samplePacket(identity), identity)
        val tampered = signed.copy(payload = Base64Url.encode(ByteArray(48) { 7 }))
        assertFalse("подмена полезной нагрузки должна ломать подпись", PacketSigner.verify(tampered))
    }

    @Test
    fun foreignSenderIdIsRejected() {
        val identity = Identity.generate()
        val impostor = Identity.generate()
        val signed = PacketSigner.sign(samplePacket(identity), identity)

        val forged = signed.copy(senderId = impostor.nodeId)
        assertFalse(PacketSigner.verify(forged))
    }

    @Test
    fun contactQrRoundTrip() {
        val identity = Identity.generate()
        val card = ContactQr.cardOf(identity, "Бригада-1")
        val decoded = ContactQr.decode(ContactQr.encode(card))
        assertEquals(card, decoded)
    }

    @Test
    fun contactQrRejectsInconsistentNodeId() {
        val identity = Identity.generate()
        val card = ContactQr.cardOf(identity, "Бригада-1")
        val broken: ContactCard = card.copy(nodeId = "AAAAAAAAAAAAAAAAAAAAAA")
        assertEquals(null, ContactQr.decode(ContactQr.encode(broken)))
    }
}
