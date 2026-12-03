package uk.co.aaronburt.rtsp.playback.xmeye

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Where and what to play over DVR-IP. Kept out of the URI so the password is never logged with it. */
data class DvripPlayback(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val file: DvripFile,
    val start: LocalDateTime,
) {
    /** A URI that names the playback for Media3; the data source reads everything else from this object. */
    val uri: String
        get() = "xmeye://$host:$port/playback?file=${Uri.encode(file.fileName)}&start=${Uri.encode(Dvrip.formatTime(start))}"

    override fun toString(): String = "DvripPlayback($host:$port, ${file.fileName}, from $start)"
}

/**
 * Streams one recording from a Xiongmai/XMEye recorder for Media3: logs in, starts the playback and returns
 * the media bytes for [XmFrameExtractor]. Sends keep-alives while open so long recordings are not cut off.
 */
@OptIn(UnstableApi::class)
class DvripDataSource(
    private val playback: DvripPlayback,
    private val transport: DvripTransport = SocketTransport,
) : BaseDataSource(true) {
    private var client: DvripClient? = null
    private var stream: InputStream? = null
    private var keepAlive: ScheduledExecutorService? = null
    private var uri: Uri? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val created = DvripClient(playback.host, playback.port, transport)
        client = created
        created.login(playback.username, playback.password)
        val media = created.openPlayback(playback.file, playback.start)
        stream = media
        keepAlive = Executors.newSingleThreadScheduledExecutor { Thread(it, "dvrip-keepalive").apply { isDaemon = true } }
            .also { executor ->
                val interval = created.aliveIntervalSeconds.toLong()
                executor.scheduleWithFixedDelay({ runCatching { created.keepAlive() } }, interval, interval, TimeUnit.SECONDS)
            }
        // A retry after an error resumes at a byte position; the recorder can only start over, so skip ahead.
        var skip = dataSpec.position
        val scratch = ByteArray(16 * 1024)
        while (skip > 0) {
            val read = media.read(scratch, 0, minOf(scratch.size.toLong(), skip).toInt())
            if (read < 0) break
            skip -= read
        }
        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val media = stream ?: throw IOException("Playback is not open")
        val read = media.read(buffer, offset, length)
        if (read < 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        keepAlive?.shutdownNow()
        keepAlive = null
        runCatching { stream?.close() }
        runCatching { client?.close() }
        stream = null
        client = null
        uri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(private val playback: DvripPlayback) : DataSource.Factory {
        override fun createDataSource(): DataSource = DvripDataSource(playback)
    }
}
