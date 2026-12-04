package uk.co.aaronburt.rtsp.playback.xmeye

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject

/** Opens the TCP connection, so tests can talk to an in-memory recorder. */
fun interface DvripTransport {
    fun open(host: String, port: Int, timeoutMs: Int): Pair<InputStream, OutputStream>
}

val SocketTransport = DvripTransport { host, port, timeoutMs ->
    val socket = Socket()
    try {
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.soTimeout = timeoutMs
        socket.tcpNoDelay = true
    } catch (e: IOException) {
        runCatching { socket.close() }
        throw DvripException("Could not reach the recorder at $host:$port", kind = DvripException.Kind.Network, cause = e)
    }
    // Closing either stream closes the socket.
    socket.getInputStream() to socket.getOutputStream()
}

/**
 * A blocking DVR-IP client for one recorder. Not thread-safe except for [keepAlive], which may be sent from
 * another thread while a playback stream is being read.
 */
class DvripClient(
    private val host: String,
    private val port: Int = Dvrip.DEFAULT_PORT,
    private val transport: DvripTransport = SocketTransport,
    private val timeoutMs: Int = 8_000,
) : Closeable {
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private val writeLock = Any()
    private var sequence = 0

    @Volatile
    var session = 0
        private set

    /** Seconds between keep-alives the recorder asked for at login. */
    var aliveIntervalSeconds = 20
        private set

    fun connect() {
        if (input != null) return
        AppLog.i("Dvrip", "Connecting to $host:$port")
        val (rawIn, rawOut) = transport.open(host, port, timeoutMs)
        input = DataInputStream(rawIn.buffered(64 * 1024))
        output = rawOut
    }

    fun login(username: String, password: String) {
        connect()
        val reply = request(
            Dvrip.LOGIN,
            JSONObject()
                .put("EncryptType", "MD5")
                .put("LoginType", "DVRIP-Web")
                .put("PassWord", Dvrip.sofiaHash(password))
                .put("UserName", username),
        )
        val ret = reply.optInt("Ret", -1)
        AppLog.i("Dvrip", "Login at $host answered Ret $ret")
        if (ret in Dvrip.BAD_LOGIN_CODES) {
            throw DvripException("The recorder rejected the username or password", ret, DvripException.Kind.BadLogin)
        }
        if (ret !in Dvrip.OK_CODES) throw DvripException("The recorder refused the login (code $ret)", ret)
        session = reply.optString("SessionID").removePrefix("0x").toLongOrNull(16)?.toInt() ?: session
        aliveIntervalSeconds = reply.optInt("AliveInterval", 20).takeIf { it > 0 } ?: 20
    }

    /** Lists recording files on [channel] (0-based) between [begin] and [end], following the 64-item pages. */
    fun findFiles(channel: Int, begin: LocalDateTime, end: LocalDateTime, type: String = "h264"): List<DvripFile> {
        val found = LinkedHashMap<String, DvripFile>()
        var from = begin
        repeat(MAX_PAGES) {
            val reply = request(
                Dvrip.FILE_QUERY,
                JSONObject()
                    .put("Name", "OPFileQuery")
                    .put("SessionID", Dvrip.sessionId(session))
                    .put(
                        "OPFileQuery",
                        JSONObject()
                            .put("BeginTime", Dvrip.formatTime(from))
                            .put("EndTime", Dvrip.formatTime(end))
                            .put("Channel", channel)
                            .put("DriverTypeMask", "0x0000FFFF")
                            .put("Event", "*")
                            .put("StreamType", "0x00000000")
                            .put("Type", type),
                    ),
            )
            val page = parseFiles(reply)
            val before = found.size
            page.forEach { found.putIfAbsent(it.fileName, it) }
            // A full page means there may be more; ask again from the last file's start.
            if (page.size < PAGE_SIZE || found.size == before) return found.values.sortedBy { it.begin }
            from = page.maxOf { it.begin }
        }
        return found.values.sortedBy { it.begin }
    }

    /**
     * Starts playing [file] from [start] and returns the media bytes: Xiongmai frames (see [XmFrameReader]),
     * already stripped of DVR-IP headers. The stream ends when the recorder sends its end marker.
     */
    fun openPlayback(file: DvripFile, start: LocalDateTime, end: LocalDateTime = file.end): InputStream {
        val parameter = JSONObject()
            .put("PlayMode", "ByName")
            .put("FileName", file.fileName)
            .put("StreamType", 0)
            .put("Value", 0)
            .put("TransMode", "TCP")
        fun body(action: String) = JSONObject()
            .put("Name", "OPPlayBack")
            .put("SessionID", Dvrip.sessionId(session))
            .put(
                "OPPlayBack",
                JSONObject()
                    .put("Action", action)
                    .put("Parameter", parameter)
                    .put("StartTime", Dvrip.formatTime(start))
                    .put("EndTime", Dvrip.formatTime(end)),
            )
        val claim = request(Dvrip.PLAYBACK_CLAIM, body("Claim"))
        val ret = claim.optInt("Ret", -1)
        if (ret !in Dvrip.OK_CODES) throw DvripException("The recorder would not play this recording (code $ret)", ret)
        send(Dvrip.PLAYBACK, body("Start").toString())
        stopBody = body("Stop").toString()
        return PlaybackStream()
    }

    private var stopBody: String? = null

    fun keepAlive() {
        send(Dvrip.KEEP_ALIVE, JSONObject().put("Name", "KeepAlive").put("SessionID", Dvrip.sessionId(session)).toString())
    }

    override fun close() {
        stopBody?.let { runCatching { send(Dvrip.PLAYBACK, it) } }
        stopBody = null
        runCatching { input?.close() }
        runCatching { output?.close() }
        input = null
        output = null
    }

    private fun request(messageId: Int, body: JSONObject): JSONObject {
        send(messageId, body.toString())
        while (true) {
            val (header, payload) = readMessage()
            // Keep-alive replies can arrive at any time; skip anything that is not JSON.
            if (header.messageId == Dvrip.KEEP_ALIVE + 1 && messageId != Dvrip.KEEP_ALIVE) continue
            val text = Dvrip.jsonText(payload)
            if (!text.startsWith("{")) continue
            if (header.session != 0) session = header.session
            return runCatching { JSONObject(text) }.getOrElse {
                throw DvripException("The recorder sent an unreadable reply", cause = it)
            }
        }
    }

    private fun send(messageId: Int, json: String) {
        val out = output ?: throw DvripException("Not connected", kind = DvripException.Kind.Network)
        synchronized(writeLock) {
            try {
                out.write(Dvrip.command(session, sequence++, messageId, json))
                out.flush()
            } catch (e: IOException) {
                throw DvripException("Lost the connection to the recorder", kind = DvripException.Kind.Network, cause = e)
            }
        }
    }

    private fun readMessage(): Pair<Dvrip.Header, ByteArray> {
        val stream = input ?: throw DvripException("Not connected", kind = DvripException.Kind.Network)
        try {
            val headerBytes = ByteArray(Dvrip.HEADER_SIZE)
            stream.readFully(headerBytes)
            val header = Dvrip.parseHeader(headerBytes)
            val payload = ByteArray(header.length)
            stream.readFully(payload)
            return header to payload
        } catch (e: SocketTimeoutException) {
            throw DvripException("The recorder stopped answering", kind = DvripException.Kind.Network, cause = e)
        } catch (e: DvripException) {
            throw e
        } catch (e: IOException) {
            throw DvripException("Lost the connection to the recorder", kind = DvripException.Kind.Network, cause = e)
        }
    }

    /** Media payloads of a playback, concatenated. Command replies arriving in between are skipped. */
    private inner class PlaybackStream : InputStream() {
        private var chunk = ByteArray(0)
        private var offset = 0
        private var ended = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (offset >= chunk.size) {
                if (ended) return -1
                val (header, payload) = readMessage()
                when {
                    // Media is told apart from command replies by the message id in the header, never by what
                    // the payload starts with: a media chunk is cut at an arbitrary byte, and one that begins
                    // with '{' (0x7B) is still media. An empty media message ends the playback; one arrives
                    // at once when the requested start is past the end of the file.
                    header.messageId in Dvrip.PLAYBACK_MEDIA_IDS -> {
                        if (payload.isEmpty()) {
                            ended = true
                        } else {
                            chunk = payload
                            offset = 0
                        }
                    }
                    else -> checkReply(payload)
                }
            }
            val count = minOf(len, chunk.size - offset)
            System.arraycopy(chunk, offset, buffer, off, count)
            offset += count
            return count
        }

        private fun checkReply(payload: ByteArray) {
            val text = Dvrip.jsonText(payload)
            if (!text.startsWith("{")) return
            val ret = runCatching { JSONObject(text).optInt("Ret", Dvrip.RET_OK) }.getOrDefault(Dvrip.RET_OK)
            if (ret !in Dvrip.OK_CODES) throw DvripException("The recorder stopped the playback (code $ret)", ret)
        }

        override fun close() = this@DvripClient.close()
    }

    companion object {
        private const val PAGE_SIZE = 64
        private const val MAX_PAGES = 32

        internal fun parseFiles(reply: JSONObject): List<DvripFile> {
            // Ret 100 with a list, or a "no files" code such as 119 without one.
            val items: JSONArray = reply.optJSONArray("OPFileQuery") ?: return emptyList()
            return (0 until items.length()).mapNotNull { index ->
                val item = items.optJSONObject(index) ?: return@mapNotNull null
                val name = item.optString("FileName").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val begin = Dvrip.parseTime(item.optString("BeginTime")) ?: return@mapNotNull null
                val end = Dvrip.parseTime(item.optString("EndTime")) ?: return@mapNotNull null
                DvripFile(
                    fileName = name,
                    begin = begin,
                    end = if (end.isBefore(begin)) begin else end,
                    sizeKb = item.optString("FileLength").removePrefix("0x").toLongOrNull(16),
                )
            }
        }
    }
}
