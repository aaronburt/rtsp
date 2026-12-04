package uk.co.aaronburt.rtsp.cast

import java.io.ByteArrayOutputStream

private const val PACKET_SIZE = 188
private const val PAT_PID = 0x0000
private const val PMT_PID = 0x1000
private const val VIDEO_PID = 0x0100
private const val AUDIO_PID = 0x0101
private const val STREAM_TYPE_AAC = 0x0F
private const val PROGRAM_NUMBER = 1
private const val STREAM_TYPE_H264 = 0x1B
private const val STREAM_TYPE_H265 = 0x24

// Timestamps start a little after zero so that the clock reference can sit before the first frame.
private const val PTS_START = 90_000L
private const val PCR_LEAD = 45_000L
private const val PTS_WRAP = 1L shl 33
private const val CLOCK_JUMP = 10 * 90_000L
private const val FRAME_STEP = 3_600L

/**
 * One frame of silent AAC-LC audio in ADTS form: 48 kHz, mono, 1024 samples. LG webOS TVs stop a
 * stream that has no audio track about a second after it starts, and cameras' own audio is often G.711,
 * which TVs do not take in MPEG-TS, so every cast stream carries this silence as its audio track.
 */
private val SILENT_AAC_FRAME = byteArrayOf(
    0xFF.toByte(), 0xF1.toByte(), 0x4C, 0x40, 0x01, 0x7F, 0xFC.toByte(), 0x01, 0x18, 0x20, 0x07,
)
private const val AAC_FRAME_TICKS = 1_920L // 1024 samples at 48 kHz, in 90 kHz ticks.
private const val AUDIO_CATCH_UP = 2 * 90_000L

enum class VideoCodec(val streamType: Int, val accessUnitDelimiter: ByteArray) {
    H264(STREAM_TYPE_H264, byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())),
    H265(STREAM_TYPE_H265, byteArrayOf(0, 0, 0, 1, 0x46, 0x01, 0x50)),
    ;

    companion object {
        fun fromMimeType(mimeType: String?): VideoCodec? = when (mimeType) {
            "video/avc" -> H264
            "video/hevc" -> H265
            else -> null
        }
    }
}

/**
 * Packs compressed video frames into an MPEG transport stream, the format TVs take over DLNA and in HLS
 * segments. Nothing is re-encoded: each frame goes out as it came from the camera.
 *
 * [parameterSets] are the codec's set-up NAL units (SPS and PPS, plus VPS for H.265). They are repeated
 * before every key frame so that a TV can start decoding from any key frame.
 */
class TsMuxer(val codec: VideoCodec, parameterSets: List<ByteArray>) {
    private var parameterSets: ByteArray = join(parameterSets)
    private val continuity = IntArray(0x2000)
    private var baseTimeUs = Long.MIN_VALUE
    private var basePts = PTS_START
    private var lastPts = PTS_START
    private var nextAudioPts = Long.MIN_VALUE

    /**
     * Carries on the same stream after the camera reconnected: the next frame follows straight on from the
     * last one, whatever its timestamp, and [parameterSets] replace the old ones. Returns true if they
     * changed, as when the picture size did.
     */
    fun restart(parameterSets: List<ByteArray>): Boolean {
        baseTimeUs = Long.MIN_VALUE
        basePts = lastPts + FRAME_STEP
        val joined = join(parameterSets)
        val changed = !joined.contentEquals(this.parameterSets)
        this.parameterSets = joined
        return changed
    }

    private fun join(nals: List<ByteArray>): ByteArray = nals.fold(ByteArray(0)) { all, nal -> all + annexB(nal) }

    /**
     * Muxes one frame. A key frame, or any frame with [withTables], is preceded by the stream tables, so the
     * result can start a stream or a segment.
     */
    fun frame(data: ByteArray, timeUs: Long, keyFrame: Boolean, withTables: Boolean = keyFrame): ByteArray {
        if (baseTimeUs == Long.MIN_VALUE) baseTimeUs = timeUs
        var pts = basePts + (timeUs - baseTimeUs) * 9 / 100
        // A reconnect can restart the camera's clock: carry on just after the last frame instead of jumping.
        if (pts < lastPts - CLOCK_JUMP || pts > lastPts + CLOCK_JUMP) {
            baseTimeUs = timeUs
            basePts = lastPts + FRAME_STEP
            pts = basePts
        }
        lastPts = pts
        val out = ByteArrayOutputStream(data.size + data.size / 160 * 4 + 1_024)
        if (keyFrame || withTables) {
            out.write(patPacket())
            out.write(pmtPacket())
        }
        val payload = ByteArrayOutputStream(data.size + 64)
        val frame = annexBFrame(data)
        // Players look for an access unit delimiter at the start of each frame. Cameras rarely send one.
        if (!startsWithDelimiter(frame)) payload.write(codec.accessUnitDelimiter)
        if (keyFrame) payload.write(parameterSets)
        payload.write(frame)
        writePes(out, VIDEO_PID, 0xE0, payload.toByteArray(), pts % PTS_WRAP, keyFrame, withPcr = true, bounded = false)
        writeAudio(out, pts)
        return out.toByteArray()
    }

    /** Silent audio up to and including [videoPts], in one PES, so audio and video stay interleaved. */
    private fun writeAudio(out: ByteArrayOutputStream, videoPts: Long) {
        // Start with the video, and after a jump in the video's clock, catch up rather than fill the gap.
        if (nextAudioPts == Long.MIN_VALUE || videoPts - nextAudioPts > AUDIO_CATCH_UP || nextAudioPts - videoPts > AUDIO_CATCH_UP) {
            nextAudioPts = videoPts
        }
        if (nextAudioPts > videoPts) return
        val first = nextAudioPts
        val frames = ByteArrayOutputStream()
        while (nextAudioPts <= videoPts) {
            frames.write(SILENT_AAC_FRAME)
            nextAudioPts += AAC_FRAME_TICKS
        }
        writePes(out, AUDIO_PID, 0xC0, frames.toByteArray(), first % PTS_WRAP, keyFrame = false, withPcr = false, bounded = true)
    }

    private fun startsWithDelimiter(frame: ByteArray): Boolean {
        val header = when {
            frame.size > 4 && frame[2] == 1.toByte() -> frame[3].toInt() and 0xFF
            frame.size > 5 && frame[3] == 1.toByte() -> frame[4].toInt() and 0xFF
            else -> return false
        }
        return when (codec) {
            VideoCodec.H264 -> header and 0x1F == 9
            VideoCodec.H265 -> (header shr 1) and 0x3F == 35
        }
    }

    private fun writePes(
        out: ByteArrayOutputStream,
        pid: Int,
        streamId: Int,
        elementary: ByteArray,
        pts: Long,
        keyFrame: Boolean,
        withPcr: Boolean,
        bounded: Boolean,
    ) {
        val header = ByteArray(14)
        header[2] = 1
        header[3] = streamId.toByte()
        // A length of 0 means "unbounded", which only video streams are allowed to use.
        if (bounded) {
            val length = 8 + elementary.size
            header[4] = (length shr 8).toByte()
            header[5] = length.toByte()
        }
        header[6] = 0x80.toByte()
        header[7] = 0x80.toByte()
        header[8] = 5
        writeTimestamp(header, 9, 0x2, pts)
        val pes = header + elementary
        val pcr = (pts - PCR_LEAD).coerceAtLeast(0)
        var offset = 0
        var first = true
        while (offset < pes.size) {
            val packet = ByteArray(PACKET_SIZE) { 0xFF.toByte() }
            val adaptation = if (first && withPcr) pcrAdaptation(pcr, keyFrame) else ByteArray(0)
            val room = PACKET_SIZE - 4 - adaptation.size
            val remaining = pes.size - offset
            val chunk = minOf(room, remaining)
            // Pad a short last packet with an adaptation field so that the packet stays 188 bytes.
            val stuffed = if (chunk < room) stuffAdaptation(adaptation, room - chunk) else adaptation
            writeHeader(packet, pid, first, stuffed.isNotEmpty())
            stuffed.copyInto(packet, 4)
            pes.copyInto(packet, 4 + stuffed.size, offset, offset + chunk)
            out.write(packet)
            offset += chunk
            first = false
        }
    }

    private fun pcrAdaptation(pcr: Long, keyFrame: Boolean): ByteArray {
        val field = ByteArray(8)
        field[0] = 7
        field[1] = (0x10 or if (keyFrame) 0x40 else 0).toByte()
        field[2] = (pcr shr 25).toByte()
        field[3] = (pcr shr 17).toByte()
        field[4] = (pcr shr 9).toByte()
        field[5] = (pcr shr 1).toByte()
        field[6] = (((pcr and 1) shl 7) or 0x7E).toInt().toByte()
        field[7] = 0
        return field
    }

    private fun stuffAdaptation(adaptation: ByteArray, extra: Int): ByteArray {
        if (adaptation.isEmpty()) {
            // One spare byte is just the length; two or more also carry the flags byte.
            if (extra == 1) return byteArrayOf(0)
            return ByteArray(extra) { 0xFF.toByte() }.also {
                it[0] = (extra - 1).toByte()
                it[1] = 0
            }
        }
        val grown = ByteArray(adaptation.size + extra) { 0xFF.toByte() }
        adaptation.copyInto(grown)
        grown[0] = (grown.size - 1).toByte()
        return grown
    }

    private fun writeHeader(packet: ByteArray, pid: Int, unitStart: Boolean, hasAdaptation: Boolean) {
        packet[0] = 0x47
        packet[1] = ((if (unitStart) 0x40 else 0) or (pid shr 8 and 0x1F)).toByte()
        packet[2] = pid.toByte()
        val control = if (hasAdaptation) 0x30 else 0x10
        packet[3] = (control or continuity[pid]).toByte()
        continuity[pid] = (continuity[pid] + 1) and 0x0F
    }

    private fun patPacket(): ByteArray = sectionPacket(
        PAT_PID,
        tableId = 0x00,
        tableIdExtension = 0x0001,
        body = byteArrayOf(
            (PROGRAM_NUMBER shr 8).toByte(), PROGRAM_NUMBER.toByte(),
            (0xE0 or (PMT_PID shr 8)).toByte(), PMT_PID.toByte(),
        ),
    )

    private fun pmtPacket(): ByteArray = sectionPacket(
        PMT_PID,
        tableId = 0x02,
        tableIdExtension = PROGRAM_NUMBER,
        body = byteArrayOf(
            (0xE0 or (VIDEO_PID shr 8)).toByte(), VIDEO_PID.toByte(),
            0xF0.toByte(), 0x00,
            codec.streamType.toByte(),
            (0xE0 or (VIDEO_PID shr 8)).toByte(), VIDEO_PID.toByte(),
            0xF0.toByte(), 0x00,
            STREAM_TYPE_AAC.toByte(),
            (0xE0 or (AUDIO_PID shr 8)).toByte(), AUDIO_PID.toByte(),
            0xF0.toByte(), 0x00,
        ),
    )

    private fun sectionPacket(pid: Int, tableId: Int, tableIdExtension: Int, body: ByteArray): ByteArray {
        val sectionLength = 5 + body.size + 4
        val section = ByteArray(3 + sectionLength)
        section[0] = tableId.toByte()
        section[1] = (0xB0 or (sectionLength shr 8 and 0x0F)).toByte()
        section[2] = sectionLength.toByte()
        section[3] = (tableIdExtension shr 8).toByte()
        section[4] = tableIdExtension.toByte()
        section[5] = 0xC1.toByte()
        section[6] = 0
        section[7] = 0
        body.copyInto(section, 8)
        val crc = crc32Mpeg(section, 0, section.size - 4)
        section[section.size - 4] = (crc ushr 24).toByte()
        section[section.size - 3] = (crc ushr 16).toByte()
        section[section.size - 2] = (crc ushr 8).toByte()
        section[section.size - 1] = crc.toByte()
        val packet = ByteArray(PACKET_SIZE) { 0xFF.toByte() }
        writeHeader(packet, pid, unitStart = true, hasAdaptation = false)
        packet[4] = 0 // Pointer field.
        section.copyInto(packet, 5)
        return packet
    }

    private fun writeTimestamp(target: ByteArray, at: Int, marker: Int, value: Long) {
        target[at] = ((marker shl 4) or ((value shr 29).toInt() and 0x0E) or 1).toByte()
        target[at + 1] = (value shr 22).toByte()
        target[at + 2] = ((value shr 14).toInt() or 1).toByte()
        target[at + 3] = (value shr 7).toByte()
        target[at + 4] = ((value shl 1).toInt() or 1).toByte()
    }

    companion object {
        private val CRC_TABLE = IntArray(256) { index ->
            var crc = index shl 24
            repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
            crc
        }

        fun crc32Mpeg(data: ByteArray, from: Int, to: Int): Int {
            var crc = -1
            for (i in from until to) {
                crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF]
            }
            return crc
        }

        private val START_CODE = byteArrayOf(0, 0, 0, 1)

        internal fun startsWithStartCode(data: ByteArray): Boolean =
            (data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 1.toByte()) ||
                (data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 0.toByte() && data[3] == 1.toByte())

        /** A single NAL unit with a start code in front, whether or not it came with one. */
        internal fun annexB(nal: ByteArray): ByteArray = if (startsWithStartCode(nal)) nal else START_CODE + nal

        /**
         * A frame in Annex B form. Media3's RTSP readers already write start codes; a frame with 4-byte
         * length prefixes instead (as in MP4) is converted.
         */
        internal fun annexBFrame(data: ByteArray): ByteArray {
            if (startsWithStartCode(data)) return data
            val out = ByteArrayOutputStream(data.size + 16)
            var offset = 0
            while (offset + 4 <= data.size) {
                val length = ((data[offset].toInt() and 0xFF) shl 24) or ((data[offset + 1].toInt() and 0xFF) shl 16) or
                    ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
                if (length <= 0 || offset + 4 + length > data.size) return data
                out.write(START_CODE)
                out.write(data, offset + 4, length)
                offset += 4 + length
            }
            return out.toByteArray()
        }
    }
}
