package uk.co.aaronburt.rtsp.playback

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.recording.NoRecordingStore
import uk.co.aaronburt.rtsp.recording.RecordingStore

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackDownloadsTest {
    private val from = LocalDateTime.of(2026, 12, 3, 8, 0)
    private val to = from.plusMinutes(2)

    private class Backend(
        private val work: suspend (onProgress: (Long, Long) -> Unit) -> Int,
    ) : PlaybackBackend {
        override val type = RecorderType.Xmeye
        override val canSearch = true
        override val canDownload = true
        var stores = mutableListOf<RecordingStore>()
        var titles = mutableListOf<String>()

        override suspend fun recordings(day: LocalDate): List<RecordingSpan> = emptyList()

        override suspend fun open(at: LocalDateTime, spans: List<RecordingSpan>): PlaybackSource? = null

        override suspend fun download(
            spans: List<RecordingSpan>,
            from: LocalDateTime,
            to: LocalDateTime,
            title: String,
            store: RecordingStore,
            onProgress: (copiedSeconds: Long, totalSeconds: Long) -> Unit,
        ): Int {
            stores += store
            titles += title
            return work(onProgress)
        }
    }

    @Test
    fun reportsProgressThenDone() = runTest {
        val finish = CompletableDeferred<Unit>()
        val backend = Backend { onProgress ->
            onProgress(30, 120)
            finish.await()
            1
        }
        val downloads = PlaybackDownloads(NoRecordingStore, backgroundScope)

        downloads.start("cam", "Drive DVR", backend, emptyList(), from, to)
        advanceUntilIdle()
        assertEquals(DownloadStatus.Running("cam", 30, 120), downloads.status.value)
        assertEquals(0.25f, (downloads.status.value as DownloadStatus.Running).fraction, 0.001f)

        finish.complete(Unit)
        advanceUntilIdle()
        assertEquals(DownloadStatus.Done("cam", 1), downloads.status.value)
        assertEquals(listOf("Drive DVR"), backend.titles)
        assertTrue(backend.stores.single() === NoRecordingStore)

        downloads.dismiss()
        assertEquals(DownloadStatus.Idle, downloads.status.value)
    }

    @Test
    fun aFailureIsReportedWithItsMessage() = runTest {
        val downloads = PlaybackDownloads(NoRecordingStore, backgroundScope)
        downloads.start("cam", "Drive DVR", Backend { throw PlaybackException("Disk full", PlaybackException.Kind.Failed) }, emptyList(), from, to)
        advanceUntilIdle()
        assertEquals(DownloadStatus.Failed("cam", "Disk full"), downloads.status.value)
    }

    @Test
    fun cancellingStopsTheDownload() = runTest {
        val never = CompletableDeferred<Unit>()
        val downloads = PlaybackDownloads(NoRecordingStore, backgroundScope)
        downloads.start("cam", "Drive DVR", Backend { never.await(); 1 }, emptyList(), from, to)
        advanceUntilIdle()
        assertTrue(downloads.status.value is DownloadStatus.Running)

        downloads.cancel()
        advanceUntilIdle()
        assertEquals(DownloadStatus.Idle, downloads.status.value)
    }

    @Test
    fun aSecondDownloadWaitsForTheFirst() = runTest {
        val never = CompletableDeferred<Unit>()
        val downloads = PlaybackDownloads(NoRecordingStore, backgroundScope)
        val first = Backend { never.await(); 1 }
        val second = Backend { 1 }
        downloads.start("cam", "One", first, emptyList(), from, to)
        downloads.start("other", "Two", second, emptyList(), from, to)
        advanceUntilIdle()
        assertTrue(second.titles.isEmpty())
        assertEquals(DownloadStatus.Running("cam", 0, 0), downloads.status.value)
    }

    @Test
    fun aRunningDownloadCannotBeDismissed() = runTest {
        val never = CompletableDeferred<Unit>()
        val downloads = PlaybackDownloads(NoRecordingStore, backgroundScope)
        downloads.start("cam", "Drive DVR", Backend { never.await(); 1 }, emptyList(), from, to)
        advanceUntilIdle()
        downloads.dismiss()
        assertTrue(downloads.status.value is DownloadStatus.Running)
    }
}
