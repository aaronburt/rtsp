package uk.co.aaronburt.rtsp.recording

import android.app.Application
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StreamRecorderTest {
    private val store = FakeFolderStore()
    private val writes = mutableListOf<Pair<String, Long>>()
    private var failWrites = false
    private var now = 1_000L

    private val recorder = StreamRecorder(
        store = store,
        writerFactory = { target, _ ->
            val name = (target as FakePending).name
            object : RecordingWriter {
                override fun write(data: ByteArray, timeUs: Long, keyFrame: Boolean) {
                    if (failWrites) throw IOException("disk full")
                    writes += name to timeUs
                }

                override fun close() = Unit
            }
        },
        clock = { now },
        executor = DirectExecutor(),
    )

    private val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(640).setHeight(360).build()

    private fun sample(timeUs: Long, keyFrame: Boolean) =
        recorder.tapFor("cam").onSample(ByteBuffer.wrap(byteArrayOf(1, 2, 3)), timeUs, keyFrame)

    @Test
    fun waitsForAKeyFrameThenSavesTheFileOnStop() {
        recorder.tapFor("cam").onFormat(format)
        recorder.start("cam", "Front door")
        assertEquals(RecordingStatus.Waiting, recorder.status("cam").value)

        sample(0, keyFrame = false)
        assertTrue(writes.isEmpty())
        sample(10, keyFrame = true)
        sample(20, keyFrame = false)
        assertEquals(RecordingStatus.Active(1_000L), recorder.status("cam").value)

        recorder.stop("cam")
        assertEquals(RecordingStatus.Idle, recorder.status("cam").value)
        assertEquals(listOf("Front door-0"), store.saved.map { it.id })
        assertEquals(listOf(10L, 20L), writes.map { it.second })
    }

    @Test
    fun aDroppedStreamSavesTheFileAndCarriesOnInANewOneWhenItIsBack() {
        val tap = recorder.tapFor("cam")
        tap.onFormat(format)
        recorder.start("cam", "Garage")
        sample(10, keyFrame = true)

        tap.onStopped()
        assertEquals(listOf("Garage-0"), store.saved.map { it.id })
        assertEquals(RecordingStatus.Waiting, recorder.status("cam").value)

        now = 5_000L
        tap.onFormat(format)
        sample(30, keyFrame = true)
        assertEquals(RecordingStatus.Active(5_000L), recorder.status("cam").value)
        recorder.stop("cam")
        assertEquals(listOf("Garage-0", "Garage-1"), store.saved.map { it.id })
    }

    @Test
    fun aFailedWriteDiscardsTheFileAndStops() {
        recorder.tapFor("cam").onFormat(format)
        recorder.start("cam", "Drive")
        failWrites = true
        sample(10, keyFrame = true)

        assertEquals(RecordingStatus.Idle, recorder.status("cam").value)
        assertEquals(listOf("Drive-0"), store.discarded)
        assertTrue(store.saved.isEmpty())
        // Later samples are ignored rather than starting a new file.
        failWrites = false
        sample(20, keyFrame = true)
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun aLostFolderStopsRecordingWithAClearError() = runTest {
        val errors = mutableListOf<RecordingError>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { recorder.errors.toList(errors) }
        store.accessible = false
        recorder.tapFor("cam").onFormat(format)
        recorder.start("cam", "Porch")
        sample(10, keyFrame = true)

        assertEquals(RecordingStatus.Idle, recorder.status("cam").value)
        assertTrue(store.saved.isEmpty())
        assertEquals(listOf(RecordingError("cam", FolderAccessLostException().message!!)), errors)
    }
}
