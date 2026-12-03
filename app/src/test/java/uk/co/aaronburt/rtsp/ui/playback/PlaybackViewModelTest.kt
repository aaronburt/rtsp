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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.FakeCameraRepository
import uk.co.aaronburt.rtsp.playback.PlaybackBackend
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

    private class FakeBackend(private val byDay: Map<LocalDate, List<RecordingSpan>>) : PlaybackBackend {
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

    private fun viewModel(backend: PlaybackBackend) = PlaybackViewModel(
        cameraId = "cam",
        repository = FakeCameraRepository(listOf(camera)),
        backends = PlaybackBackendProvider { backend },
        today = { today },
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
}
