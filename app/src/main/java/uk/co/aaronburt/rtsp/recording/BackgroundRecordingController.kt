package uk.co.aaronburt.rtsp.recording

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Records through [RecordingService], so a recording carries on when the person leaves the live view,
 * switches app or locks the screen. [launch] starts the service for a camera.
 */
class BackgroundRecordingController(
    private val recorder: StreamRecorder,
    private val launch: (cameraId: String) -> Unit,
) : RecordingController {
    override val errors: SharedFlow<RecordingError> = recorder.errors

    override fun status(cameraId: String): StateFlow<RecordingStatus> = recorder.status(cameraId)

    override fun start(cameraId: String, title: String) {
        recorder.start(cameraId, title)
        try {
            launch(cameraId)
        } catch (e: Exception) {
            // Android refuses to start a foreground service while the app is in the background.
            recorder.stop(cameraId)
            recorder.reportError(cameraId, e.message ?: "Could not start recording")
        }
    }

    // The service sees the recording go idle and closes its stream connection.
    override fun stop(cameraId: String) = recorder.stop(cameraId)
}
