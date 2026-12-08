package uk.co.aaronburt.rtsp.cast

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifXml
import uk.co.aaronburt.rtsp.discovery.onvif.child
import uk.co.aaronburt.rtsp.discovery.onvif.descendant
import uk.co.aaronburt.rtsp.discovery.onvif.descendants
import uk.co.aaronburt.rtsp.discovery.onvif.text

private const val SSDP_ADDRESS = "239.255.255.250"
private const val SSDP_PORT = 1900
private const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
private const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
private const val HTTP_TIMEOUT_MS = 5_000

/**
 * LG webOS answers SetAVTransportURI and Play only once its player has opened the stream and buffered,
 * which takes several seconds (longer for a re-encoded multiview grid), so those two get far more time.
 */
private const val LOAD_TIMEOUT_MS = 30_000

/** After a Play reply times out, how long to watch the TV's transport state before giving up. */
private const val PLAY_CONFIRM_ATTEMPTS = 10
private const val PLAY_CONFIRM_INTERVAL_MS = 1_000L

object Dlna {
    fun searchMessage(): String = "M-SEARCH * HTTP/1.1\r\n" +
        "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
        "MAN: \"ssdp:discover\"\r\n" +
        "MX: 2\r\n" +
        "ST: $MEDIA_RENDERER\r\n" +
        "USER-AGENT: Android/1 UPnP/1.1 RTSP/1\r\n\r\n"

    /** The LOCATION of a renderer's description from an SSDP reply, or null for anything else. */
    fun parseSearchReply(text: String): String? {
        val lines = text.split("\r\n", "\n")
        if (lines.firstOrNull()?.startsWith("HTTP/1.1 200", ignoreCase = true) != true) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':').takeIf { it > 0 } ?: return@mapNotNull null
            line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
        }.toMap()
        return headers["location"]?.takeIf { it.startsWith("http") }
    }

    /** Reads a renderer's name and AVTransport control URL from its device description. */
    fun parseDescription(xml: String, location: String): CastDevice.Dlna? {
        val root = runCatching { OnvifXml.parse(xml) }.getOrNull() ?: return null
        val device = root.descendant("device") ?: return null
        val name = device.child("friendlyName")?.text?.trim().orEmpty().ifEmpty { URI(location).host ?: return null }
        val udn = device.child("UDN")?.text?.trim().orEmpty().ifEmpty { location }
        val service = root.descendants("service").firstOrNull {
            it.child("serviceType")?.text?.trim()?.startsWith("urn:schemas-upnp-org:service:AVTransport:") == true
        } ?: return null
        val control = service.child("controlURL")?.text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val base = root.child("URLBase")?.text?.trim()?.takeIf { it.isNotEmpty() } ?: location
        val url = runCatching { URL(URL(base), control).toString() }.getOrNull() ?: return null
        return CastDevice.Dlna(id = "dlna:$udn", name = name, avTransportUrl = url)
    }

    fun escape(value: String): String = OnvifXml.escape(value)

    /** DIDL-Lite metadata for a live MPEG-TS video. Many renderers refuse a URI without it. */
    fun didl(url: String, title: String): String =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${escape(title)}</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$TS_MIME_TYPE:$DLNA_TS_FEATURES\">${escape(url)}</res>" +
            "</item></DIDL-Lite>"

    /** The CurrentTransportState from a GetTransportInfo reply, such as PLAYING, or null if there is none. */
    fun parseTransportState(xml: String): String? =
        Regex("<(?:[A-Za-z0-9_]+:)?CurrentTransportState>\\s*([^<\\s]+)\\s*</").find(xml)?.groupValues?.get(1)

    /** Whether a transport state means the TV is playing or on its way to it. */
    fun isStartingOrPlaying(state: String): Boolean =
        state == "PLAYING" || state == "TRANSITIONING" || state == "PAUSED_PLAYBACK"

    fun soapEnvelope(action: String, arguments: String): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"$AV_TRANSPORT\"><InstanceID>0</InstanceID>$arguments</u:$action></s:Body>" +
            "</s:Envelope>"
}

/**
 * Finds DLNA media renderers with an SSDP search. Each renderer that answers within [timeoutMs] is
 * emitted once its description has been read.
 */
class DlnaDiscovery(private val timeoutMs: Long = 4_000) {
    fun search(): Flow<CastDevice.Dlna> = flow {
        DatagramSocket().use { socket ->
            socket.soTimeout = 250
            val message = Dlna.searchMessage().toByteArray(Charsets.US_ASCII)
            val target = InetSocketAddress(InetAddress.getByName(SSDP_ADDRESS), SSDP_PORT)
            // UDP on Wi-Fi drops packets, so ask more than once.
            repeat(3) {
                socket.send(DatagramPacket(message, message.size, target))
                delay(150)
            }
            AppLog.i("Dlna", "Searching for DLNA renderers")
            val seen = mutableSetOf<String>()
            val buffer = ByteArray(8_192)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                currentCoroutineContext().ensureActive()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val location = Dlna.parseSearchReply(String(packet.data, packet.offset, packet.length, Charsets.UTF_8))
                if (location == null || !seen.add(location)) continue
                val device = runCatching { Dlna.parseDescription(httpGet(location), location) }
                    .onFailure { AppLog.w("Dlna", "Could not read the description at $location", it) }
                    .getOrNull()
                if (device == null) {
                    AppLog.d("Dlna", "$location is not a usable media renderer")
                    continue
                }
                if (seen.add(device.id)) {
                    AppLog.i("Dlna", "Found renderer '${device.name}' control=${device.avTransportUrl}")
                    emit(device)
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun httpGet(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
            if (connection.responseCode !in 200..299) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}

/** Plays the live MPEG-TS stream on a DLNA renderer through its AVTransport service. */
class DlnaSession(private val device: CastDevice.Dlna) : CastTargetSession {
    override suspend fun play(stream: CastUrls, title: String): Unit = withContext(Dispatchers.IO) {
        AppLog.i("Dlna", "Casting to '${device.name}' (${device.avTransportUrl}), stream ${stream.liveTs}")
        // Some renderers refuse a new URI while something else is playing.
        runCatching { action("Stop", "") }
        val metadata = Dlna.escape(Dlna.didl(stream.liveTs, title))
        action(
            "SetAVTransportURI",
            "<CurrentURI>${Dlna.escape(stream.liveTs)}</CurrentURI><CurrentURIMetaData>$metadata</CurrentURIMetaData>",
            LOAD_TIMEOUT_MS,
        )
        try {
            action("Play", "<Speed>1</Speed>", LOAD_TIMEOUT_MS)
        } catch (e: SocketTimeoutException) {
            // The TV took the command but has not answered yet. Ask it what it is doing rather than giving up.
            AppLog.w("Dlna", "Play got no reply from '${device.name}' within ${LOAD_TIMEOUT_MS / 1000}s; checking its state", e)
            confirmPlaying()
        }
    }

    /** Waits for the TV to report that it is playing. Throws if it settles on anything else. */
    private suspend fun confirmPlaying() {
        var last: String? = null
        repeat(PLAY_CONFIRM_ATTEMPTS) {
            val state = runCatching { Dlna.parseTransportState(action("GetTransportInfo", "")) }
                .onFailure { AppLog.w("Dlna", "GetTransportInfo failed", it) }
                .getOrNull()
            AppLog.i("Dlna", "'${device.name}' transport state: ${state ?: "unknown"}")
            if (state != null && Dlna.isStartingOrPlaying(state)) return
            if (state != null) last = state
            delay(PLAY_CONFIRM_INTERVAL_MS)
        }
        // A TV that will not say what it is doing may still be playing, and the stream ends by itself if it stops reading.
        val settled = last ?: return
        throw IOException("The TV did not start playing (it reports $settled)")
    }

    override suspend fun stop() {
        withContext(Dispatchers.IO) { runCatching { action("Stop", "") } }
        AppLog.i("Dlna", "Stopped '${device.name}'")
    }

    /** Sends one AVTransport action and returns the reply body. */
    private fun action(name: String, arguments: String, readTimeoutMs: Int = HTTP_TIMEOUT_MS): String {
        val body = Dlna.soapEnvelope(name, arguments).toByteArray(Charsets.UTF_8)
        val connection = URL(device.avTransportUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            connection.setRequestProperty("SOAPAction", "\"$AV_TRANSPORT#$name\"")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val upnpError = Regex("<errorDescription>([^<]*)</errorDescription>").find(detail)?.groupValues?.get(1)
                AppLog.w("Dlna", "$name -> HTTP $code, UPnP error '${upnpError.orEmpty()}', body: ${detail.take(500)}")
                throw IOException("The TV refused $name (${upnpError ?: "HTTP $code"})")
            }
            val reply = connection.inputStream.bufferedReader().use { it.readText() }
            AppLog.d("Dlna", "$name -> HTTP $code")
            return reply
        } finally {
            connection.disconnect()
        }
    }
}
