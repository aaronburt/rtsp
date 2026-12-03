package uk.co.aaronburt.rtsp.playback.xmeye

import androidx.media3.common.Format
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CancellationException
import uk.co.aaronburt.rtsp.recording.Mp4RecordingWriter
import uk.co.aaronburt.rtsp.recording.PendingRecording
import uk.co.aaronburt.rtsp.recording.RecordingStore
import uk.co.aaronburt.rtsp.recording.RecordingWriter
import uk.co.aaronburt.rtsp.recording.RecordingWriterFactory

/**
 * Copies footage from a Xiongmai/XMEye recorder into MP4 files in a [RecordingStore], without re-encoding.
 * It plays each recording file over DVR-IP (the recorder sends it faster than real time) and writes the
 * video frames it receives, so a range that spans several files becomes one continuous clip. Audio is
 * not kept. Blocking: run it off the main thread, and stop it from another thread with [cancel].
 */
class DvripDownloader(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
    private val store: RecordingStore,
    private val transport: DvripTransport = SocketTransport,
    private val writerFactory: RecordingWriterFactory = Mp4RecordingWriter.Factory,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    @Volatile private var cancelled = false

    @Volatile private var current: DvripClient? = null

    /** Stops the download and throws away the clip being written. Safe to call from any thread. */
    fun cancel() {
        cancelled = true
        runCatching { current?.close() }
    }

    private class Part(val file: DvripFile, val start: LocalDateTime, val end: LocalDateTime)

    /**
     * Saves the footage in [files] between [from] and [to] as [title] clips and returns how many clips were
     * made: one, unless the recorder's video format changed part-way. [onProgress] gets the seconds of
     * footage copied so far and the total wanted, about once a second.
     *
     * @throws DvripException when the recorder cannot be reached or refuses, or there is no footage to copy.
     * @throws CancellationException after [cancel].
     */
    fun download(
        files: List<DvripFile>,
        from: LocalDateTime,
        to: LocalDateTime,
        title: String,
        onProgress: (copiedSeconds: Long, totalSeconds: Long) -> Unit = { _, _ -> },
    ): Int {
        val parts = files.sortedBy { it.begin }.mapNotNull { file ->
            val start = if (file.begin.isAfter(from)) file.begin else from
            val end = if (file.end.isBefore(to)) file.end else to
            if (start.isBefore(end)) Part(file, start, end) else null
        }
        if (parts.isEmpty()) throw DvripException("The recorder has no footage in that time range")
        val totalSeconds = parts.sumOf { java.time.Duration.between(it.start, it.end).seconds }
        val clips = Clips(title)
        val progress = Progress(totalSeconds, onProgress)
        try {
            for (part in parts) {
                checkCancelled()
                copy(part, clips, progress)
            }
            checkCancelled()
            clips.finish()
        } catch (e: Throwable) {
            clips.abort()
            if (cancelled && e !is CancellationException) throw CancellationException("Download cancelled").apply { initCause(e) }
            throw e
        }
        progress.finish()
        return clips.saved
    }

    private fun copy(part: Part, clips: Clips, progress: Progress) {
        val client = DvripClient(host, port, transport)
        current = client
        try {
            client.login(username, password)
            if (cancelled) throw CancellationException("Download cancelled")
            val reader = XmFrameReader(client.openPlayback(part.file, part.start, part.end))
            var fps = DEFAULT_FPS
            var keyTime: LocalDateTime? = null
            var sinceKey = 0L
            var started = false
            var lastKeepAlive = System.nanoTime()
            while (true) {
                checkCancelled()
                val frame = reader.next() ?: break
                if (frame.key) {
                    frame.header.fps?.takeIf { it in 1..MAX_FPS }?.let { fps = it }
                    frame.header.time?.let { keyTime = it }
                    sinceKey = 0
                    XmVideoFormat.fromKeyFrame(frame.header, frame.data, fps)?.let { format ->
                        clips.ensure(format, keyTime ?: part.start)
                        started = true
                    }
                }
                // Frames before the first key frame with parameter sets cannot be decoded.
                if (!started) continue
                val time = keyTime?.plusNanos(sinceKey * NANOS_PER_SECOND / fps)
                if (time != null && !time.isBefore(part.end)) break
                val stepUs = MICROS_PER_SECOND / fps
                clips.write(frame.data, frame.key, stepUs)
                progress.add(stepUs)
                sinceKey++
                if (System.nanoTime() - lastKeepAlive > client.aliveIntervalSeconds * NANOS_PER_SECOND / 2) {
                    client.keepAlive()
                    lastKeepAlive = System.nanoTime()
                }
            }
        } finally {
            current = null
            client.close()
        }
    }

    private fun checkCancelled() {
        if (cancelled) throw CancellationException("Download cancelled")
    }

    private class Progress(private val totalSeconds: Long, private val sink: (Long, Long) -> Unit) {
        private var copiedUs = 0L
        private var reported = -1L

        fun add(us: Long) {
            copiedUs += us
            report(force = false)
        }

        fun report(force: Boolean) {
            val seconds = copiedUs / MICROS_PER_SECOND
            if (force || seconds != reported) {
                reported = seconds
                sink(minOf(seconds, totalSeconds), totalSeconds)
            }
        }

        /** Everything wanted was copied, even if the last frame fell a fraction of a second short of the end time. */
        fun finish() {
            reported = totalSeconds
            sink(totalSeconds, totalSeconds)
        }
    }

    /** The clip being written. A change of video format starts the next one, as an MP4 holds a single format. */
    private inner class Clips(private val title: String) {
        var saved = 0
            private set
        private var pending: PendingRecording? = null
        private var writer: RecordingWriter? = null
        private var format: Format? = null
        private var ptsUs = 0L

        fun ensure(next: Format, startedAt: LocalDateTime) {
            val open = format
            if (writer != null && open != null && XmVideoFormat.sameVideo(open, next)) return
            finish()
            val target = store.create(title, startedAt.atZone(zone).toInstant().toEpochMilli())
            pending = target
            writer = writerFactory.open(target, next)
            format = next
            ptsUs = 0
        }

        fun write(data: ByteArray, key: Boolean, stepUs: Long) {
            writer?.write(data, ptsUs, key)
            ptsUs += stepUs
        }

        fun finish() {
            val target = pending
            val open = writer
            pending = null
            writer = null
            format = null
            if (target == null || open == null) return
            try {
                open.close()
                store.commit(target)
                saved++
            } catch (e: Exception) {
                store.discard(target)
                throw e
            }
        }

        fun abort() {
            val target = pending
            val open = writer
            pending = null
            writer = null
            format = null
            runCatching { open?.close() }
            target?.let(store::discard)
        }
    }

    private companion object {
        const val DEFAULT_FPS = 25
        const val MAX_FPS = 120
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val MICROS_PER_SECOND = 1_000_000L
    }
}
