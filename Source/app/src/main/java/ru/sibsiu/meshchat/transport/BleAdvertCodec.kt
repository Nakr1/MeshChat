package ru.sibsiu.meshchat.transport

import java.nio.ByteBuffer
import java.security.MessageDigest

object BleAdvertCodec {

    const val VERSION: Byte = 1

    const val TAG_SIZE = 4
    const val PSM_SIZE = 2
    const val SIZE = 1 + TAG_SIZE + PSM_SIZE

    data class Advert(val version: Byte, val tag: ByteArray, val psm: Int) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Advert) return false
            return version == other.version && psm == other.psm && tag.contentEquals(other.tag)
        }

        override fun hashCode(): Int = (31 * (31 * version + tag.contentHashCode()) + psm)
    }

    fun encode(version: Byte, tag: ByteArray, psm: Int): ByteArray {
        require(tag.size == TAG_SIZE) { "метка должна быть $TAG_SIZE байта" }
        require(psm in 0..0xFFFF) { "PSM вне диапазона: $psm" }
        val out = ByteArray(SIZE)
        out[0] = version
        System.arraycopy(tag, 0, out, 1, TAG_SIZE)
        out[1 + TAG_SIZE] = ((psm ushr 8) and 0xFF).toByte()
        out[1 + TAG_SIZE + 1] = (psm and 0xFF).toByte()
        return out
    }

    fun decode(bytes: ByteArray?): Advert? {
        if (bytes == null || bytes.size < SIZE) return null
        val version = bytes[0]
        if (version != VERSION) return null
        val tag = bytes.copyOfRange(1, 1 + TAG_SIZE)
        val psm = ((bytes[1 + TAG_SIZE].toInt() and 0xFF) shl 8) or
            (bytes[1 + TAG_SIZE + 1].toInt() and 0xFF)
        return Advert(version, tag, psm)
    }

    fun tagOf(nodeId: String): ByteArray =
        MessageDigest.getInstance("SHA-256")
            .digest(nodeId.toByteArray(Charsets.UTF_8))
            .copyOf(TAG_SIZE)

    fun compareTags(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i].toInt() and 0xFF
            val y = b[i].toInt() and 0xFF
            if (x != y) return x - y
        }
        return a.size - b.size
    }

    fun toHex(tag: ByteArray): String = ByteBuffer.wrap(tag).let { buf ->
        buildString { repeat(TAG_SIZE) { append("%02X".format(buf.get())) } }
    }

    fun psmHex(psm: Int): String = "0x%04X".format(psm)
}
