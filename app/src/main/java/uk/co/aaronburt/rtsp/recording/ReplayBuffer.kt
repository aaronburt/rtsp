package uk.co.aaronburt.rtsp.recording

import androidx.media3.common.Format
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.aaronburt.rtsp.player.VideoSampleTap

private const val WINDOW_US = 30_000_000L
private const val MAX_BUFFER_BYTES = 32 * 1024 * 1024
private const val MAX_SAMPLES = 8_000

/** Keeps compressed video for the current live session. Each saved clip starts on a keyframe. */
internal class ReplayBuffer(private val maxBytes: Int = MAX_BUFFER_BYTES) : VideoSampleTap {
    private val samples = ArrayDeque<ReplaySample>()
    private var format: Format? = null
    private var bytes = 0
    private var latestTimeUs = Long.MIN_VALUE
    private val mutableReady = MutableStateFlow(false)
    val ready = mutableReady.asStateFlow()

    @Synchronized
    override fun onFormat(format: Format) {
        if (format != this.format) clear()
        this.format = format
    }

    @Synchronized
    override fun onSample(data: ByteBuffer, timeUs: Long, keyFrame: Boolean) {
        if (format == null || !data.hasRemaining()) return
        latestTimeUs = maxOf(latestTimeUs, timeUs)
        if (timeUs < latestTimeUs - WINDOW_US) return
        val size = data.remaining()
        if (size > maxBytes) {
            clear()
            return
        }
        while (samples.isNotEmpty() &&
            (samples.first().timeUs < latestTimeUs - WINDOW_US || bytes + size > maxBytes || samples.size >= MAX_SAMPLES)
        ) {
            removeFirst()
            while (samples.firstOrNull()?.keyFrame == false) removeFirst()
        }
        if (samples.isNotEmpty() || keyFrame) {
            val copy = ByteArray(size)
            data.duplicate().get(copy)
            samples.addLast(ReplaySample(copy, timeUs, keyFrame))
            bytes += size
        }
        mutableReady.value = samples.size >= 2
    }

    @Synchronized
    fun snapshot(): ReplayClip? {
        val currentFormat = format ?: return null
        if (!ready.value) return null
        return ReplayClip(currentFormat, samples.toList(), (latestTimeUs - samples.first().timeUs) / 1_000)
    }

    @Synchronized
    override fun onStopped() {
        format = null
        clear()
    }

    private fun removeFirst() {
        bytes -= samples.removeFirst().data.size
    }

    private fun clear() {
        samples.clear()
        bytes = 0
        latestTimeUs = Long.MIN_VALUE
        mutableReady.value = false
    }
}

internal class ReplaySample(val data: ByteArray, val timeUs: Long, val keyFrame: Boolean)

internal class ReplayClip(
    private val format: Format,
    private val samples: List<ReplaySample>,
    private val durationMs: Long,
) {
    fun save(store: RecordingStore, title: String, endMs: Long, factory: RecordingWriterFactory = Mp4RecordingWriter.Factory) {
        val pending = store.create(title, endMs - durationMs)
        try {
            factory.open(pending, format).use { writer ->
                samples.forEach { writer.write(it.data, it.timeUs, it.keyFrame) }
            }
            store.commit(pending)
        } catch (failure: Exception) {
            runCatching { store.discard(pending) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }
}
