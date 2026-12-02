package uk.co.aaronburt.rtsp.snapshot

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.player.CameraConnectionTester
import uk.co.aaronburt.rtsp.player.ConnectionResult
import uk.co.aaronburt.rtsp.player.LiveStreamController
import uk.co.aaronburt.rtsp.player.Media3Engine
import uk.co.aaronburt.rtsp.player.PlayerEngine
import uk.co.aaronburt.rtsp.player.ReconnectPolicy
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.player.awaitFirstFrame
import uk.co.aaronburt.rtsp.player.toStreamConfig

sealed interface CaptureOutcome {
    /** A frame was captured and encoded. The camera is online. */
    class Captured(val jpeg: ByteArray) : CaptureOutcome

    /** The camera streams, but no usable frame could be read back. */
    data object Online : CaptureOutcome

    data class Offline(val reason: String) : CaptureOutcome
}

fun interface SnapshotCapturer {
    suspend fun capture(camera: Camera): CaptureOutcome
}

private const val CAPTURE_TIMEOUT_MS = 20_000L
private const val FRAMES_BEFORE_CAPTURE = 3L
private const val FRAMES_BETWEEN_ATTEMPTS = 2L
private const val MAX_BLANK_ATTEMPTS = 4
private const val FALLBACK_WIDTH = 640
private const val FALLBACK_HEIGHT = 360

/**
 * Takes a preview of a camera without any UI, the same way the camera list does: the sub stream, muted,
 * one frame once video is rendering. Frames go to an offscreen [GlFrameGrabber] instead of a view.
 * When the device cannot create that GL target, it only checks whether the camera is reachable.
 */
class BackgroundSnapshotCapturer(
    context: Context,
    private val tester: CameraConnectionTester,
    private val timeoutMs: Long = CAPTURE_TIMEOUT_MS,
    private val engineFactory: (Context) -> PlayerEngine = { Media3Engine(it) },
    private val grabberFactory: suspend () -> GlFrameGrabber? = { GlFrameGrabber.open() },
) : SnapshotCapturer {
    private val appContext = context.applicationContext

    // Media3 players belong to one looper, so everything that touches the player runs on the main thread.
    override suspend fun capture(camera: Camera): CaptureOutcome = withContext(Dispatchers.Main) {
        val opened = try {
            grabberFactory()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val grabber = opened ?: return@withContext reachability(camera)
        try {
            grab(camera, grabber)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            CaptureOutcome.Offline(error.message ?: "Capture failed")
        } finally {
            grabber.close()
        }
    }

    private suspend fun grab(camera: Camera, grabber: GlFrameGrabber): CaptureOutcome = coroutineScope {
        val controller = LiveStreamController(engineFactory(appContext), this, ReconnectPolicy(maxAttempts = 0))
        var connected = false
        try {
            controller.setMuted(true)
            controller.setSurface(grabber.surface)
            controller.start(camera.toStreamConfig(), StreamQuality.Sub)
            val jpeg = withTimeoutOrNull(timeoutMs) {
                connected = controller.awaitFirstFrame()
                if (connected) readFrame(controller, grabber) else null
            }
            when {
                jpeg != null -> CaptureOutcome.Captured(jpeg)
                connected -> CaptureOutcome.Online
                else -> CaptureOutcome.Offline("Camera did not respond with a playable stream")
            }
        } finally {
            // The player must let go of the surface before the grabber tears its GL context down.
            controller.release()
        }
    }

    private suspend fun readFrame(controller: LiveStreamController, grabber: GlFrameGrabber): ByteArray? {
        grabber.frameCount.first { it >= FRAMES_BEFORE_CAPTURE }
        repeat(MAX_BLANK_ATTEMPTS) {
            val (width, height) = captureSize(controller.frameSize.value, FALLBACK_WIDTH, FALLBACK_HEIGHT, PREVIEW_MAX_DIMENSION)
            val bitmap = grabber.capture(width, height)
            if (bitmap != null) {
                try {
                    if (!isBlankBitmap(bitmap)) return bitmap.encodePreviewJpeg()
                } finally {
                    bitmap.recycle()
                }
            }
            val next = grabber.frameCount.value + FRAMES_BETWEEN_ATTEMPTS
            grabber.frameCount.first { it >= next }
        }
        return null
    }

    private suspend fun reachability(camera: Camera): CaptureOutcome = when (val result = tester.test(camera)) {
        ConnectionResult.Available -> CaptureOutcome.Online
        is ConnectionResult.Failed -> CaptureOutcome.Offline(result.reason)
    }
}
