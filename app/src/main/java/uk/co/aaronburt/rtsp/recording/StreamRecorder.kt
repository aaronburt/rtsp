package uk.co.aaronburt.rtsp.recording

import androidx.media3.common.Format
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.aaronburt.rtsp.player.VideoSampleTap

/**
 * Writes the compressed video samples of a stream straight into MP4 files, without re-encoding.
 * [RecordingService] owns the stream connection; this class only turns its samples into files.
 *
 * When the stream drops, the file so far is saved and recording carries on in a new file once the
 * stream is back, until [stop] is called.
 */
class StreamRecorder(
    private val store: RecordingStore,
    private val writerFactory: RecordingWriterFactory = Mp4RecordingWriter.Factory,
    private val clock: () -> Long = System::currentTimeMillis,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "stream-recorder").apply { isDaemon = true }
    },
) : RecordingController {
    private val taps = ConcurrentHashMap<String, CameraTap>()
    private val mutableErrors = MutableSharedFlow<RecordingError>(extraBufferCapacity = 4)

    override val errors: SharedFlow<RecordingError> = mutableErrors.asSharedFlow()

    override fun status(cameraId: String): StateFlow<RecordingStatus> = tap(cameraId).status

    override fun start(cameraId: String, title: String) = tap(cameraId).request(title)

    override fun stop(cameraId: String) = tap(cameraId).cancel()

    fun reportError(cameraId: String, message: String) {
        mutableErrors.tryEmit(RecordingError(cameraId, message))
    }

    /** Every camera that is recording or waiting to start, for the Quick Settings tile. */
    fun recordingCameraIds(): List<String> =
        taps.filterValues { it.status.value != RecordingStatus.Idle }.keys.toList()

    /** The tap to attach to the player that feeds the recording of [cameraId]. */
    fun tapFor(cameraId: String): VideoSampleTap = tap(cameraId)

    private fun tap(cameraId: String): CameraTap = taps.getOrPut(cameraId) { CameraTap(cameraId) }

    private inner class CameraTap(private val cameraId: String) : VideoSampleTap {
        private val mutableStatus = MutableStateFlow<RecordingStatus>(RecordingStatus.Idle)
        val status: StateFlow<RecordingStatus> = mutableStatus.asStateFlow()

        @Volatile
        private var wanted = false

        // Only touched on the executor.
        private var format: Format? = null
        private var title = ""
        private var pending: PendingRecording? = null
        private var writer: RecordingWriter? = null

        fun request(title: String) {
            executor.execute { this.title = title }
            mutableStatus.value = RecordingStatus.Waiting
            wanted = true
        }

        fun cancel() {
            wanted = false
            executor.execute { finish() }
        }

        override fun onFormat(format: Format) {
            executor.execute { this.format = format }
        }

        override fun onSample(data: ByteBuffer, timeUs: Long, keyFrame: Boolean) {
            if (!wanted) return
            val bytes = ByteArray(data.remaining())
            data.get(bytes)
            executor.execute { write(bytes, timeUs, keyFrame) }
        }

        override fun onStopped() {
            executor.execute {
                format = null
                // Keep what was recorded. If recording is still wanted, the next key frame starts a new file.
                finish(after = if (wanted) RecordingStatus.Waiting else RecordingStatus.Idle)
            }
        }

        private fun write(bytes: ByteArray, timeUs: Long, keyFrame: Boolean) {
            if (!wanted && writer == null) return
            try {
                if (writer == null) {
                    if (!keyFrame) return
                    val current = format ?: return
                    val startedAt = clock()
                    val target = store.create(title, startedAt)
                    pending = target
                    writer = writerFactory.open(target, current)
                    mutableStatus.value = RecordingStatus.Active(startedAt)
                }
                writer?.write(bytes, timeUs, keyFrame)
            } catch (e: Exception) {
                wanted = false
                abort()
                mutableErrors.tryEmit(RecordingError(cameraId, e.message ?: "Recording failed"))
            }
        }

        private fun finish(after: RecordingStatus = RecordingStatus.Idle) {
            val target = pending
            val open = writer
            writer = null
            pending = null
            try {
                open?.close()
                target?.let(store::commit)
            } catch (e: Exception) {
                target?.let(store::discard)
                mutableErrors.tryEmit(RecordingError(cameraId, e.message ?: "Could not save recording"))
            } finally {
                mutableStatus.value = after
            }
        }

        private fun abort() {
            val target = pending
            val open = writer
            writer = null
            pending = null
            runCatching { open?.close() }
            target?.let(store::discard)
            mutableStatus.value = RecordingStatus.Idle
        }
    }
}
