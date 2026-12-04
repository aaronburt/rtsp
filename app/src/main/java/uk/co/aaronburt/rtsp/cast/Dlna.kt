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
    override suspend fun play(stream: CastUrls, title: String) = withContext(Dispatchers.IO) {
        AppLog.i("Dlna", "Casting to '${device.name}' (${device.avTransportUrl}), stream ${stream.liveTs}")
        // Some renderers refuse a new URI while something else is playing.
        runCatching { action("Stop", "") }
        val metadata = Dlna.escape(Dlna.didl(stream.liveTs, title))
        action("SetAVTransportURI", "<CurrentURI>${Dlna.escape(stream.liveTs)}</CurrentURI><CurrentURIMetaData>$metadata</CurrentURIMetaData>")
        action("Play", "<Speed>1</Speed>")
    }

    override suspend fun stop() {
        withContext(Dispatchers.IO) { runCatching { action("Stop", "") } }
        AppLog.i("Dlna", "Stopped '${device.name}'")
    }

    private fun action(name: String, arguments: String) {
        val body = Dlna.soapEnvelope(name, arguments).toByteArray(Charsets.UTF_8)
        val connection = URL(device.avTransportUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = HTTP_TIMEOUT_MS
            connection.readTimeout = HTTP_TIMEOUT_MS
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
            AppLog.d("Dlna", "$name -> HTTP $code")
        } finally {
            connection.disconnect()
        }
    }
}
