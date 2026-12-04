package uk.co.aaronburt.rtsp.cast

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import uk.co.aaronburt.rtsp.player.VideoSampleTap

/**
 * Feeds the compressed frames the player receives into a [CastStream]. Muxing runs on its own thread so
 * that the player is never held up by a slow TV. [onUnsupported] is called with the MIME type of a video
 * codec that TVs cannot be sent, such as MJPEG.
 */
@OptIn(UnstableApi::class)
class CastStreamTap(
    private val stream: CastStream,
    private val onUnsupported: (mimeType: String?) -> Unit,
) : VideoSampleTap {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "cast-mux").apply { isDaemon = true }
    }
    @Volatile private var supported = false

    override fun onFormat(format: Format) {
        val codec = VideoCodec.fromMimeType(format.sampleMimeType)
        supported = codec != null
        if (codec == null) {
            onUnsupported(format.sampleMimeType)
            return
        }
        val parameterSets = format.initializationData.map { it.copyOf() }
        executor.execute { stream.setFormat(codec, parameterSets) }
    }

    override fun onSample(data: ByteBuffer, timeUs: Long, keyFrame: Boolean) {
        if (!supported) return
        val bytes = ByteArray(data.remaining())
        data.get(bytes)
        executor.execute { stream.frame(bytes, timeUs, keyFrame) }
    }

    override fun onStopped() = Unit

    fun release() {
        executor.shutdownNow()
    }
}
