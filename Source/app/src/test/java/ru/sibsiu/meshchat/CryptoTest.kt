package ru.sibsiu.meshchat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.sibsiu.meshchat.crypto.Crypto
import ru.sibsiu.meshchat.crypto.Identity

class CryptoTest {

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "").lowercase()
        return ByteArray(clean.length / 2) {
            clean.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
    }

    @Test
    fun hkdfMatchesRfc5869Vector() {
        val ikm = hex("0b".repeat(22))
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val expected = hex(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf" +
                "34007208d5b887185865"
        )
        assertArrayEquals(expected, Crypto.hkdf(ikm, salt, info, 42))
    }

    @Test
    fun aesGcmRoundTripAndTamperDetection() {
        val key = Crypto.randomBytes(32)
        val nonce = Crypto.randomBytes(12)
        val aad = "id|sender|receiver".toByteArray()
        val plaintext = "Секретное донесение".toByteArray()

        val ciphertext = Crypto.seal(key, nonce, plaintext, aad)
        assertArrayEquals(plaintext, Crypto.open(key, nonce, ciphertext, aad))

        val tampered = ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 0x01).toByte()
        var failed = false
        try {
            Crypto.open(key, nonce, tampered, aad)
        } catch (e: Exception) {
            failed = true
        }
        assertTrue("подмена шифртекста должна ломать тег", failed)
    }

    @Test
    fun x25519SharedSecretsAreEqual() {
        val alice = Identity.generate()
        val bob = Identity.generate()
        assertArrayEquals(
            alice.sharedSecret(bob.x25519Public),
            bob.sharedSecret(alice.x25519Public),
        )
    }

    @Test
    fun sealedMessageOpensOnlyForAddressedPeer() {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val eve = Identity.generate()
        val aad = "packet|a|b".toByteArray()

        val sealed = alice.sealFor(bob.x25519Public, "привет".toByteArray(), aad)
        assertEquals(
            "привет",
            String(bob.openFrom(alice.x25519Public, sealed, aad)),
        )

        var failed = false
        try {
            eve.openFrom(alice.x25519Public, sealed, aad)
        } catch (e: Exception) {
            failed = true
        }
        assertTrue("посторонний узел не должен расшифровать", failed)
    }

    @Test
    fun ed25519SignatureVerifiesAndRejectsTampering() {
        val identity = Identity.generate()
        val message = "подписываемый пакет".toByteArray()
        val signature = identity.sign(message)

        assertTrue(Identity.verify(identity.ed25519Public, signature, message))
        assertFalse(
            Identity.verify(identity.ed25519Public, signature, "другой пакет".toByteArray())
        )
    }

    @Test
    fun nodeIdIsDerivedFromPublicKey() {
        val identity = Identity.generate()
        assertEquals(identity.nodeId, Identity.nodeIdOf(identity.ed25519Public))
        assertEquals(22, identity.nodeId.length)
    }
}
