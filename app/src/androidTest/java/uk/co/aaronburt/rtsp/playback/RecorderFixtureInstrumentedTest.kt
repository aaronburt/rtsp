package uk.co.aaronburt.rtsp.playback

import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.fixtures.Fixtures
import uk.co.aaronburt.rtsp.player.TappingRenderersFactory
import uk.co.aaronburt.rtsp.player.VideoSampleTap
import uk.co.aaronburt.rtsp.recording.FileRecordingStore
import uk.co.aaronburt.rtsp.recording.StreamRecorder
import uk.co.aaronburt.rtsp.ui.playback.mediaSource

/**
 * Plays recordings the way the Recordings screen does: from the fake XMEye recorder
 * (tools/rtsp-fixtures/fake_xmeye.py) over DVR-IP, and from MediaMTX through the Hikvision and Dahua
 * RTSP playback URLs. Also copies footage from the recorder to MP4 files and records what is playing.
 */
class RecorderFixtureInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host get() = Fixtures.host
    private val day = LocalDate.of(2026, 1, 15)
    private var player: ExoPlayer? = null

    /** A camera on the recorder. Its URL names no brand, so the app finds the recorder by its open port. */
    private fun camera(channel: Int? = null, password: String = Fixtures.XMEYE_PASSWORD) = Camera(
        id = "recorder-fixture",
        name = "Recorder fixture",
        url = "rtsp://$host:18554/camera",
        username = Fixtures.XMEYE_USERNAME,
        password = password,
        recorderChannel = channel,
    )

    @Before fun requireFixture() = Fixtures.assumeFakeDevices()

    @After fun releasePlayer() {
        instrumentation.runOnMainSync { player?.release() }
    }

    @Test fun findsTheRecorderAndListsTheDaysRecordings() = runBlocking {
        val backend = PlaybackBackends().forCamera(camera())
        assertEquals(RecorderType.Xmeye, backend.type)
        assertTrue(backend.canSearch)

        val spans = backend.recordings(day)

        assertEquals(listOf(LocalTime.of(9, 0), LocalTime.of(12, 30)), spans.map { it.start.toLocalTime() })
        assertTrue(spans.all { it.start.toLocalDate() == day && it.end == it.start.plusSeconds(20) })
    }

    @Test fun aChannelWithoutRecordingsListsNothing() = runBlocking {
        assertEquals(emptyList<RecordingSpan>(), PlaybackBackends().forCamera(camera(channel = 3)).recordings(day))
    }

    @Test fun aWrongPasswordIsReportedAsABadLogin() = runBlocking {
        try {
            PlaybackBackends().forCamera(camera(password = "wrong")).recordings(day)
            fail("Expected the login to be refused")
        } catch (e: PlaybackException) {
            assertEquals(PlaybackException.Kind.BadLogin, e.kind)
        }
    }

    @Test fun playsARecordingFromTheChosenTime() = runBlocking {
        val backend = PlaybackBackends().forCamera(camera())
        val spans = backend.recordings(day)
        val source = backend.open(day.atTime(9, 0, 5), spans)
        assertTrue(source.toString(), source is PlaybackSource.Xmeye)
        assertEquals(day.atTime(9, 0, 5), source!!.start)

        val current = play(source)
        waitFor("the recording to play for a second", 20_000) {
            current.playbackState == Player.STATE_READY && current.isPlaying && current.currentPosition > 1_000
        }
        var size: Pair<Int?, Int?>? = null
        instrumentation.runOnMainSync { size = current.videoFormat?.width to current.videoFormat?.height }
        assertEquals(640 to 360, size)
    }

    @Test fun playbackEndsAtTheEndOfTheRecording() = runBlocking {
        val backend = PlaybackBackends().forCamera(camera())
        val source = backend.open(day.atTime(12, 30, 16), backend.recordings(day))!!

        val current = play(source)
        waitFor("the recording to end", 30_000) { current.playbackState == Player.STATE_ENDED }
    }

    @Test fun hikvisionPlaybackUrlPlays() = runBlocking {
        rtspPlaybackPlays(RecorderType.Hikvision, "rtsp://$host:18554/Streaming/Channels/101")
    }

    @Test fun dahuaPlaybackUrlPlays() = runBlocking {
        rtspPlaybackPlays(RecorderType.Dahua, "rtsp://$host:18554/cam/realmonitor?channel=1&subtype=0")
    }

    private suspend fun rtspPlaybackPlays(type: RecorderType, liveUrl: String) {
        val camera = Camera(
            id = "rtsp-recorder-fixture",
            name = "RTSP recorder fixture",
            url = liveUrl,
            username = Fixtures.USERNAME,
            password = Fixtures.PASSWORD,
            recorderType = type,
        )
        val backend = PlaybackBackends().forCamera(camera)
        val source = backend.open(LocalDateTime.of(day, LocalTime.of(9, 0)), emptyList())
        assertTrue(source.toString(), source is PlaybackSource.Rtsp)

        // MediaMTX ignores the start time and serves the live test pattern, which is enough to show the
        // URL, credentials and RTSP session work; the start time itself is covered by unit tests.
        val current = play(source!!)
        waitFor("the $type playback URL to play", 20_000) {
            current.playbackState == Player.STATE_READY && current.isPlaying && current.currentPosition > 1_000
        }
    }

    @Test fun downloadsARangeAcrossBothRecordingsIntoOneMp4() = runBlocking {
        val backend = PlaybackBackends().forCamera(camera())
        assertTrue(backend.canDownload)
        val spans = backend.recordings(day)
        val store = newStore()
        val progress = mutableListOf<Pair<Long, Long>>()

        // The last 5 seconds of the first recording and the first 5 seconds of the second.
        val clips = backend.download(spans, day.atTime(9, 0, 15), day.atTime(12, 30, 5), "Fixture DVR", store) { copied, total ->
            progress += copied to total
        }

        assertEquals(1, clips)
        assertEquals(10L to 10L, progress.last())
        val recording = store.list().single()
        assertTrue(recording.title, recording.title.startsWith("Fixture DVR"))
        // The footage is stamped with the time it was recorded, not the time it was downloaded.
        assertTrue(recording.id, recording.id.contains("20260115_090015"))
        val info = mp4Info(store.file(recording.id)!!)
        assertEquals(640 to 360, info.width to info.height)
        // 150 frames at 15 frames a second, whichever side of a frame the duration is rounded.
        assertTrue("${info.samples} frames", info.samples in 148..152)
        assertTrue("${info.durationMs} ms", info.durationMs in 9_000..11_000)
    }

    @Test fun aWrongPasswordFailsTheDownloadAsABadLogin() = runBlocking {
        val spans = PlaybackBackends().forCamera(camera()).recordings(day)
        val store = newStore()
        try {
            PlaybackBackends().forCamera(camera(password = "wrong"))
                .download(spans, day.atTime(9, 0, 0), day.atTime(9, 0, 5), "Fixture DVR", store) { _, _ -> }
            fail("Expected the login to be refused")
        } catch (e: PlaybackException) {
            assertEquals(PlaybackException.Kind.BadLogin, e.kind)
        }
        assertTrue(store.list().isEmpty())
    }

    @Test fun savesWhatIsPlayingAsAnMp4() = runBlocking {
        val backend = PlaybackBackends().forCamera(camera())
        val source = backend.open(day.atTime(9, 0, 0), backend.recordings(day))!!
        val store = newStore()
        val recorder = StreamRecorder(store)
        val key = "playback:fixture"
        recorder.start(key, "Fixture DVR")

        val current = play(source, recorder.tapFor(key))
        waitFor("the recording to play for 5 seconds", 30_000) {
            current.playbackState == Player.STATE_READY && current.isPlaying && current.currentPosition > 5_000
        }
        recorder.stop(key)

        // The file is finished on the recorder's own thread.
        val deadline = System.currentTimeMillis() + 10_000
        while (store.list().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(200)
        val info = mp4Info(store.file(store.list().single().id)!!)
        assertEquals(640 to 360, info.width to info.height)
        assertTrue("${info.durationMs} ms", info.durationMs >= 3_000)
        assertTrue("${info.samples} frames", info.samples >= 50)
    }

    private fun newStore() = FileRecordingStore(
        File(instrumentation.targetContext.cacheDir, "recorder-fixture-${System.nanoTime()}").also { it.mkdirs() },
    )

    private class Mp4Info(val width: Int, val height: Int, val durationMs: Long, val samples: Int)

    private fun mp4Info(file: File): Mp4Info {
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        try {
            retriever.setDataSource(file.absolutePath)
            extractor.setDataSource(file.absolutePath)
            extractor.selectTrack(0)
            var samples = 0
            val buffer = ByteBuffer.allocate(1 shl 20)
            while (extractor.readSampleData(buffer, 0) >= 0) {
                samples++
                extractor.advance()
            }
            fun field(key: Int) = retriever.extractMetadata(key)!!.toLong()
            return Mp4Info(
                width = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt(),
                height = field(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt(),
                durationMs = field(MediaMetadataRetriever.METADATA_KEY_DURATION),
                samples = samples,
            )
        } finally {
            retriever.release()
            extractor.release()
        }
    }

    private fun play(source: PlaybackSource, tap: VideoSampleTap? = null): ExoPlayer {
        var created: ExoPlayer? = null
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            created = ExoPlayer.Builder(context, TappingRenderersFactory(context, tap)).build().apply {
                volume = 0f
                setMediaSource(mediaSource(source))
                prepare()
                playWhenReady = true
            }
        }
        return created!!.also { player = it }
    }

    private fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var met = false
            var error: Throwable? = null
            instrumentation.runOnMainSync {
                met = condition()
                error = player?.playerError
            }
            error?.let { throw AssertionError("Player failed while waiting for $what", it) }
            if (met) return
            Thread.sleep(200)
        }
        fail("Timed out waiting for $what")
    }
}
