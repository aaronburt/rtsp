package uk.co.aaronburt.rtsp.playback.xmeye

import android.app.Application
import java.time.LocalDateTime
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.co.aaronburt.rtsp.recording.FakeFolderStore
import uk.co.aaronburt.rtsp.recording.FakePending
import uk.co.aaronburt.rtsp.recording.RecordingWriter
import uk.co.aaronburt.rtsp.recording.RecordingWriterFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DvripDownloaderTest {
    private class Sample(val timeUs: Long, val key: Boolean, val data: ByteArray)

    private class CapturingWriter(val name: String) : RecordingWriter {
        val samples = mutableListOf<Sample>()
        var closed = false

        override fun write(data: ByteArray, timeUs: Long, keyFrame: Boolean) {
            samples += Sample(timeUs, keyFrame, data)
        }

        override fun close() {
            closed = true
        }
    }

    private val store = FakeFolderStore()
    private val writers = mutableListOf<CapturingWriter>()
    private val writerFactory = RecordingWriterFactory { target, _ ->
        CapturingWriter((target as FakePending).name).also { writers += it }
    }

    private val fps = 5
    private val morning = LocalDateTime.of(2026, 12, 3, 8, 0, 0)
    private val noon = LocalDateTime.of(2026, 12, 3, 12, 0, 0)
    private val fileA = DvripFile("/idea0/a.h264", morning, morning.plusSeconds(2), null)
    private val fileB = DvripFile("/idea0/b.h264", noon, noon.plusSeconds(2), null)

    /** A recorder whose files are [streams], each sent in the pieces [cut] makes of it, then the empty end message. */
    private fun recorder(
        streams: Map<String, ByteArray>,
        cut: (ByteArray) -> List<ByteArray> = { listOf(it) },
    ) = FakeRecorder { id, body ->
        when (id) {
            Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11","AliveInterval":20}"""))
            Dvrip.PLAYBACK_CLAIM -> listOf(json(id + 1, """{"Ret":100}"""))
            Dvrip.PLAYBACK -> {
                val playback = body.getJSONObject("OPPlayBack")
                if (playback.getString("Action") == "Start") {
                    val name = playback.getJSONObject("Parameter").getString("FileName")
                    cut(streams.getValue(name)).map { 1422 to it } + (1422 to ByteArray(0))
                } else {
                    emptyList()
                }
            }
            else -> emptyList()
        }
    }

    private fun downloader(recorder: FakeRecorder) =
        DvripDownloader("dvr", 34567, "admin", "pw", store, recorder, writerFactory)

    private fun streams() = mapOf(
        fileA.fileName to XmTestStream.clip(morning, 2, fps),
        fileB.fileName to XmTestStream.clip(noon, 2, fps),
    )

    @Test
    fun joinsTheFilesOfARangeIntoOneClipWithContinuousTime() {
        val clips = downloader(recorder(streams())).download(listOf(fileB, fileA), morning, noon.plusSeconds(10), "Drive DVR")

        assertEquals(1, clips)
        assertEquals(listOf("Drive DVR-0"), store.saved.map { it.id })
        val samples = writers.single().samples
        assertEquals(20, samples.size)
        // 5 frames a second: each sample 200 ms after the last, across the gap between the files.
        assertEquals((0 until 20).map { it * 200_000L }, samples.map { it.timeUs })
        assertEquals((0 until 20).filter { it % 5 == 0 }, samples.indices.filter { samples[it].key })
        assertTrue(writers.single().closed)
    }

    @Test
    fun framesThatStartWithABraceByteAreKept() {
        val recorder = recorder(streams(), cut = XmTestStream::splitAtBraces)
        downloader(recorder).download(listOf(fileA), morning, morning.plusSeconds(2), "Drive DVR")

        val samples = writers.single().samples
        assertEquals(10, samples.size)
        assertTrue(samples.filter { !it.key }.all { it.data.contentEquals(XmTestStream.deltaPayload()) })
        assertTrue(samples.filter { it.key }.all { it.data.contentEquals(XmTestStream.keyPayload()) })
    }

    @Test
    fun stopsAtTheEndOfTheRange() {
        // The recorder sends the whole file; the clip ends when the footage reaches the end time.
        downloader(recorder(streams())).download(listOf(fileA), morning, morning.plusSeconds(1), "Drive DVR")
        assertEquals(5, writers.single().samples.size)
    }

    @Test
    fun asksTheRecorderForTheOverlapOfEachFile() {
        val recorder = recorder(streams())
        downloader(recorder).download(listOf(fileA, fileB), morning.plusSeconds(1), noon.plusSeconds(1), "Drive DVR")

        val claims = recorder.requests.filter { it.first == Dvrip.PLAYBACK_CLAIM }.map { it.second.getJSONObject("OPPlayBack") }
        assertEquals(listOf("2026-12-03 08:00:01", "2026-12-03 12:00:00"), claims.map { it.getString("StartTime") })
        assertEquals(listOf("2026-12-03 08:00:02", "2026-12-03 12:00:01"), claims.map { it.getString("EndTime") })
    }

    @Test
    fun reportsProgressInSecondsOfFootage() {
        val progress = mutableListOf<Pair<Long, Long>>()
        downloader(recorder(streams())).download(listOf(fileA, fileB), morning, noon.plusSeconds(2), "Drive DVR") { copied, total ->
            progress += copied to total
        }
        assertEquals(4L, progress.last().second)
        assertEquals(4L to 4L, progress.last())
        assertEquals(progress.sortedBy { it.first }, progress)
    }

    @Test
    fun aChangeOfVideoFormatStartsAnotherClip() {
        val changed = mapOf(
            fileA.fileName to XmTestStream.clip(morning, 2, fps),
            fileB.fileName to XmTestStream.clip(noon, 2, fps, spsTail = 0x2C),
        )
        val clips = downloader(recorder(changed)).download(listOf(fileA, fileB), morning, noon.plusSeconds(2), "Drive DVR")

        assertEquals(2, clips)
        assertEquals(2, store.saved.size)
        assertEquals(listOf(10, 10), writers.map { it.samples.size })
    }

    @Test
    fun cancellingDiscardsTheClip() {
        val downloader = downloader(recorder(streams()))
        try {
            downloader.download(listOf(fileA, fileB), morning, noon.plusSeconds(2), "Drive DVR") { copied, _ ->
                if (copied >= 1) downloader.cancel()
            }
            fail("Expected the download to be cancelled")
        } catch (_: CancellationException) {
        }
        assertTrue(store.saved.isEmpty())
        assertEquals(listOf("Drive DVR-0"), store.discarded)
    }

    @Test
    fun aRangeWithNoFootageFails() {
        try {
            downloader(recorder(streams())).download(listOf(fileA), noon, noon.plusMinutes(1), "Drive DVR")
            fail("Expected an error")
        } catch (e: DvripException) {
            assertTrue(e.message.orEmpty().contains("no footage"))
        }
        assertTrue(writers.isEmpty())
    }

    @Test
    fun aRefusedPlaybackFailsAndSavesNothing() {
        val refusing = FakeRecorder { id, _ ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                else -> listOf(json(id + 1, """{"Ret":103}"""))
            }
        }
        try {
            downloader(refusing).download(listOf(fileA), morning, morning.plusSeconds(2), "Drive DVR")
            fail("Expected an error")
        } catch (e: DvripException) {
            assertEquals(103, e.code)
        }
        assertTrue(store.saved.isEmpty())
    }
}
