package uk.co.aaronburt.rtsp.cast

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream

/**
 * One message of the Google Cast v2 protocol. On the wire each is a 4-byte big-endian length followed by
 * a `CastMessage` protobuf; only the fields used here are encoded, and payloads are always JSON text.
 */
data class CastMessage(
    val sourceId: String,
    val destinationId: String,
    val namespace: String,
    val payload: String,
) {
    fun encode(): ByteArray {
        val body = ByteArrayOutputStream()
        writeVarintField(body, 1, 0) // protocol_version = CASTV2_1_0
        writeStringField(body, 2, sourceId)
        writeStringField(body, 3, destinationId)
        writeStringField(body, 4, namespace)
        writeVarintField(body, 5, 0) // payload_type = STRING
        writeStringField(body, 6, payload)
        val bytes = body.toByteArray()
        val size = bytes.size
        return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) + bytes
    }

    companion object {
        private const val MAX_MESSAGE = 64 * 1024

        fun write(out: OutputStream, message: CastMessage) {
            out.write(message.encode())
            out.flush()
        }

        /** Reads the next message, or throws [EOFException] when the device closed the connection. */
        fun read(input: DataInputStream): CastMessage {
            val size = input.readInt()
            if (size !in 0..MAX_MESSAGE) throw IOException("Cast message of $size bytes")
            val bytes = ByteArray(size)
            input.readFully(bytes)
            return decode(bytes)
        }

        fun decode(bytes: ByteArray): CastMessage {
            var source = ""
            var destination = ""
            var namespace = ""
            var payload = ""
            var at = 0
            fun varint(): Long {
                var result = 0L
                var shift = 0
                while (true) {
                    if (at >= bytes.size) throw IOException("Truncated cast message")
                    val b = bytes[at++].toInt() and 0xFF
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                    if (shift > 63) throw IOException("Bad varint in cast message")
                }
            }
            while (at < bytes.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> varint()
                    1 -> at += 8
                    5 -> at += 4
                    2 -> {
                        val length = varint().toInt()
                        if (length < 0 || at + length > bytes.size) throw IOException("Truncated cast message")
                        val value = String(bytes, at, length, Charsets.UTF_8)
                        when (field) {
                            2 -> source = value
                            3 -> destination = value
                            4 -> namespace = value
                            6 -> payload = value
                        }
                        at += length
                    }
                    else -> throw IOException("Unsupported field in cast message")
                }
            }
            return CastMessage(source, destination, namespace, payload)
        }

        private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                out.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }

        private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Long) {
            writeVarint(out, (field shl 3).toLong())
            writeVarint(out, value)
        }

        private fun writeStringField(out: ByteArrayOutputStream, field: Int, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            writeVarint(out, ((field shl 3) or 2).toLong())
            writeVarint(out, bytes.size.toLong())
            out.write(bytes)
        }
    }
}
