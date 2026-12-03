package uk.co.aaronburt.rtsp.discovery

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RtspPortScannerTest {
    @Test
    fun subnetCoversTheSlash24WithoutOurOwnAddress() {
        val hosts = Subnet.hostsAround(LocalAddress("192.168.1.42", 24))
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertFalse("192.168.1.42" in hosts)
    }

    @Test
    fun largeSubnetsAreNarrowedToTheSurroundingSlash24() {
        val hosts = Subnet.hostsAround(LocalAddress("10.0.7.9", 16))
        assertEquals("10.0.7.1", hosts.first())
        assertEquals("10.0.7.254", hosts.last())
    }

    @Test
    fun smallerSubnetsAreKept() {
        assertEquals(listOf("192.168.1.65", "192.168.1.66"), Subnet.hostsAround(LocalAddress("192.168.1.67", 29)).take(2))
        assertEquals(5, Subnet.hostsAround(LocalAddress("192.168.1.67", 29)).size)
    }

    @Test
    fun parsesAnOptionsResponse() {
        val response = RtspOptions.parse(
            "RTSP/1.0 200 OK\r\nCSeq: 1\r\nServer: Hikvision-Webs\r\nPublic: OPTIONS, DESCRIBE\r\n\r\n",
        )!!
        assertEquals(200, response.statusCode)
        assertEquals("Hikvision-Webs", response.header("server"))
        assertNull(RtspOptions.parse("HTTP/1.1 400 Bad Request\r\n\r\n"))
    }

    @Test
    fun scanFindsAnRtspServerAndSkipsOtherServices() = runBlocking {
        val rtsp = fakeServer("RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nServer: Rtsp Server/3.0\r\n\r\n")
        val http = fakeServer("HTTP/1.1 400 Bad Request\r\n\r\n")
        val scanner = RtspPortScanner(ports = listOf(rtsp.localPort, http.localPort), connectTimeoutMs = 300, readTimeoutMs = 500)
        val found = scanner.scan(listOf("127.0.0.1")).toList()
        assertEquals(listOf(RtspEndpoint("127.0.0.1", rtsp.localPort, "Rtsp Server/3.0")), found)
        rtsp.close()
        http.close()
    }

    private fun fakeServer(response: String): ServerSocket {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { client ->
                    val buffer = ByteArray(1024)
                    client.getInputStream().read(buffer)
                    client.getOutputStream().write(response.toByteArray())
                    client.getOutputStream().flush()
                }
            }
        }
        return server
    }
}
