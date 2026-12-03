package uk.co.aaronburt.rtsp.playback.xmeye

import java.io.IOException
import java.io.InputStream

/** One video frame from a Xiongmai stream. [header] is the frame's own header; its fps and time are set on key frames. */
class XmVideoFrame(val header: XmFrames.Header, val data: ByteArray) {
    val key: Boolean get() = header.kind == XmFrames.Kind.KeyFrame
}

/**
 * Reads the video frames of a Xiongmai media stream ([XmFrames]) from [input], skipping audio and
 * information frames and any bytes between frames. This is the plain-stream counterpart of
 * [XmFrameExtractor], used where the frames are copied into a file instead of played.
 */
class XmFrameReader(private val input: InputStream, private val maxFrame: Int = MAX_FRAME) {
    private val window = ByteArray(XmFrames.MARKER_SIZE)
    private var filled = 0

    /** The next video frame, or null at the end of the stream. A frame cut short by the end is dropped. */
    fun next(): XmVideoFrame? {
        while (true) {
            val kind = findMarker() ?: return null
            val header = ByteArray(kind.headerSize)
            System.arraycopy(window, 0, header, 0, XmFrames.MARKER_SIZE)
            if (!readFully(header, XmFrames.MARKER_SIZE, kind.headerSize - XmFrames.MARKER_SIZE)) return null
            filled = 0
            val parsed = XmFrames.parseHeader(kind, header)
            if (parsed.payloadLength < 0 || parsed.payloadLength > maxFrame) {
                // Not a real frame header after all; look for the next marker.
                continue
            }
            val payload = ByteArray(parsed.payloadLength)
            if (!readFully(payload, 0, payload.size)) return null
            if (kind == XmFrames.Kind.KeyFrame || kind == XmFrames.Kind.Frame) return XmVideoFrame(parsed, payload)
        }
    }

    /** Slides a four-byte window along the stream until it holds a frame marker. */
    private fun findMarker(): XmFrames.Kind? {
        while (true) {
            while (filled < window.size) {
                val read = input.read()
                if (read < 0) return null
                window[filled++] = read.toByte()
            }
            XmFrames.kindAt(window)?.let { return it }
            System.arraycopy(window, 1, window, 0, window.size - 1)
            filled = window.size - 1
        }
    }

    @Throws(IOException::class)
    private fun readFully(target: ByteArray, offset: Int, length: Int): Boolean {
        var total = 0
        while (total < length) {
            val read = input.read(target, offset + total, length - total)
            if (read < 0) return false
            total += read
        }
        return true
    }

    private companion object {
        const val MAX_FRAME = 8 * 1024 * 1024
    }
}
