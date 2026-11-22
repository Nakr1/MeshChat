package ru.sibsiu.meshchat.transport

import ru.sibsiu.meshchat.mesh.PacketSink

data class TransportStatus(
    val advertising: String = "выключено",
    val discovering: String = "выключено",
    val discovered: Int = 0,
    val connected: Int = 0,
    val lastError: String? = null,
    val bluetooth: String = "—",
    val location: String = "—",
    val network: String = "—",
)

interface MeshTransport : PacketSink {
    fun start()
    fun stop()
    fun restart()
}
