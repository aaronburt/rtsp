package uk.co.aaronburt.rtsp.playback.xmeye

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime

/**
 * Xiongmai's media framing, used in recordings, playback and live DVR-IP streams. Each frame starts with a
 * marker 00 00 01 xx and a small little-endian header, followed by the payload:
 *
 * - FC: video key frame. codec(1) fps(1) width/8(1) height/8(1) time(4) length(4), 16 bytes in all.
 * - FD: video frame. length(4), 8 bytes.
 * - FA: audio. codec(1) sampleRate(1) length(2), 8 bytes.
 * - F9: information. type(1) count(1) length(2), 8 bytes.
 * - FE: picture (JPEG), laid out like FC.
 *
 * Video payloads are Annex B H.264 or H.265.
 */
object XmFrames {
    const val MARKER_SIZE = 4
    const val LONG_HEADER = 16
    const val SHORT_HEADER = 8

    const val CODEC_MPEG4 = 1
    const val CODEC_H264 = 2
    const val CODEC_H265 = 3

    enum class Kind(val marker: Int, val headerSize: Int) {
        Info(0xF9, SHORT_HEADER),
        Audio(0xFA, SHORT_HEADER),
        KeyFrame(0xFC, LONG_HEADER),
        Frame(0xFD, SHORT_HEADER),
        Picture(0xFE, LONG_HEADER),
    }

    data class Header(
        val kind: Kind,
        val payloadLength: Int,
        /** Set on key frames: [CODEC_H264], [CODEC_H265] or another code. */
        val codec: Int? = null,
        val fps: Int? = null,
        val width: Int? = null,
        val height: Int? = null,
        /** The recorder's wall-clock time of a key frame. */
        val time: LocalDateTime? = null,
    )

    /** The frame kind for the 4 bytes at [offset], or null when they are not a frame marker. */
    fun kindAt(bytes: ByteArray, offset: Int = 0): Kind? {
        if (bytes.size < offset + MARKER_SIZE) return null
        if (bytes[offset] != 0.toByte() || bytes[offset + 1] != 0.toByte() || bytes[offset + 2] != 1.toByte()) return null
        val marker = bytes[offset + 3].toInt() and 0xFF
        return Kind.entries.firstOrNull { it.marker == marker }
    }

    /** Parses a whole header (marker included) of [kind]'s size. */
    fun parseHeader(kind: Kind, bytes: ByteArray): Header {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return when (kind) {
            Kind.KeyFrame, Kind.Picture -> Header(
                kind = kind,
                codec = bytes[4].toInt() and 0xFF,
                fps = bytes[5].toInt() and 0xFF,
                width = (bytes[6].toInt() and 0xFF) * 8,
                height = (bytes[7].toInt() and 0xFF) * 8,
                time = decodeTime(buffer.getInt(8)),
                payloadLength = buffer.getInt(12),
            )
            Kind.Frame -> Header(kind, payloadLength = buffer.getInt(4))
            Kind.Audio, Kind.Info -> Header(kind, payloadLength = buffer.getShort(6).toInt() and 0xFFFF)
        }
    }

    /** Packed time: seconds(6) minutes(6) hours(5) day(5) month(4) years since 2000(6), low bits first. */
    fun decodeTime(value: Int): LocalDateTime? = runCatching {
        LocalDateTime.of(
            ((value ushr 26) and 0x3F) + 2000,
            (value ushr 22) and 0xF,
            (value ushr 17) and 0x1F,
            (value ushr 12) and 0x1F,
            (value ushr 6) and 0x3F,
            value and 0x3F,
        )
    }.getOrNull()

    fun encodeTime(time: LocalDateTime): Int =
        ((time.year - 2000) shl 26) or (time.monthValue shl 22) or (time.dayOfMonth shl 17) or
            (time.hour shl 12) or (time.minute shl 6) or time.second

    /**
     * Splits an Annex B buffer into NAL units. Each range starts at the first byte after a start code
     * (the NAL header) and ends before the next start code.
     */
    fun nalUnits(data: ByteArray): List<IntRange> {
        val starts = mutableListOf<Int>()
        var i = 0
        while (i + 2 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                starts += i + 3
                i += 3
            } else {
                i++
            }
        }
        return starts.mapIndexed { index, start ->
            var end = if (index + 1 < starts.size) starts[index + 1] - 3 else data.size
            // A four-byte start code leaves a zero before the next three-byte one.
            if (index + 1 < starts.size && end > start && data[end - 1] == 0.toByte()) end--
            start until end
        }.filter { !it.isEmpty() }
    }

    fun h264Type(firstByte: Byte): Int = firstByte.toInt() and 0x1F

    fun h265Type(firstByte: Byte): Int = (firstByte.toInt() ushr 1) and 0x3F

    /**
     * The parameter sets a decoder needs before the first frame, each with a four-byte start code: SPS
     * and PPS for H.264, or VPS, SPS and PPS for H.265. Null until all are present.
     */
    fun parameterSets(codec: Int, payload: ByteArray): List<ByteArray>? {
        val units = nalUnits(payload)
        fun first(type: Int, typeOf: (Byte) -> Int) =
            units.firstOrNull { typeOf(payload[it.first]) == type }?.let { START_CODE + payload.copyOfRange(it.first, it.last + 1) }
        return when (codec) {
            CODEC_H264 -> {
                val sps = first(7, ::h264Type) ?: return null
                val pps = first(8, ::h264Type) ?: return null
                listOf(sps, pps)
            }
            CODEC_H265 -> {
                val vps = first(32, ::h265Type) ?: return null
                val sps = first(33, ::h265Type) ?: return null
                val pps = first(34, ::h265Type) ?: return null
                listOf(vps, sps, pps)
            }
            else -> null
        }
    }

    private val START_CODE = byteArrayOf(0, 0, 0, 1)
}
