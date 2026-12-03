package uk.co.aaronburt.rtsp.ui.playback

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.FakeCameraRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.aaronburt.rtsp.playback.DownloadStatus
import uk.co.aaronburt.rtsp.playback.PlaybackBackend
import uk.co.aaronburt.rtsp.playback.PlaybackDownloader
import uk.co.aaronburt.rtsp.recording.RecordingController
import uk.co.aaronburt.rtsp.recording.RecordingError
import uk.co.aaronburt.rtsp.recording.RecordingStatus
import uk.co.aaronburt.rtsp.playback.PlaybackBackendProvider
import uk.co.aaronburt.rtsp.playback.PlaybackException
import uk.co.aaronburt.rtsp.playback.PlaybackSource
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.playback.RecordingSpan

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private val today = LocalDate.of(2026, 12, 3)
    private val camera = Camera(id = "cam", name = "Drive", url = "rtsp://dvr/user=admin&password=x&channel=1&stream=0.sdp")

    private class FakeBackend(
        private val byDay: Map<LocalDate, List<RecordingSpan>>,
        override val canDownload: Boolean = false,
    ) : PlaybackBackend {
        override val type = RecorderType.Xmeye
        override val canSearch = true
        val days = mutableListOf<LocalDate>()

        override suspend fun recordings(day: LocalDate): List<RecordingSpan> {
            days += day
            return byDay[day].orEmpty()
        }

        override suspend fun open(at: LocalDateTime, spans: List<RecordingSpan>): PlaybackSource? {
            val span = spans.firstOrNull { at in it } ?: spans.filter { it.start.isAfter(at) }.minByOrNull { it.start } ?: return null
            return PlaybackSource.Rtsp(span.reference.orEmpty(), maxOf(at, span.start))
        }
    }

    private fun at(hour: Int, minute: Int, second: Int = 0) = today.atTime(hour, minute, second)

    private val spans = listOf(
        RecordingSpan(at(8, 0), at(8, 3), "a"),
        RecordingSpan(at(8, 3), at(8, 5), "b"),
        RecordingSpan(at(9, 0), at(9, 1), "c"),
    )

    private fun viewModel(
        backend: PlaybackBackend,
        downloader: PlaybackDownloader = uk.co.aaronburt.rtsp.playback.NoPlaybackDownloader,
        recorder: RecordingController = uk.co.aaronburt.rtsp.recording.NoRecordingController,
    ) = PlaybackViewModel(
        cameraId = "cam",
        repository = FakeCameraRepository(listOf(camera)),
        backends = PlaybackBackendProvider { backend },
        today = { today },
        downloader = downloader,
        recorder = recorder,
    )

    @Test
    fun loadsTodaysRecordingsAndMergesTouchingFiles() = runTest(dispatcher) {
        val vm = viewModel(FakeBackend(mapOf(today to spans)))
        advanceUntilIdle()
        val state = vm.state.value
        assertEquals(RecorderType.Xmeye, state.type)
        assertEquals(3, state.recordings.size)
        assertEquals(listOf(at(8, 0) to at(8, 5), at(9, 0) to at(9, 1)), state.segments.map { it.start to it.end })
        assertNull(state.source)
    }

    @Test
    fun playingATimeOpensTheFileHoldingIt() = runTest(dispatcher) {
        val vm = viewModel(FakeBackend(mapOf(today to spans)))
        advanceUntilIdle()
        vm.playAt(at(8, 4))
        advanceUntilIdle()
        val source = vm.state.value.source as PlaybackSource.Rtsp
        assertEquals("b", source.url)
        assertEquals(at(8, 4), vm.state.value.position)
        vm.onProgress(30_000)
        assertEquals(at(8, 4, 30), vm.state.value.position)
    }

    @Test
    fun theEndOfAFileMovesOnToTheNext() = runTest(dispatcher) {
        val vm = viewModel(FakeBackend(mapOf(today to spans)))
        advanceUntilIdle()
        vm.playAt(at(8, 0))
        advanceUntilIdle()
        vm.onProgress(180_000)
        vm.onEnded()
        advanceUntilIdle()
        assertEquals("b", (vm.state.value.source as PlaybackSource.Rtsp).url)
        vm.onProgress(120_000)
        vm.onEnded()
        advanceUntilIdle()
        assertEquals("c", (vm.state.value.source as PlaybackSource.Rtsp).url)
        vm.onProgress(60_000)
        vm.onEnded()
        advanceUntilIdle()
        assertTrue(vm.state.value.ended)
        assertNull(vm.state.value.source)
    }

    @Test
    fun skipOpensANewStreamFromTheCurrentPosition() = runTest(dispatcher) {
        val vm = viewModel(FakeBackend(mapOf(today to spans)))
        advanceUntilIdle()
        vm.playAt(at(8, 1))
        advanceUntilIdle()
        val generation = vm.state.value.sourceGeneration
        vm.skip(30)
        advanceUntilIdle()
        assertEquals(at(8, 1, 30), vm.state.value.position)
        assertEquals(generation + 1, vm.state.value.sourceGeneration)
    }

    @Test
    fun dayNavigationStopsAtToday() = runTest(dispatcher) {
        val yesterday = today.minusDays(1)
        val backend = FakeBackend(mapOf(today to spans))
        val vm = viewModel(backend)
        advanceUntilIdle()
        vm.nextDay()
        assertEquals(today, vm.state.value.day)
        vm.previousDay()
        advanceUntilIdle()
        assertEquals(yesterday, vm.state.value.day)
        assertTrue(vm.state.value.recordings.isEmpty())
        assertEquals(listOf(today, yesterday), backend.days)
    }

    @Test
    fun backendErrorsAreShownWithRetry() = runTest(dispatcher) {
        var fail = true
        val vm = PlaybackViewModel(
            cameraId = "cam",
            repository = FakeCameraRepository(listOf(camera)),
            backends = PlaybackBackendProvider {
                if (fail) throw PlaybackException("The recorder rejected the username or password", PlaybackException.Kind.BadLogin)
                FakeBackend(mapOf(today to spans))
            },
            today = { today },
        )
        advanceUntilIdle()
        assertEquals("The recorder rejected the username or password", vm.state.value.error)
        fail = false
        vm.retry()
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertEquals(3, vm.state.value.recordings.size)
    }

    private class FakeDownloader : PlaybackDownloader {
        class Request(val cameraId: String, val title: String, val from: LocalDateTime, val to: LocalDateTime, val spans: Int)

        val requests = mutableListOf<Request>()
        var cancelled = false
        val mutableStatus = MutableStateFlow<DownloadStatus>(DownloadStatus.Idle)
        override val status: StateFlow<DownloadStatus> = mutableStatus.asStateFlow()

        override fun start(
            cameraId: String,
            title: String,
            backend: PlaybackBackend,
            spans: List<RecordingSpan>,
            from: LocalDateTime,
            to: LocalDateTime,
        ) {
            requests += Request(cameraId, title, from, to, spans.size)
        }

        override fun cancel() {
            cancelled = true
        }

        override fun dismiss() {
            mutableStatus.value = DownloadStatus.Idle
        }
    }

    private class FakeRecording : RecordingController {
        val statuses = MutableStateFlow<RecordingStatus>(RecordingStatus.Idle)
        val started = mutableListOf<Pair<String, String>>()
        val stopped = mutableListOf<String>()
        override val errors = MutableSharedFlow<RecordingError>(extraBufferCapacity = 4)

        override fun status(cameraId: String): StateFlow<RecordingStatus> = statuses

        override fun start(cameraId: String, title: String) {
            started += cameraId to title
            statuses.value = RecordingStatus.Waiting
        }

        override fun stop(cameraId: String) {
            stopped += cameraId
            statuses.value = RecordingStatus.Idle
        }
    }

    @Test
    fun downloadControlsAppearOnlyForRecordersThatCanDownload() = runTest(dispatcher) {
        val plain = viewModel(FakeBackend(mapOf(today to spans)))
        advanceUntilIdle()
        assertFalse(plain.state.value.canDownload)
        val capable = viewModel(FakeBackend(mapOf(today to spans), canDownload = true))
        advanceUntilIdle()
        assertTrue(capable.state.value.canDownload)
    }

    @Test
    fun theMarkedClipIsDownloadedFromStartToEnd() = runTest(dispatcher) {
        val downloader = FakeDownloader()
        val vm = viewModel(FakeBackend(mapOf(today to spans), canDownload = true), downloader = downloader)
        advanceUntilIdle()
        vm.playAt(at(8, 1))
        advanceUntilIdle()
        vm.markClipStart()
        vm.onProgress(90_000)
        vm.markClipEnd()
        assertEquals(at(8, 1) to at(8, 2, 30), vm.state.value.clip)

        vm.downloadClip()

        val request = downloader.requests.single()
        assertEquals("cam", request.cameraId)
        assertEquals("Drive DVR", request.title)
        assertEquals(at(8, 1), request.from)
        assertEquals(at(8, 2, 30), request.to)
        assertEquals(3, request.spans)
    }

    @Test
    fun aClipNeedsAnEndAfterItsStart() = runTest(dispatcher) {
        val downloader = FakeDownloader()
        val vm = viewModel(FakeBackend(mapOf(today to spans), canDownload = true), downloader = downloader)
        advanceUntilIdle()
        vm.playAt(at(8, 1))
        advanceUntilIdle()
        vm.downloadClip()
        assertTrue(vm.state.value.clipError != null)
        vm.markClipEnd()
        vm.onProgress(60_000)
        vm.markClipStart()
        assertNull(vm.state.value.clip)
        vm.downloadClip()
        assertTrue(downloader.requests.isEmpty())
        vm.clearClip()
        assertNull(vm.state.value.clipStart)
        assertNull(vm.state.value.clipError)
    }

    @Test
    fun aWholeRecordingIsDownloadedFromItsSegment() = runTest(dispatcher) {
        val downloader = FakeDownloader()
        val vm = viewModel(FakeBackend(mapOf(today to spans), canDownload = true), downloader = downloader)
        advanceUntilIdle()
        vm.downloadSegment(vm.state.value.segments.first())
        assertEquals(at(8, 0) to at(8, 5), downloader.requests.single().let { it.from to it.to })
    }

    @Test
    fun nothingIsDownloadedFromARecorderThatCannot() = runTest(dispatcher) {
        val downloader = FakeDownloader()
        val vm = viewModel(FakeBackend(mapOf(today to spans)), downloader = downloader)
        advanceUntilIdle()
        vm.downloadSegment(vm.state.value.segments.first())
        assertTrue(downloader.requests.isEmpty())
    }

    @Test
    fun onlyThisCamerasDownloadShowsOnItsScreen() = runTest(dispatcher) {
        val downloader = FakeDownloader()
        val vm = viewModel(FakeBackend(mapOf(today to spans), canDownload = true), downloader = downloader)
        advanceUntilIdle()
        downloader.mutableStatus.value = DownloadStatus.Running("other", 5, 10)
        advanceUntilIdle()
        assertEquals(DownloadStatus.Idle, vm.state.value.download)
        downloader.mutableStatus.value = DownloadStatus.Running("cam", 5, 10)
        advanceUntilIdle()
        assertEquals(DownloadStatus.Running("cam", 5, 10), vm.state.value.download)
        vm.cancelDownload()
        assertTrue(downloader.cancelled)
    }

    @Test
    fun recordingWhatIsPlayingUsesItsOwnKeyAndStopsWhenPlaybackEnds() = runTest(dispatcher) {
        val recording = FakeRecording()
        val vm = viewModel(FakeBackend(mapOf(today to spans)), recorder = recording)
        advanceUntilIdle()
        vm.playAt(at(9, 0))
        advanceUntilIdle()

        vm.toggleRecording()
        advanceUntilIdle()
        assertEquals(listOf("playback:cam" to "Drive DVR"), recording.started)
        assertTrue(vm.state.value.recording)

        // The last recording of the day finishes, so there is nothing left to record.
        vm.onProgress(60_000)
        vm.onEnded()
        advanceUntilIdle()
        assertEquals(listOf("playback:cam"), recording.stopped)
        assertFalse(vm.state.value.recording)
    }

    @Test
    fun stoppingARecordingByHandAndFailuresAreShown() = runTest(dispatcher) {
        val recording = FakeRecording()
        val vm = viewModel(FakeBackend(mapOf(today to spans)), recorder = recording)
        advanceUntilIdle()
        vm.toggleRecording()
        advanceUntilIdle()
        recording.errors.emit(RecordingError("playback:cam", "disk full"))
        recording.errors.emit(RecordingError("cam", "not mine"))
        advanceUntilIdle()
        assertEquals("disk full", vm.state.value.recordingError)

        vm.toggleRecording()
        advanceUntilIdle()
        assertEquals(listOf("playback:cam"), recording.stopped)
        assertFalse(vm.state.value.recording)
    }
}
