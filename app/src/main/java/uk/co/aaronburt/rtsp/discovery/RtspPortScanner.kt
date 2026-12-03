package uk.co.aaronburt.rtsp.discovery

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A host that answered an RTSP OPTIONS request. [server] is its Server header, which can name the brand. */
data class RtspEndpoint(val host: String, val port: Int, val server: String?)

data class RtspOptionsResponse(val statusCode: Int, val headers: Map<String, String>) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

object RtspOptions {
    fun request(host: String, port: Int): String =
        "OPTIONS rtsp://$host:$port/ RTSP/1.0\r\nCSeq: 1\r\nUser-Agent: RTSP Android discovery\r\n\r\n"

    /** Parses the status line and headers, or returns null when the text is not an RTSP response. */
    fun parse(text: String): RtspOptionsResponse? {
        val lines = text.split("\r\n", "\n")
        val status = lines.firstOrNull()?.trim() ?: return null
        val match = Regex("""^RTSP/\d\.\d\s+(\d{3})""").find(status) ?: return null
        val headers = lines.drop(1)
            .takeWhile { it.isNotBlank() }
            .mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim() to line.substring(it + 1).trim() } }
            .toMap()
        return RtspOptionsResponse(match.groupValues[1].toInt(), headers)
    }
}

/** The local network's IPv4 address and prefix length, such as 192.168.1.42/24. */
data class LocalAddress(val address: String, val prefixLength: Int)

object Subnet {
    /**
     * The addresses to scan around [local]: its whole subnet when that is /24 or smaller, otherwise the
     * /24 that contains it, so a /16 home network is not scanned 65,000 addresses at a time.
     * The device's own address, the network address and the broadcast address are left out.
     */
    fun hostsAround(local: LocalAddress): List<String> {
        val ip = toInt(local.address) ?: return emptyList()
        val prefix = if (local.prefixLength in 24..30) local.prefixLength else 24
        val mask = (-1 shl (32 - prefix))
        val network = ip and mask
        val broadcast = network or mask.inv()
        return ((network + 1) until broadcast).filter { it != ip }.map(::fromInt)
    }

    fun toInt(address: String): Int? {
        val parts = address.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull()?.takeIf { value -> value in 0..255 } ?: return null }
        return octets.fold(0) { acc, octet -> (acc shl 8) or octet }
    }

    fun fromInt(value: Int): String =
        listOf(24, 16, 8, 0).joinToString(".") { ((value ushr it) and 0xff).toString() }
}

/**
 * Finds RTSP servers by connecting to [ports] on each host with a short timeout, a few hosts at a time,
 * then confirming with an RTSP OPTIONS request so other services on port 554 are not listed.
 */
class RtspPortScanner(
    private val ports: List<Int> = DEFAULT_PORTS,
    private val connectTimeoutMs: Int = 400,
    private val readTimeoutMs: Int = 1_500,
    private val concurrency: Int = 32,
) {
    fun scan(hosts: List<String>): Flow<RtspEndpoint> = channelFlow {
        val permits = Semaphore(concurrency)
        for (host in hosts) {
            for (port in ports) {
                launch {
                    permits.withPermit {
                        runInterruptible { probe(host, port) }?.let { send(it) }
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Returns the endpoint if [host]:[port] answers an RTSP OPTIONS request, or null. Blocks. */
    fun probe(host: String, port: Int): RtspEndpoint? = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            socket.getOutputStream().apply {
                write(RtspOptions.request(host, port).toByteArray(Charsets.US_ASCII))
                flush()
            }
            val response = readHead(socket)
            RtspOptions.parse(response)?.let { RtspEndpoint(host, port, it.header("Server")) }
        }
    } catch (_: IOException) {
        null
    }

    private fun readHead(socket: Socket): String {
        val input = socket.getInputStream()
        val buffer = ByteArray(2_048)
        val text = StringBuilder()
        while (text.length < 8_192 && !text.contains("\r\n\r\n")) {
            val read = input.read(buffer)
            if (read < 0) break
            text.append(String(buffer, 0, read, Charsets.ISO_8859_1))
        }
        return text.toString()
    }

    companion object {
        val DEFAULT_PORTS = listOf(554, 8554)
    }
}
