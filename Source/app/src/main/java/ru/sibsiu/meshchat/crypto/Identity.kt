package ru.sibsiu.meshchat.crypto

import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import com.google.crypto.tink.subtle.X25519
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64

private const val INFO_MESSAGE = "meshchat/v1/message"

class Identity private constructor(
    val x25519Private: ByteArray,
    val x25519Public: ByteArray,
    val ed25519Private: ByteArray,
    val ed25519Public: ByteArray,
) {

    val nodeId: String = nodeIdOf(ed25519Public)

    fun sharedSecret(peerX25519Public: ByteArray): ByteArray =
        X25519.computeSharedSecret(x25519Private, peerX25519Public)

    fun sealFor(peerX25519Public: ByteArray, plaintext: ByteArray, aad: ByteArray): SealedMessage {
        val salt = Crypto.randomBytes(Crypto.SALT_LEN)
        val nonce = Crypto.randomBytes(Crypto.NONCE_LEN)
        val key = Crypto.hkdf(sharedSecret(peerX25519Public), salt, INFO_MESSAGE.toByteArray())
        val ciphertext = Crypto.seal(key, nonce, plaintext, aad)
        return SealedMessage(salt, nonce, ciphertext)
    }

    fun openFrom(peerX25519Public: ByteArray, sealed: SealedMessage, aad: ByteArray): ByteArray {
        val key = Crypto.hkdf(sharedSecret(peerX25519Public), sealed.salt, INFO_MESSAGE.toByteArray())
        return Crypto.open(key, sealed.nonce, sealed.ciphertext, aad)
    }

    @Throws(GeneralSecurityException::class)
    fun sign(data: ByteArray): ByteArray = Ed25519Sign(ed25519Private).sign(data)

    companion object {
        private const val NODE_ID_BYTES = 16

        fun generate(): Identity {
            val xPriv = X25519.generatePrivateKey()
            val kp = Ed25519Sign.KeyPair.newKeyPair()
            return Identity(
                x25519Private = xPriv,
                x25519Public = X25519.publicFromPrivate(xPriv),
                ed25519Private = kp.privateKey,
                ed25519Public = kp.publicKey,
            )
        }

        fun fromPrivateKeys(x25519Private: ByteArray, ed25519Private: ByteArray): Identity {
            val kp = Ed25519Sign.KeyPair.newKeyPairFromSeed(ed25519Private)
            return Identity(
                x25519Private = x25519Private,
                x25519Public = X25519.publicFromPrivate(x25519Private),
                ed25519Private = ed25519Private,
                ed25519Public = kp.publicKey,
            )
        }

        fun nodeIdOf(ed25519Public: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(ed25519Public)
            return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(digest.copyOf(NODE_ID_BYTES))
        }

        fun verify(ed25519Public: ByteArray, signature: ByteArray, data: ByteArray): Boolean =
            try {
                Ed25519Verify(ed25519Public).verify(signature, data)
                true
            } catch (e: GeneralSecurityException) {
                false
            }
    }
}

data class SealedMessage(val salt: ByteArray, val nonce: ByteArray, val ciphertext: ByteArray) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

data class ContactCard(
    val nodeId: String,
    val x25519Public: String,
    val ed25519Public: String,
    val displayName: String,
)

object ContactQr {
    const val PREFIX = "MESH1:"

    private fun b64(bytes: ByteArray) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)

    fun encode(card: ContactCard): String {
        val json = JSONObject()
            .put("nodeId", card.nodeId)
            .put("x25519", card.x25519Public)
            .put("ed25519", card.ed25519Public)
            .put("name", card.displayName)
            .toString()
        return PREFIX + b64(json.toByteArray(Charsets.UTF_8))
    }

    fun decode(raw: String): ContactCard? = try {
        val payload = raw.trim().removePrefix(PREFIX)
        val json = JSONObject(String(unb64(payload), Charsets.UTF_8))
        val ed = json.getString("ed25519")
        val card = ContactCard(
            nodeId = json.getString("nodeId"),
            x25519Public = json.getString("x25519"),
            ed25519Public = ed,
            displayName = json.optString("name", "Абонент"),
        )

        if (card.nodeId != Identity.nodeIdOf(unb64(ed))) null else card
    } catch (e: Exception) {
        null
    }

    fun cardOf(identity: Identity, displayName: String): ContactCard = ContactCard(
        nodeId = identity.nodeId,
        x25519Public = b64(identity.x25519Public),
        ed25519Public = b64(identity.ed25519Public),
        displayName = displayName,
    )

    fun toBytes(b64: String): ByteArray = unb64(b64)
}
