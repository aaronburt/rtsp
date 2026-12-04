package uk.co.aaronburt.rtsp.discovery.onvif

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** One camera's answer to a WS-Discovery probe. */
data class OnvifProbeMatch(
    /** The device's stable endpoint reference, usually `urn:uuid:…`. */
    val endpoint: String,
    /** Device service URLs, for example `http://192.168.1.20/onvif/device_service`. */
    val xAddrs: List<String>,
    val scopes: List<String>,
) {
    val name: String? get() = scope("name")
    val hardware: String? get() = scope("hardware")
    val manufacturer: String? get() = scope("mfr") ?: scope("manufacturer")

    /** The device service URL to use, preferring the one on [sourceHost], the address the reply came from. */
    fun deviceUrl(sourceHost: String? = null): String? {
        val parsed = xAddrs.mapNotNull { url -> runCatching { URI(url) }.getOrNull()?.takeIf { it.host != null } }
        val chosen = parsed.firstOrNull { it.host == sourceHost }
            ?: parsed.firstOrNull { it.host.all { c -> c.isDigit() || c == '.' } }
            ?: parsed.firstOrNull()
        return chosen?.toString()
    }

    private fun scope(key: String): String? = scopes.firstNotNullOfOrNull { scope ->
        val prefix = "onvif://www.onvif.org/$key/"
        if (scope.startsWith(prefix, ignoreCase = true)) {
            val raw = scope.substring(prefix.length)
            runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }
}

object WsDiscovery {
    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val PORT = 3702

    /** A Probe for ONVIF video transmitters (cameras and encoders). */
    fun probeMessage(messageId: String): String = """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
<s:Header>
<a:MessageID>${OnvifXml.escape(messageId)}</a:MessageID>
<a:To s:mustUnderstand="true">urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To>
<a:Action s:mustUnderstand="true">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>
</s:Header>
<s:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></s:Body>
</s:Envelope>"""

    /** Reads the ProbeMatch entries from a reply. Anything that is not a well-formed reply gives an empty list. */
    fun parseProbeMatches(xml: String): List<OnvifProbeMatch> {
        val root = runCatching { OnvifXml.parse(xml) }.getOrNull() ?: return emptyList()
        return root.descendants("ProbeMatch").mapNotNull { match ->
            val xAddrs = match.child("XAddrs")?.text.orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (xAddrs.isEmpty()) return@mapNotNull null
            OnvifProbeMatch(
                endpoint = match.child("EndpointReference")?.child("Address")?.text.orEmpty(),
                xAddrs = xAddrs,
                scopes = match.child("Scopes")?.text.orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() },
            )
        }
    }
}

/** A reply together with the address it came from. */
data class WsDiscoveryReply(val sourceHost: String, val match: OnvifProbeMatch)

/**
 * Sends a WS-Discovery Probe to the ONVIF multicast group and emits each camera that answers within
 * [timeoutMs]. Cameras reply by unicast to the sending socket. The probe is sent twice because UDP on
 * Wi-Fi drops packets, and replies are de-duplicated by endpoint.
 */
class WsDiscoveryClient(
    private val timeoutMs: Long = 3_000,
    private val multicastAddress: String = WsDiscovery.MULTICAST_ADDRESS,
    private val port: Int = WsDiscovery.PORT,
) {
    fun probe(): Flow<WsDiscoveryReply> = flow {
        DatagramSocket().use { socket ->
            socket.soTimeout = 250
            AppLog.i("Discovery", "Sending ONVIF WS-Discovery probe")
            val message = WsDiscovery.probeMessage("uuid:${UUID.randomUUID()}").toByteArray(Charsets.UTF_8)
            val target = InetSocketAddress(InetAddress.getByName(multicastAddress), port)
            socket.send(DatagramPacket(message, message.size, target))
            delay(100)
            socket.send(DatagramPacket(message, message.size, target))

            val seen = mutableSetOf<String>()
            val buffer = ByteArray(65_535)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                currentCoroutineContext().ensureActive()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val source = packet.address?.hostAddress.orEmpty()
                for (match in WsDiscovery.parseProbeMatches(text)) {
                    val key = match.endpoint.ifEmpty { match.xAddrs.first() }
                    if (seen.add(key)) {
                        AppLog.i("Discovery", "ONVIF reply from $source: ${match.xAddrs.firstOrNull().orEmpty()} name=${match.name.orEmpty()}")
                        emit(WsDiscoveryReply(source, match))
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)
}
