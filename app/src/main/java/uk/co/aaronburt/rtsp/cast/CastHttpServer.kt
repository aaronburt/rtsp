package uk.co.aaronburt.rtsp.cast

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private const val READ_TIMEOUT_MS = 10_000
private const val LIVE_IDLE_TIMEOUT_MS = 20_000L
private const val MAX_REQUEST_LINE = 8_192

const val HLS_MIME_TYPE = "application/x-mpegurl"
const val TS_MIME_TYPE = "video/mp2t"

/**
 * DLNA flags for a live stream: streaming transfer, no seeking or byte ranges. LG and most other renderers
 * want these on both the DIDL metadata and the HTTP response.
 */
const val DLNA_TS_FEATURES = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

/**
 * Serves a [CastStream] to TVs on the local network. Paths carry a random token, so another device on
 * the network cannot guess the address of a camera that is being cast.
 *
 * - `/<token>/live.m3u8` and `/<token>/segN.ts`: HLS, for Chromecast.
 * - `/<token>/live.ts`: one endless MPEG-TS stream, for DLNA renderers such as LG webOS TVs.
 */
class CastHttpServer(private val stream: CastStream) : AutoCloseable {
    private val token: String = ByteArray(12).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }
    private val server = ServerSocket()
    private val workers: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "cast-http").apply { isDaemon = true }
    }
    @Volatile private var closed = false

    val port: Int get() = server.localPort

    fun start(): CastHttpServer {
        server.reuseAddress = true
        server.bind(InetSocketAddress(0))
        AppLog.i("CastHttp", "Listening on port ${server.localPort}")
        workers.execute(::acceptLoop)
        return this
    }

    fun hlsUrl(host: String): String = "http://$host:$port/$token/live.m3u8"

    fun liveTsUrl(host: String): String = "http://$host:$port/$token/live.ts"

    private fun acceptLoop() {
        while (!closed) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                if (closed) return else continue
            }
            workers.execute { socket.use(::handle) }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            var userAgent = ""
            var range = ""
            while (true) {
                val header = readLine(input) ?: return
                if (header.isEmpty()) break
                when {
                    header.startsWith("User-Agent:", ignoreCase = true) -> userAgent = header.substringAfter(':').trim()
                    header.startsWith("Range:", ignoreCase = true) -> range = header.substringAfter(':').trim()
                }
            }
            AppLog.i("CastHttp", "${socket.inetAddress?.hostAddress} $requestLine ua='$userAgent'" + if (range.isNotEmpty()) " range='$range'" else "")
            val parts = requestLine.split(' ')
            if (parts.size < 2) return respond(output, 400, "text/plain", "Bad request".toByteArray(), head = false)
            val method = parts[0]
            val head = method == "HEAD"
            if (method == "OPTIONS") return respond(output, 204, null, ByteArray(0), head = false)
            if (method != "GET" && !head) return respond(output, 405, "text/plain", "Method not allowed".toByteArray(), head = false)
            val path = parts[1].substringBefore('?')
            val prefix = "/$token/"
            if (!path.startsWith(prefix)) return respond(output, 404, "text/plain", "Not found".toByteArray(), head)
            when (val name = path.removePrefix(prefix)) {
                "live.m3u8" -> {
                    val playlist = if (head) "" else stream.playlist()
                    if (playlist == null) {
                        respond(output, 503, "text/plain", "Stream not ready".toByteArray(), head)
                    } else {
                        respond(output, 200, HLS_MIME_TYPE, playlist.toByteArray(), head, cache = false)
                    }
                }
                "live.ts" -> serveLive(output, head)
                else -> {
                    val sequence = name.removePrefix("seg").removeSuffix(".ts").toLongOrNull()
                    val segment = if (name.startsWith("seg") && name.endsWith(".ts")) sequence?.let(stream::segment) else null
                    if (segment == null) {
                        respond(output, 404, "text/plain", "Not found".toByteArray(), head)
                    } else {
                        respond(output, 200, TS_MIME_TYPE, segment.bytes, head, cache = true)
                    }
                }
            }
        } catch (e: SocketException) {
            // The TV hung up.
            AppLog.i("CastHttp", "${socket.inetAddress?.hostAddress} hung up: ${e.message}")
        } catch (e: IOException) {
            AppLog.w("CastHttp", "${socket.inetAddress?.hostAddress} connection error", e)
        }
    }

    private fun serveLive(output: OutputStream, head: Boolean) {
        val headers = StringBuilder()
            .append("HTTP/1.1 200 OK\r\n")
            .append("Content-Type: ").append(TS_MIME_TYPE).append("\r\n")
            .append("Cache-Control: no-cache\r\n")
            .append("Access-Control-Allow-Origin: *\r\n")
            .append("transferMode.dlna.org: Streaming\r\n")
            .append("contentFeatures.dlna.org: ").append(DLNA_TS_FEATURES).append("\r\n")
            .append("Connection: close\r\n\r\n")
        output.write(headers.toString().toByteArray(Charsets.US_ASCII))
        output.flush()
        if (head) return
        var sent = 0L
        var why = "server closed"
        try {
            stream.openLive().use { reader ->
                var idleMs = 0L
                while (!closed) {
                    val chunk = reader.next(1_000)
                    when {
                        chunk == null -> {
                            idleMs += 1_000
                            if (idleMs >= LIVE_IDLE_TIMEOUT_MS) {
                                why = "no video for ${LIVE_IDLE_TIMEOUT_MS / 1000}s"
                                return
                            }
                        }
                        chunk.isEmpty() -> {
                            why = "stream ended"
                            return
                        }
                        else -> {
                            if (sent == 0L) AppLog.i("CastHttp", "live.ts: first ${chunk.size} bytes sent")
                            idleMs = 0
                            output.write(chunk)
                            output.flush()
                            sent += chunk.size
                        }
                    }
                }
            }
        } catch (e: IOException) {
            why = "client closed: ${e.message}"
            throw e
        } finally {
            AppLog.i("CastHttp", "live.ts finished after $sent bytes ($why)")
        }
    }

    private fun respond(output: OutputStream, status: Int, type: String?, body: ByteArray, head: Boolean, cache: Boolean = false) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Service Unavailable"
        }
        val headers = StringBuilder()
            .append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            .append("Content-Length: ").append(body.size).append("\r\n")
            // The Chromecast receiver is a web page on another origin, so HLS needs CORS headers.
            .append("Access-Control-Allow-Origin: *\r\n")
            .append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
            .append("Access-Control-Allow-Headers: *\r\n")
            .append("Cache-Control: ").append(if (cache) "max-age=60" else "no-cache").append("\r\n")
            .append("Connection: close\r\n")
        if (type != null) headers.append("Content-Type: ").append(type).append("\r\n")
        headers.append("\r\n")
        if (status != 200) AppLog.w("CastHttp", "Answered $status ${String(body).take(40)}")
        output.write(headers.toString().toByteArray(Charsets.US_ASCII))
        if (!head) output.write(body)
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte == -1) return if (line.isEmpty()) null else line.toString()
            if (byte == '\n'.code) return line.toString().trimEnd('\r')
            if (line.length >= MAX_REQUEST_LINE) throw IOException("Request line too long")
            line.append(byte.toChar())
        }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        stream.close()
        workers.shutdownNow()
    }
}
