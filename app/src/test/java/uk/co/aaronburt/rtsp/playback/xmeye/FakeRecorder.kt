package uk.co.aaronburt.rtsp.playback.xmeye

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

/**
 * An in-memory DVR-IP recorder. Each complete command the client writes is passed to [handler], and the
 * messages it returns are queued for the client to read.
 */
class FakeRecorder(
    private val handler: FakeRecorder.(messageId: Int, body: JSONObject) -> List<Pair<Int, ByteArray>>,
) : DvripTransport {
    val requests = mutableListOf<Pair<Int, JSONObject>>()
    var connections = 0
        private set
    private val pending = ArrayDeque<Byte>()

    override fun open(host: String, port: Int, timeoutMs: Int): Pair<InputStream, OutputStream> {
        connections++
        pending.clear()
        return Input() to Output()
    }

    fun json(messageId: Int, body: String): Pair<Int, ByteArray> = messageId to (body.toByteArray() + byteArrayOf(0x0A, 0x00))

    private inner class Input : InputStream() {
        override fun read(): Int = synchronized(pending) { pending.removeFirstOrNull()?.toInt()?.and(0xFF) ?: -1 }
    }

    private inner class Output : OutputStream() {
        private val buffer = ByteArrayOutputStream()

        override fun write(b: Int) {
            buffer.write(b)
            val bytes = buffer.toByteArray()
            if (bytes.size < Dvrip.HEADER_SIZE) return
            val length = ByteBuffer.wrap(bytes, 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (bytes.size < Dvrip.HEADER_SIZE + length) return
            val messageId = ByteBuffer.wrap(bytes, 14, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val text = String(bytes, Dvrip.HEADER_SIZE, length).trimEnd('\u0000', '\n')
            buffer.reset()
            val body = JSONObject(text)
            requests += messageId to body
            for ((id, payload) in handler(messageId, body)) {
                val message = Dvrip.header(0x11, 0, id, payload.size) + payload
                synchronized(pending) { message.forEach { pending.addLast(it) } }
            }
        }
    }
}
