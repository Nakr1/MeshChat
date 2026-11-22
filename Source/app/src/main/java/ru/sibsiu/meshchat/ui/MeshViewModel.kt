package ru.sibsiu.meshchat.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.StateFlow
import ru.sibsiu.meshchat.crypto.ContactCard
import ru.sibsiu.meshchat.data.ContactRow
import ru.sibsiu.meshchat.data.MessageRow
import ru.sibsiu.meshchat.runtime.MeshRuntime
import ru.sibsiu.meshchat.transport.TransportStatus

class MeshViewModel(application: Application) : AndroidViewModel(application) {

    init {
        MeshRuntime.init(application)
    }

    val log: StateFlow<List<String>> get() = MeshRuntime.log
    val transportStatus: StateFlow<TransportStatus> get() = MeshRuntime.transportStatus
    val transportMode: StateFlow<MeshRuntime.TransportMode> get() = MeshRuntime.transportMode
    val revision: StateFlow<Int> get() = MeshRuntime.revision
    val radioOn: StateFlow<Boolean> get() = MeshRuntime.radioOn

    fun myCard(): ContactCard = MeshRuntime.myCard()
    fun myQrPayload(): String = MeshRuntime.myQrPayload()

    fun toggleRadio() = MeshRuntime.toggleRadio()

    fun restartRadio() = MeshRuntime.restartRadio()

    fun setTransportMode(mode: MeshRuntime.TransportMode) = MeshRuntime.setTransportMode(mode)

    fun connectLanPeer(address: String): Boolean = MeshRuntime.connectLanPeer(address)

    fun tick() = MeshRuntime.tick()

    fun contacts(): List<ContactRow> = MeshRuntime.repository.contacts()

    fun history(contactId: Long): List<MessageRow> =
        MeshRuntime.repository.history(contactId)

    fun lastMessages(): Map<Long, MessageRow> =
        MeshRuntime.repository.lastMessagePerContact()

    fun sendText(contactId: Long, text: String): Boolean =
        MeshRuntime.sendText(contactId, text)

    fun addContactFromQr(raw: String): ContactCard? =
        MeshRuntime.addContactFromQr(raw)

    fun selfTest(): String {
        return try {
            val peer = ru.sibsiu.meshchat.crypto.Identity.generate()
            val aad = "selftest".toByteArray()
            val text = "Проверка E2EE ${System.currentTimeMillis()}"
            val sealed = MeshRuntime.identity.sealFor(peer.x25519Public, text.toByteArray(), aad)
            val opened = peer.openFrom(MeshRuntime.identity.x25519Public, sealed, aad)

            val signature = MeshRuntime.identity.sign(text.toByteArray())
            val signatureOk = ru.sibsiu.meshchat.crypto.Identity.verify(
                MeshRuntime.identity.ed25519Public, signature, text.toByteArray(),
            )

            val sharedA = MeshRuntime.identity.sharedSecret(peer.x25519Public)
            val sharedB = peer.sharedSecret(MeshRuntime.identity.x25519Public)
            val sharedOk = sharedA.contentEquals(sharedB)

            val restored = String(opened, Charsets.UTF_8) == text
            buildString {
                appendLine("X25519: общий секрет совпал — ${mark(sharedOk)}")
                appendLine("AES-256-GCM: расшифровка совпала — ${mark(restored)}")
                appendLine("Ed25519: подпись проверена — ${mark(signatureOk)}")
                appendLine("Размер шифртекста: ${sealed.ciphertext.size} Б")
                append(if (sharedOk && restored && signatureOk) "ИТОГ: криптоядро исправно" else "ИТОГ: ошибка")
            }
        } catch (e: Exception) {
            "Ошибка самопроверки: ${e.message}"
        }
    }

    private fun mark(ok: Boolean) = if (ok) "OK" else "СБОЙ"
}
