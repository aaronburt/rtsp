package uk.co.aaronburt.rtsp.playback

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.playback.xmeye.Dvrip
import uk.co.aaronburt.rtsp.playback.xmeye.DvripDownloader
import uk.co.aaronburt.rtsp.playback.xmeye.DvripClient
import uk.co.aaronburt.rtsp.playback.xmeye.DvripException
import uk.co.aaronburt.rtsp.playback.xmeye.DvripFile
import uk.co.aaronburt.rtsp.playback.xmeye.DvripPlayback
import uk.co.aaronburt.rtsp.playback.xmeye.DvripTransport
import uk.co.aaronburt.rtsp.playback.xmeye.SocketTransport
import uk.co.aaronburt.rtsp.recording.RecordingStore
import uk.co.aaronburt.rtsp.storage.injectUrlCredentials

/** What the player should open. [start] is the recorder time the stream begins at. */
sealed interface PlaybackSource {
    val start: LocalDateTime

    data class Rtsp(val url: String, override val start: LocalDateTime) : PlaybackSource {
        override fun toString(): String = "Rtsp(from $start)"
    }

    data class Xmeye(val playback: DvripPlayback) : PlaybackSource {
        override val start: LocalDateTime get() = playback.start
    }
}

class PlaybackException(message: String, val kind: Kind, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind { BadLogin, Unreachable, Unsupported, Failed }
}

/** One way of reaching a recorder's footage. Implementations block on the network, so call them off the main thread. */
interface PlaybackBackend {
    val type: RecorderType

    /** False when the recorder cannot list its recordings, so the user picks a time instead. */
    val canSearch: Boolean

    suspend fun recordings(day: LocalDate): List<RecordingSpan>

    /** A stream from [at], or the next recording after it in [spans]; null when there is nothing to play. */
    suspend fun open(at: LocalDateTime, spans: List<RecordingSpan>): PlaybackSource?

    /** True when footage can be copied to the device. Other recorders only play it at live speed. */
    val canDownload: Boolean get() = false

    /**
     * Saves the footage in [spans] between [from] and [to] to [store] as MP4 clips titled [title], and
     * returns how many clips were made. [onProgress] gets the seconds copied and the seconds wanted.
     */
    suspend fun download(
        spans: List<RecordingSpan>,
        from: LocalDateTime,
        to: LocalDateTime,
        title: String,
        store: RecordingStore,
        onProgress: (copiedSeconds: Long, totalSeconds: Long) -> Unit,
    ): Int = throw PlaybackException("This recorder type can't download recordings", PlaybackException.Kind.Unsupported)
}

/** Finds how to reach a camera's recordings. */
fun interface PlaybackBackendProvider {
    /** Throws [PlaybackException] when the camera's recordings cannot be reached. */
    suspend fun forCamera(camera: Camera): PlaybackBackend
}

/** For tests and previews: no camera has playback. */
val NoPlayback = PlaybackBackendProvider {
    throw PlaybackException("Playback is not available", PlaybackException.Kind.Unsupported)
}

/** Picks the backend for a camera: its chosen recorder type, or a guess from its URL and open ports. */
class PlaybackBackends(
    private val portOpen: suspend (host: String, port: Int) -> Boolean = ::isPortOpen,
    private val transport: DvripTransport = SocketTransport,
) : PlaybackBackendProvider {
    override suspend fun forCamera(camera: Camera): PlaybackBackend {
        val address = RecorderAddress.parse(camera.activeUrl)
            ?: throw PlaybackException("The camera's address could not be read", PlaybackException.Kind.Unsupported)
        val username = camera.username.ifEmpty { address.username.orEmpty() }
        val password = camera.password.ifEmpty { address.password.orEmpty() }
        val channel = (camera.recorderChannel ?: address.channel ?: 1).coerceAtLeast(1)
        val type = when (camera.recorderType) {
            RecorderType.Off -> throw PlaybackException("Playback is turned off for this camera", PlaybackException.Kind.Unsupported)
            RecorderType.Auto -> detectRecorderType(camera.activeUrl)
                ?: RecorderType.Xmeye.takeIf { portOpen(address.host, camera.recorderPort ?: Dvrip.DEFAULT_PORT) }
                ?: throw PlaybackException(
                    "The app could not tell which recorder this camera uses. Choose the recorder type in the camera's settings.",
                    PlaybackException.Kind.Unsupported,
                )
            else -> camera.recorderType
        }
        return when (type) {
            RecorderType.Xmeye -> XmeyeBackend(
                host = address.host,
                port = camera.recorderPort ?: Dvrip.DEFAULT_PORT,
                channel = channel,
                username = username,
                password = password,
                transport = transport,
            )
            RecorderType.Hikvision, RecorderType.Dahua -> RtspUrlBackend(
                type = type,
                host = address.host,
                port = camera.recorderPort ?: address.rtspPort,
                channel = channel,
                username = username,
                password = password,
            )
            RecorderType.Auto, RecorderType.Off -> error("resolved above")
        }
    }

    companion object {
        suspend fun isPortOpen(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
            runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 1_500) } }.isSuccess
        }
    }
}

/** Xiongmai/XMEye recorders: lists recording files and plays them over DVR-IP. */
class XmeyeBackend(
    private val host: String,
    private val port: Int,
    /** 1-based, as shown in the recorder's menus and live URLs. */
    private val channel: Int,
    private val username: String,
    private val password: String,
    private val transport: DvripTransport = SocketTransport,
) : PlaybackBackend {
    override val type = RecorderType.Xmeye
    override val canSearch = true

    override suspend fun recordings(day: LocalDate): List<RecordingSpan> = withContext(Dispatchers.IO) {
        dvrip { client ->
            val begin = day.atStartOfDay()
            val end = day.atTime(LocalTime.of(23, 59, 59))
            val files = client.findFiles(channel - 1, begin, end, "h264")
                .ifEmpty { client.findFiles(channel - 1, begin, end, "h265") }
            files.map { RecordingSpan(it.begin, it.end, it.fileName) }
        }
    }

    override suspend fun open(at: LocalDateTime, spans: List<RecordingSpan>): PlaybackSource? {
        val span = spans.firstOrNull { at in it } ?: spans.filter { it.start.isAfter(at) }.minByOrNull { it.start } ?: return null
        val file = DvripFile(span.reference ?: return null, span.start, span.end, sizeKb = null)
        val start = if (at.isAfter(span.start)) at else span.start
        return PlaybackSource.Xmeye(DvripPlayback(host, port, username, password, file, start.withNano(0)))
    }

    override val canDownload = true

    override suspend fun download(
        spans: List<RecordingSpan>,
        from: LocalDateTime,
        to: LocalDateTime,
        title: String,
        store: RecordingStore,
        onProgress: (copiedSeconds: Long, totalSeconds: Long) -> Unit,
    ): Int {
        val files = spans.mapNotNull { span -> span.reference?.let { DvripFile(it, span.start, span.end, sizeKb = null) } }
        val downloader = DvripDownloader(host, port, username, password, store, transport)
        return coroutineScope {
            val work = async(Dispatchers.IO) { translating { downloader.download(files, from, to, title, onProgress) } }
            try {
                work.await()
            } catch (cancelled: CancellationException) {
                // The copy is blocked reading the network, so closing its connection is what stops it.
                downloader.cancel()
                throw cancelled
            }
        }
    }

    private fun <T> dvrip(block: (DvripClient) -> T): T = translating {
        DvripClient(host, port, transport).use { client ->
            client.login(username, password)
            block(client)
        }
    }

    private fun <T> translating(block: () -> T): T {
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: DvripException) {
            throw when (e.kind) {
                DvripException.Kind.BadLogin -> PlaybackException(
                    "The recorder rejected the username or password",
                    PlaybackException.Kind.BadLogin,
                    e,
                )
                DvripException.Kind.Network -> PlaybackException(
                    "Could not reach the recorder at $host:$port",
                    PlaybackException.Kind.Unreachable,
                    e,
                )
                DvripException.Kind.Protocol -> PlaybackException(e.message ?: "The recorder refused the request", PlaybackException.Kind.Failed, e)
            }
        }
    }
}

/**
 * Brands whose recorders replay footage over RTSP when given a start time in the URL. These cannot list
 * recordings here yet, so the user picks a time and the stream starts at the nearest footage.
 */
class RtspUrlBackend(
    override val type: RecorderType,
    private val host: String,
    private val port: Int,
    private val channel: Int,
    private val username: String,
    private val password: String,
) : PlaybackBackend {
    override val canSearch = false

    override suspend fun recordings(day: LocalDate): List<RecordingSpan> = emptyList()

    override suspend fun open(at: LocalDateTime, spans: List<RecordingSpan>): PlaybackSource =
        PlaybackSource.Rtsp(injectUrlCredentials(url(at), username, password), at.withNano(0))

    internal fun url(at: LocalDateTime): String {
        val hostPort = if (port == 554) host else "$host:$port"
        return when (type) {
            // Hikvision documents UTC with a Z suffix, but recorders commonly treat it as their local time.
            RecorderType.Hikvision -> "rtsp://$hostPort/Streaming/tracks/${channel}01?starttime=${at.format(HIKVISION_TIME)}"
            RecorderType.Dahua -> "rtsp://$hostPort/cam/playback?channel=$channel&subtype=0&starttime=${at.format(DAHUA_TIME)}"
            else -> error("$type does not use RTSP playback URLs")
        }
    }

    private companion object {
        val HIKVISION_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
        val DAHUA_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy_MM_dd_HH_mm_ss")
    }
}
