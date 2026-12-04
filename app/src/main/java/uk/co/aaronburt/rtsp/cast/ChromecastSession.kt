package uk.co.aaronburt.rtsp.cast

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import android.annotation.SuppressLint
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val CONNECTION_NS = "urn:x-cast:com.google.cast.tp.connection"
private const val HEARTBEAT_NS = "urn:x-cast:com.google.cast.tp.heartbeat"
private const val RECEIVER_NS = "urn:x-cast:com.google.cast.receiver"
private const val MEDIA_NS = "urn:x-cast:com.google.cast.media"
private const val PLATFORM_ID = "receiver-0"
private const val SENDER_ID = "sender-rtsp"

/** Google's Default Media Receiver: a receiver app on every Cast device that plays HLS, DASH and MP4. */
private const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"
private const val CONNECT_TIMEOUT_MS = 5_000
private const val REPLY_TIMEOUT_MS = 20_000L
private const val HEARTBEAT_SECONDS = 5L

/**
 * Casts to a Chromecast or Google TV by speaking the Cast v2 protocol directly, without Google Play
 * services, so it works in every build of the app. It starts the Default Media Receiver on the device
 * and loads the phone's HLS stream into it.
 *
 * [onEnded] is called once if the device stops playing by itself, such as when someone casts something
 * else to it or it loses the stream; its argument says why when there is something to tell.
 */
class ChromecastSession(
    private val device: CastDevice.Chromecast,
    private val onEnded: (reason: String?) -> Unit,
) : CastTargetSession {
    private val requestIds = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private var socket: SSLSocket? = null
    private var output: OutputStream? = null
    private var heartbeat: ScheduledExecutorService? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var transportId: String? = null
    @Volatile private var stopping = false
    @Volatile private var ended = false

    override suspend fun play(stream: CastUrls, title: String) {
        AppLog.i("Chromecast", "Connecting to '${device.name}' at ${device.host}:${device.port}")
        withContext(Dispatchers.IO) { connect() }
        val launch = request(PLATFORM_ID, RECEIVER_NS, JSONObject().put("type", "LAUNCH").put("appId", DEFAULT_MEDIA_RECEIVER))
        AppLog.i("Chromecast", "LAUNCH answered ${launch.optString("type")}")
        if (launch.optString("type") == "LAUNCH_ERROR") throw IOException("The device would not start its media player")
        val app = launch.optJSONObject("status")?.optJSONArray("applications")?.let { apps ->
            (0 until apps.length()).map { apps.getJSONObject(it) }.firstOrNull { it.optString("appId") == DEFAULT_MEDIA_RECEIVER }
        } ?: throw IOException("The device did not start its media player")
        sessionId = app.optString("sessionId")
        val transport = app.optString("transportId").ifEmpty { throw IOException("The device did not start its media player") }
        transportId = transport
        send(transport, CONNECTION_NS, JSONObject().put("type", "CONNECT"))
        val media = JSONObject()
            .put("contentId", stream.hls)
            .put("contentUrl", stream.hls)
            .put("contentType", HLS_MIME_TYPE)
            .put("streamType", "LIVE")
            .put("hlsSegmentFormat", "ts")
            .put("hlsVideoSegmentFormat", "mpeg2_ts")
            .put("metadata", JSONObject().put("metadataType", 0).put("title", title))
        val load = request(transport, MEDIA_NS, JSONObject().put("type", "LOAD").put("media", media).put("autoplay", true))
        AppLog.i("Chromecast", "LOAD answered ${load.optString("type")}")
        when (load.optString("type")) {
            "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> {
                AppLog.w("Chromecast", "LOAD refused: ${load.toString().take(400)}")
                throw IOException("The device could not play the stream")
            }
        }
    }

    override suspend fun stop() {
        stopping = true
        withContext(Dispatchers.IO) {
            runCatching {
                sessionId?.takeIf { it.isNotEmpty() }?.let { id ->
                    send(PLATFORM_ID, RECEIVER_NS, JSONObject().put("type", "STOP").put("sessionId", id).put("requestId", requestIds.getAndIncrement()))
                }
                transportId?.let { send(it, CONNECTION_NS, JSONObject().put("type", "CLOSE")) }
                send(PLATFORM_ID, CONNECTION_NS, JSONObject().put("type", "CLOSE"))
            }
            disconnect()
        }
    }

    private fun connect() {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(AcceptAnyCertificate), null)
        val created = context.socketFactory.createSocket() as SSLSocket
        created.connect(InetSocketAddress(device.host, device.port), CONNECT_TIMEOUT_MS)
        created.startHandshake()
        socket = created
        output = created.outputStream
        send(PLATFORM_ID, CONNECTION_NS, JSONObject().put("type", "CONNECT"))
        val input = DataInputStream(created.inputStream.buffered())
        Thread({ readLoop(input) }, "chromecast-reader").apply { isDaemon = true }.start()
        heartbeat = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "chromecast-heartbeat").apply { isDaemon = true }
        }.apply {
            scheduleWithFixedDelay({
                runCatching { send(PLATFORM_ID, HEARTBEAT_NS, JSONObject().put("type", "PING")) }
            }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS)
        }
    }

    private fun readLoop(input: DataInputStream) {
        try {
            while (true) handle(CastMessage.read(input))
        } catch (e: IOException) {
            AppLog.w("Chromecast", "Connection to '${device.name}' dropped", e)
            pending.values.forEach { it.completeExceptionally(e) }
            end(if (stopping) null else "Lost connection to ${device.name}")
        }
    }

    private fun handle(message: CastMessage) {
        val json = runCatching { JSONObject(message.payload) }.getOrNull() ?: return
        val type = json.optString("type")
        if (message.namespace == HEARTBEAT_NS && type == "PING") {
            runCatching { send(message.sourceId, HEARTBEAT_NS, JSONObject().put("type", "PONG")) }
            return
        }
        if (message.namespace == CONNECTION_NS && type == "CLOSE") {
            end(if (stopping) null else "${device.name} stopped casting")
            return
        }
        val requestId = json.optInt("requestId", 0)
        if (requestId != 0) pending.remove(requestId)?.let { it.complete(json); return }
        // Unrequested updates: watch for the device dropping the stream.
        val session = sessionId ?: return
        when {
            type == "RECEIVER_STATUS" -> {
                val apps = json.optJSONObject("status")?.optJSONArray("applications")
                val stillOurs = apps != null && (0 until apps.length()).any { apps.getJSONObject(it).optString("sessionId") == session }
                if (!stillOurs) end(null)
            }
            type == "MEDIA_STATUS" -> {
                val statuses = json.optJSONArray("status") ?: return
                for (i in 0 until statuses.length()) {
                    val status = statuses.getJSONObject(i)
                    AppLog.d("Chromecast", "MEDIA_STATUS ${status.optString("playerState")} idle=${status.optString("idleReason")}")
                    if (status.optString("playerState") == "IDLE" && status.optString("idleReason") == "ERROR") {
                        end("${device.name} could not keep playing the stream")
                    }
                }
            }
        }
    }

    private suspend fun request(destination: String, namespace: String, payload: JSONObject): JSONObject {
        val id = requestIds.getAndIncrement()
        val reply = CompletableDeferred<JSONObject>()
        pending[id] = reply
        withContext(Dispatchers.IO) { send(destination, namespace, payload.put("requestId", id)) }
        return try {
            withTimeout(REPLY_TIMEOUT_MS) { reply.await() }
        } finally {
            pending.remove(id)
        }
    }

    private fun send(destination: String, namespace: String, payload: JSONObject) {
        val out = output ?: throw IOException("Not connected")
        synchronized(out) { CastMessage.write(out, CastMessage(SENDER_ID, destination, namespace, payload.toString())) }
    }

    private fun end(reason: String?) {
        if (ended) return
        ended = true
        AppLog.i("Chromecast", "Session with '${device.name}' ended: ${reason ?: "no problem"} (stopping=$stopping)")
        disconnect()
        if (!stopping) onEnded(reason)
    }

    private fun disconnect() {
        heartbeat?.shutdownNow()
        heartbeat = null
        runCatching { socket?.close() }
    }

    /**
     * Cast devices present certificates signed by Google's device CA, which is not a public root, so
     * normal validation would always fail. The connection only carries the local stream address and
     * playback commands, and stays on the local network.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AcceptAnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
