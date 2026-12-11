package uk.co.aaronburt.rtsp.recording

import android.net.Uri
import androidx.media3.common.Format
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayBufferTest {
    private val buffer = ReplayBuffer()
    private val format = Format.Builder().setSampleMimeType("video/avc").build()

    @Test
    fun savesOnlyRecentVideoStartingOnAKeyframe() {
        buffer.onFormat(format)
        for (second in 0..35) {
            buffer.onSample(ByteBuffer.wrap(byteArrayOf(second.toByte())), second * 1_000_000L, second % 2 == 0)
        }
        val clip = buffer.snapshot()!!
        buffer.onStopped()
        assertFalse(buffer.ready.value)
        val store = CapturingStore()
        val times = mutableListOf<Long>()
        val firstFlags = mutableListOf<Boolean>()
        clip.save(store, "Driveway", 35_000, RecordingWriterFactory { _, selectedFormat ->
            assertEquals(format, selectedFormat)
            object : RecordingWriter {
                override fun write(data: ByteArray, timeUs: Long, keyFrame: Boolean) {
                    assertEquals(timeUs / 1_000_000, data.single().toLong())
                    times += timeUs
                    firstFlags += keyFrame
                }
                override fun close() = Unit
            }
        })
        assertEquals((6..35).map { it * 1_000_000L }, times)
        assertTrue(firstFlags.first())
        assertEquals(6_000L, store.startedAtMs)
        assertTrue(store.committed)
    }

    @Test
    fun waitsForKeyframeAfterMemoryLimitOrFormatChange() {
        val bounded = ReplayBuffer(maxBytes = 3)
        bounded.onFormat(format)
        bounded.onSample(ByteBuffer.wrap(byteArrayOf(1, 2)), 0, true)
        bounded.onSample(ByteBuffer.wrap(byteArrayOf(3, 4)), 1, false)
        assertNull(bounded.snapshot())
        bounded.onSample(ByteBuffer.wrap(byteArrayOf(5)), 2, true)
        bounded.onSample(ByteBuffer.wrap(byteArrayOf(6)), 3, false)
        assertTrue(bounded.ready.value)
        bounded.onFormat(Format.Builder().setSampleMimeType("video/hevc").build())
        assertNull(bounded.snapshot())
    }

    @Test
    fun discardsAnIncompleteRecordingIfWritingFails() {
        buffer.onFormat(format)
        buffer.onSample(ByteBuffer.wrap(byteArrayOf(1)), 0, true)
        buffer.onSample(ByteBuffer.wrap(byteArrayOf(2)), 1, false)
        val store = CapturingStore()
        val failure = runCatching {
            buffer.snapshot()!!.save(store, "Driveway", 100, RecordingWriterFactory { _, _ ->
                throw IOException("Cannot write")
            })
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(store.discarded)
        assertFalse(store.committed)
    }

    private class CapturingStore : RecordingStore {
        var startedAtMs = -1L
        var committed = false
        var discarded = false

        override fun create(title: String, startedAtMs: Long): PendingRecording {
            assertEquals("Driveway", title)
            this.startedAtMs = startedAtMs
            return object : PendingRecording {
                override fun open(): FileOutputStream = error("Writer is supplied by the test")
            }
        }

        override fun list(): List<Recording> = emptyList()
        override fun uri(id: String): Uri? = null
        override fun delete(id: String): Boolean = false
        override fun commit(pending: PendingRecording) { committed = true }
        override fun discard(pending: PendingRecording) { discarded = true }
    }
}
