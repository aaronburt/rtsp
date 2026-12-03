package uk.co.aaronburt.rtsp.playback.xmeye

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.EOFException

/**
 * Reads Xiongmai frames ([XmFrames]) and hands the H.264 or H.265 video to Media3. Audio and information
 * frames are skipped. Timestamps count frames at the key frame's frame rate, starting from zero.
 * The stream cannot be seeked: a seek opens a new playback at the wanted time instead.
 */
@OptIn(UnstableApi::class)
class XmFrameExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private var video: TrackOutput? = null
    private var codec: Int? = null
    private var fps = DEFAULT_FPS
    private var frames = 0L
    private var timeBaseUs = 0L
    private val header = ByteArray(XmFrames.LONG_HEADER)

    override fun sniff(input: ExtractorInput): Boolean {
        val marker = ByteArray(XmFrames.MARKER_SIZE)
        // Some recorders send a JSON reply or padding first, so look for a marker near the start.
        val window = ByteArray(SNIFF_BYTES)
        val read = peekUpTo(input, window)
        for (offset in 0..read - XmFrames.MARKER_SIZE) {
            System.arraycopy(window, offset, marker, 0, XmFrames.MARKER_SIZE)
            if (XmFrames.kindAt(marker) != null) return true
        }
        return false
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        input.resetPeekPosition()
        if (!input.peekFully(header, 0, XmFrames.MARKER_SIZE, true)) return Extractor.RESULT_END_OF_INPUT
        val kind = XmFrames.kindAt(header)
        if (kind == null) {
            // Not at a frame boundary: step one byte and look again.
            input.skipFully(1)
            return Extractor.RESULT_CONTINUE
        }
        input.resetPeekPosition()
        try {
            input.readFully(header, 0, kind.headerSize)
        } catch (_: EOFException) {
            return Extractor.RESULT_END_OF_INPUT
        }
        val frame = XmFrames.parseHeader(kind, header.copyOf(kind.headerSize))
        if (frame.payloadLength < 0 || frame.payloadLength > MAX_FRAME) {
            throw ParserException.createForMalformedContainer("Frame of ${frame.payloadLength} bytes", null)
        }
        when (kind) {
            XmFrames.Kind.KeyFrame, XmFrames.Kind.Frame -> readVideo(input, frame)
            else -> input.skipFully(frame.payloadLength)
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readVideo(input: ExtractorInput, frame: XmFrames.Header) {
        val payload = ByteArray(frame.payloadLength)
        try {
            input.readFully(payload, 0, payload.size)
        } catch (_: EOFException) {
            return
        }
        val key = frame.kind == XmFrames.Kind.KeyFrame
        if (key) {
            frame.fps?.takeIf { it in 1..120 }?.let { newFps ->
                if (newFps != fps) {
                    timeBaseUs = timeUs()
                    frames = 0
                    fps = newFps
                }
            }
            val frameCodec = frame.codec
            if (video == null || frameCodec != codec) startTrack(frame, payload) ?: return
        }
        // Frames before the first key frame cannot be decoded.
        val track = video ?: return
        track.sampleData(ParsableByteArray(payload), payload.size)
        track.sampleMetadata(timeUs(), if (key) C.BUFFER_FLAG_KEY_FRAME else 0, payload.size, 0, null)
        frames++
    }

    private fun timeUs(): Long = timeBaseUs + frames * C.MICROS_PER_SECOND / fps

    private fun startTrack(frame: XmFrames.Header, payload: ByteArray): Unit? {
        val format = XmVideoFormat.fromKeyFrame(frame, payload, fps) ?: return null
        val track = video ?: output.track(0, C.TRACK_TYPE_VIDEO).also {
            output.endTracks()
            output.seekMap(SeekMap.Unseekable(C.TIME_UNSET))
        }
        track.format(format)
        video = track
        codec = frame.codec
        return Unit
    }

    override fun seek(position: Long, timeUs: Long) {
        frames = 0
        timeBaseUs = 0
    }

    override fun release() = Unit

    companion object {
        private const val DEFAULT_FPS = 25
        private const val SNIFF_BYTES = 256
        private const val MAX_FRAME = 8 * 1024 * 1024

        private fun peekUpTo(input: ExtractorInput, target: ByteArray): Int {
            var total = 0
            while (total < target.size) {
                val read = input.peek(target, total, target.size - total)
                if (read == C.RESULT_END_OF_INPUT) break
                total += read
            }
            return total
        }

    }
}
