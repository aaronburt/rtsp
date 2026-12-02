package uk.co.aaronburt.rtsp.widget

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.snapshot.CaptureOutcome
import uk.co.aaronburt.rtsp.snapshot.SnapshotCapturer
import uk.co.aaronburt.rtsp.snapshot.SnapshotStore

/**
 * Refreshes the given cameras, at most [maxConcurrent] at a time. A failure never escapes: it is
 * recorded as the camera being offline, and the last stored snapshot stays in place.
 */
class WidgetRefresher(
    private val capturer: SnapshotCapturer,
    private val store: SnapshotStore,
    private val report: suspend (cameraId: String, online: Boolean) -> Unit,
    private val maxConcurrent: Int = 2,
    private val cameraTimeoutMs: Long = 25_000,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun refresh(cameras: List<Camera>) {
        val permits = Semaphore(maxConcurrent)
        coroutineScope {
            cameras.map { camera -> async { permits.withPermit { refreshOne(camera) } } }.awaitAll()
        }
    }

    private suspend fun refreshOne(camera: Camera) {
        val outcome = try {
            // The capturer enforces its own, shorter limit. This one only stops a stuck capture holding a permit.
            withTimeoutOrNull(cameraTimeoutMs) { capturer.capture(camera) }
                ?: CaptureOutcome.Offline("Timed out")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            CaptureOutcome.Offline(error.message ?: "Capture failed")
        }
        when (outcome) {
            is CaptureOutcome.Captured -> {
                saveQuietly(camera.id, outcome.jpeg)
                report(camera.id, true)
            }
            CaptureOutcome.Online -> report(camera.id, true)
            is CaptureOutcome.Offline -> report(camera.id, false)
        }
    }

    private suspend fun saveQuietly(cameraId: String, jpeg: ByteArray) {
        try {
            withContext(io) { store.save(cameraId, jpeg) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A full disk keeps the previous snapshot; the camera is still online.
        }
    }
}
