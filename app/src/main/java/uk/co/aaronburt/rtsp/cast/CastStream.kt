package uk.co.aaronburt.rtsp.cast

import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val TARGET_SEGMENT_US = 1_000_000L
private const val MAX_SEGMENT_US = 6_000_000L
private const val PLAYLIST_SEGMENTS = 6
private const val KEPT_SEGMENTS = 10
private const val LIVE_QUEUE_FRAMES = 300

/** One finished HLS segment. */
class Segment(val sequence: Long, val durationUs: Long, val bytes: ByteArray, val discontinuity: Boolean)

/**
 * Turns one camera's video into what TVs can play: an HLS playlist of short MPEG-TS segments (Chromecast)
 * and an endless MPEG-TS stream (DLNA TVs such as LG webOS). Segments are cut at key frames, so each one
 * is as long as the camera's key frame interval, but at least [TARGET_SEGMENT_US].
 *
 * Frames come in on the player's thread; the HTTP server reads from its own threads.
 */
class CastStream(private val clock: () -> Long = System::nanoTime) {
    private val lock = ReentrantLock()
    private val segmentReady = lock.newCondition()
    private val segments = ArrayDeque<Segment>()
    private val live = CopyOnWriteArrayList<LiveReader>()

    // Guarded by lock.
    private var muxer: TsMuxer? = null
    private var current: java.io.ByteArrayOutputStream? = null
    private var currentStartUs = 0L
    private var nextSequence = 0L
    private var pendingDiscontinuity = false
    private var closed = false

    /** Starts a new stream, as after the camera connects or reconnects. Anything not yet sent is dropped. */
    fun setFormat(codec: VideoCodec, parameterSets: List<ByteArray>) {
        lock.withLock {
            current = null
            val existing = muxer
            // Keep one muxer across reconnects so the endless stream's timestamps and counters run on.
            val changed = if (existing != null && existing.codec == codec) {
                existing.restart(parameterSets)
            } else {
                muxer = TsMuxer(codec, parameterSets)
                existing != null
            }
            // A different size or codec: tell HLS players not to carry decoder state over.
            if (changed && nextSequence > 0) pendingDiscontinuity = true
        }
    }

    fun frame(data: ByteArray, timeUs: Long, keyFrame: Boolean) {
        val packets: ByteArray
        lock.withLock {
            val mux = muxer ?: return
            // Segments start at key frames, unless the camera sends them so rarely that a segment gets too long.
            if (keyFrame || timeUs - currentStartUs >= MAX_SEGMENT_US) cutSegment(timeUs, force = !keyFrame)
            val segment = current ?: return
            packets = mux.frame(data, timeUs, keyFrame, withTables = keyFrame || segment.size() == 0)
            segment.write(packets)
        }
        live.forEach { it.offer(packets, keyFrame) }
    }

    // Caller holds lock.
    private fun cutSegment(timeUs: Long, force: Boolean = false) {
        val open = current
        if (open != null && !force && timeUs - currentStartUs < TARGET_SEGMENT_US) return
        if (open != null && open.size() > 0) {
            segments.addLast(Segment(nextSequence++, timeUs - currentStartUs, open.toByteArray(), pendingDiscontinuity))
            pendingDiscontinuity = false
            while (segments.size > KEPT_SEGMENTS) segments.removeFirst()
            segmentReady.signalAll()
        }
        if (open != null || !force) {
            current = java.io.ByteArrayOutputStream(512 * 1024)
            currentStartUs = timeUs
        }
    }

    /** The live HLS playlist, waiting up to [waitMs] for the first segments when the stream has just started. */
    fun playlist(waitMs: Long = 15_000): String? = lock.withLock {
        val deadline = clock() + TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (segments.size < 2 && !closed) {
            val left = deadline - clock()
            if (left <= 0) break
            segmentReady.awaitNanos(left)
        }
        if (segments.isEmpty()) return null
        val listed = segments.toList().takeLast(PLAYLIST_SEGMENTS)
        val target = (listed.maxOf { it.durationUs } + 999_999) / 1_000_000
        buildString {
            append("#EXTM3U\n")
            append("#EXT-X-VERSION:3\n")
            append("#EXT-X-TARGETDURATION:").append(target.coerceAtLeast(1)).append('\n')
            append("#EXT-X-MEDIA-SEQUENCE:").append(listed.first().sequence).append('\n')
            listed.forEach { segment ->
                if (segment.discontinuity) append("#EXT-X-DISCONTINUITY\n")
                append("#EXTINF:").append(String.format(java.util.Locale.US, "%.3f", segment.durationUs / 1_000_000.0)).append(",\n")
                append("seg").append(segment.sequence).append(".ts\n")
            }
        }
    }

    fun segment(sequence: Long): Segment? = lock.withLock { segments.firstOrNull { it.sequence == sequence } }

    /**
     * Opens an endless MPEG-TS stream. It starts at the next key frame, which begins with the stream
     * tables, so a TV can join at any time. Close the reader when the TV hangs up.
     */
    fun openLive(): LiveReader = LiveReader().also { live.add(it) }

    fun close() {
        lock.withLock {
            closed = true
            muxer = null
            current = null
            segmentReady.signalAll()
        }
        live.forEach { it.end() }
    }

    inner class LiveReader : AutoCloseable {
        private val queue: BlockingQueue<ByteArray> = ArrayBlockingQueue(LIVE_QUEUE_FRAMES)
        private var started = false
        @Volatile private var ended = false

        internal fun offer(packets: ByteArray, keyFrame: Boolean) {
            synchronized(this) {
                if (!started && !keyFrame) return
                started = true
                // A TV that cannot keep up skips ahead to the next key frame rather than falling behind.
                if (!queue.offer(packets)) {
                    queue.clear()
                    started = false
                }
            }
        }

        internal fun end() {
            ended = true
            queue.offer(ByteArray(0))
        }

        /** The next chunk of the stream, an empty array when the stream ended, or null after [timeoutMs]. */
        fun next(timeoutMs: Long): ByteArray? {
            if (ended && queue.isEmpty()) return ByteArray(0)
            return queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
        }

        override fun close() {
            live.remove(this)
        }
    }
}
