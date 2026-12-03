package uk.co.aaronburt.rtsp.playback.xmeye

import java.io.ByteArrayInputStream
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XmFrameReaderTest {
    private val time = LocalDateTime.of(2026, 12, 3, 8, 0, 0)

    private fun reader(vararg parts: ByteArray) = XmFrameReader(ByteArrayInputStream(parts.reduce(ByteArray::plus)))

    @Test
    fun readsKeyAndDeltaFramesInOrder() {
        val reader = reader(XmTestStream.keyFrame(time, 25), XmTestStream.frame(), XmTestStream.frame())

        val key = reader.next()!!
        assertTrue(key.key)
        assertEquals(25, key.header.fps)
        assertEquals(time, key.header.time)
        assertArrayEquals(XmTestStream.keyPayload(), key.data)
        assertFalse(reader.next()!!.key)
        assertFalse(reader.next()!!.key)
        assertNull(reader.next())
    }

    @Test
    fun skipsAudioAndBytesBetweenFrames() {
        val reader = reader(
            byteArrayOf(0x7B, 0x00, 0x00, 0x02),
            XmTestStream.audio(),
            XmTestStream.keyFrame(time, 25),
            byteArrayOf(1, 2, 3),
            XmTestStream.audio(),
            XmTestStream.frame(),
        )
        assertTrue(reader.next()!!.key)
        assertFalse(reader.next()!!.key)
        assertNull(reader.next())
    }

    @Test
    fun framesFullOfBraceBytesKeepEveryByte() {
        val payload = ByteArray(300) { '{'.code.toByte() }
        val frame = reader(XmTestStream.keyFrame(time, 25), XmTestStream.frame(payload)).let {
            it.next()
            it.next()!!
        }
        assertArrayEquals(payload, frame.data)
    }

    @Test
    fun aFrameCutShortByTheEndIsDropped() {
        val whole = XmTestStream.keyFrame(time, 25)
        val reader = reader(whole, XmTestStream.frame().copyOf(12))
        assertTrue(reader.next()!!.key)
        assertNull(reader.next())
    }

    @Test
    fun anImplausibleLengthIsNotTrustedAsAFrame() {
        // A marker followed by a length far over the limit is skipped; the real frame after it is found.
        val bogus = byteArrayOf(0, 0, 1, 0xFD.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F)
        val reader = reader(bogus, XmTestStream.keyFrame(time, 25))
        assertTrue(reader.next()!!.key)
    }
}
