package uk.co.aaronburt.rtsp.playback

import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.recording.RecordingStore

/** Progress of copying recorder footage to the device. [cameraId] is the camera whose recorder is being copied. */
sealed interface DownloadStatus {
    data object Idle : DownloadStatus

    data class Running(val cameraId: String, val copiedSeconds: Long, val totalSeconds: Long) : DownloadStatus {
        val fraction: Float get() = if (totalSeconds > 0) (copiedSeconds.toFloat() / totalSeconds).coerceIn(0f, 1f) else 0f
    }

    data class Done(val cameraId: String, val clips: Int) : DownloadStatus

    data class Failed(val cameraId: String, val message: String) : DownloadStatus
}

/**
 * Copies footage from a recorder into the app's recordings. One download runs at a time, and it carries
 * on when the person leaves the Playback screen, but not once Android stops the app.
 */
interface PlaybackDownloader {
    val status: StateFlow<DownloadStatus>

    /** Starts copying [from] to [to] of [spans] unless a download is already running. */
    fun start(
        cameraId: String,
        title: String,
        backend: PlaybackBackend,
        spans: List<RecordingSpan>,
        from: LocalDateTime,
        to: LocalDateTime,
    )

    /** Stops a running download and discards what it had saved so far. */
    fun cancel()

    /** Clears a finished or failed download from [status]. */
    fun dismiss()
}

object NoPlaybackDownloader : PlaybackDownloader {
    override val status: StateFlow<DownloadStatus> = MutableStateFlow<DownloadStatus>(DownloadStatus.Idle).asStateFlow()

    override fun start(
        cameraId: String,
        title: String,
        backend: PlaybackBackend,
        spans: List<RecordingSpan>,
        from: LocalDateTime,
        to: LocalDateTime,
    ) = Unit

    override fun cancel() = Unit

    override fun dismiss() = Unit
}

class PlaybackDownloads(
    private val store: RecordingStore,
    private val scope: CoroutineScope,
) : PlaybackDownloader {
    private val mutableStatus = MutableStateFlow<DownloadStatus>(DownloadStatus.Idle)
    override val status: StateFlow<DownloadStatus> = mutableStatus.asStateFlow()
    private var job: Job? = null

    @Synchronized
    override fun start(
        cameraId: String,
        title: String,
        backend: PlaybackBackend,
        spans: List<RecordingSpan>,
        from: LocalDateTime,
        to: LocalDateTime,
    ) {
        if (mutableStatus.value is DownloadStatus.Running) return
        mutableStatus.value = DownloadStatus.Running(cameraId, 0, 0)
        job = scope.launch {
            try {
                val clips = backend.download(spans, from, to, title, store) { copied, total ->
                    mutableStatus.value = DownloadStatus.Running(cameraId, copied, total)
                }
                mutableStatus.value = DownloadStatus.Done(cameraId, clips)
            } catch (cancelled: CancellationException) {
                mutableStatus.value = DownloadStatus.Idle
                throw cancelled
            } catch (e: Exception) {
                mutableStatus.value = DownloadStatus.Failed(cameraId, e.message ?: "The download failed")
            }
        }
    }

    @Synchronized
    override fun cancel() {
        job?.cancel()
        job = null
    }

    override fun dismiss() {
        if (mutableStatus.value !is DownloadStatus.Running) mutableStatus.value = DownloadStatus.Idle
    }
}
