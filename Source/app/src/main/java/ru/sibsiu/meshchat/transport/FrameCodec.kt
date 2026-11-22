package ru.sibsiu.meshchat.transport

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

object FrameCodec {

    const val HEADER_SIZE = 4

    const val MAX_FRAME = 32 * 1024 * 1024

    fun frame(payload: ByteArray): ByteArray {
        val out = ByteArray(HEADER_SIZE + payload.size)
        ByteBuffer.wrap(out).putInt(payload.size)
        System.arraycopy(payload, 0, out, HEADER_SIZE, payload.size)
        return out
    }

    fun writeFrame(output: OutputStream, payload: ByteArray) {
        output.write(frame(payload))
        output.flush()
    }

    fun readFrame(input: InputStream): ByteArray? {
        val header = ByteArray(HEADER_SIZE)
        if (!readFully(input, header)) return null
        val size = ByteBuffer.wrap(header).int
        require(size in 0..MAX_FRAME) { "некорректная длина кадра: $size" }
        val body = ByteArray(size)
        if (!readFully(input, body)) throw EOFException("обрыв потока внутри кадра")
        return body
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) {
                if (offset == 0) return false
                throw EOFException("обрыв потока на позиции $offset")
            }
            offset += read
        }
        return true
    }
}
