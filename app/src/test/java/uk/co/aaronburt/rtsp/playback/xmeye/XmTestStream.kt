package uk.co.aaronburt.rtsp.playback.xmeye

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime

/** Builds Xiongmai media streams for tests, as a recorder sends them. */
object XmTestStream {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val START = bytes(0, 0, 0, 1)

    /** A key frame payload: SPS, PPS and an IDR slice. [spsTail] changes the SPS, as a new video format would. */
    fun keyPayload(spsTail: Int = 0xAC): ByteArray =
        START + bytes(0x67, 0x64, 0x00, 0x1F, spsTail) + START + bytes(0x68, 0xEE, 0x3C, 0xB0) +
            START + bytes(0x65, 0x88, 0x80, 0x40, 0x7B, 0x7B)

    /** A frame payload made of '{' bytes, which a client must not take for the start of a JSON reply. */
    fun deltaPayload(): ByteArray = START + bytes(0x41, 0x7B, 0x7B, 0x7B, 0x7B, 0x7B, 0x7B)

    fun keyFrame(time: LocalDateTime, fps: Int, payload: ByteArray = keyPayload(), width: Int = 1280, height: Int = 720): ByteArray {
        val header = ByteBuffer.allocate(XmFrames.LONG_HEADER).order(ByteOrder.LITTLE_ENDIAN)
        header.put(bytes(0, 0, 1, 0xFC)).put(bytes(2, fps, width / 8, height / 8))
        header.putInt(XmFrames.encodeTime(time)).putInt(payload.size)
        return header.array() + payload
    }

    fun frame(payload: ByteArray = deltaPayload()): ByteArray =
        ByteBuffer.allocate(XmFrames.SHORT_HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .put(bytes(0, 0, 1, 0xFD)).putInt(payload.size).array() + payload

    fun audio(size: Int = 16): ByteArray =
        ByteBuffer.allocate(XmFrames.SHORT_HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .put(bytes(0, 0, 1, 0xFA)).put(bytes(14, 2)).putShort(size.toShort()).array() + ByteArray(size) { 0x7B }

    /** [seconds] of video from [begin], with a key frame every second. */
    fun clip(begin: LocalDateTime, seconds: Int, fps: Int, spsTail: Int = 0xAC): ByteArray {
        val out = ByteArrayOutputStream()
        for (second in 0 until seconds) {
            out.write(keyFrame(begin.plusSeconds(second.toLong()), fps, keyPayload(spsTail)))
            repeat(fps - 1) { out.write(frame()) }
        }
        return out.toByteArray()
    }

    /** Cuts [stream] so that every piece but the first starts at a '{' byte, as a recorder's messages may. */
    fun splitAtBraces(stream: ByteArray): List<ByteArray> {
        val cuts = stream.indices.filter { it > 0 && stream[it] == '{'.code.toByte() }
        return (listOf(0) + cuts + stream.size).zipWithNext { from, to -> stream.copyOfRange(from, to) }
            .filter { it.isNotEmpty() }
    }
}
