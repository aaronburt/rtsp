package uk.co.aaronburt.rtsp.discovery.onvif

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WsDiscoveryTest {
    private val reply = """<?xml version="1.0" encoding="UTF-8"?>
<env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope" xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
<env:Header><wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/ProbeMatches</wsa:Action></env:Header>
<env:Body><d:ProbeMatches><d:ProbeMatch>
<wsa:EndpointReference><wsa:Address>urn:uuid:3fa1fe68-b915-4053-a3e1-c0563c2cd2c3</wsa:Address></wsa:EndpointReference>
<d:Types>dn:NetworkVideoTransmitter</d:Types>
<d:Scopes>onvif://www.onvif.org/type/video_encoder onvif://www.onvif.org/Profile/Streaming onvif://www.onvif.org/name/Front%20Door onvif://www.onvif.org/hardware/DS-2CD2143G2-I onvif://www.onvif.org/location/city/hangzhou</d:Scopes>
<d:XAddrs>http://169.254.4.12/onvif/device_service http://192.168.1.20/onvif/device_service</d:XAddrs>
<d:MetadataVersion>10</d:MetadataVersion>
</d:ProbeMatch></d:ProbeMatches></env:Body></env:Envelope>"""

    @Test
    fun readsTheEndpointAddressesAndScopes() {
        val match = WsDiscovery.parseProbeMatches(reply).single()
        assertEquals("urn:uuid:3fa1fe68-b915-4053-a3e1-c0563c2cd2c3", match.endpoint)
        assertEquals("Front Door", match.name)
        assertEquals("DS-2CD2143G2-I", match.hardware)
        assertEquals("http://192.168.1.20/onvif/device_service", match.deviceUrl("192.168.1.20"))
        assertEquals("http://169.254.4.12/onvif/device_service", match.deviceUrl())
    }

    @Test
    fun ignoresAnythingThatIsNotAProbeMatch() {
        assertTrue(WsDiscovery.parseProbeMatches("not xml").isEmpty())
        assertTrue(WsDiscovery.parseProbeMatches("<a><b/></a>").isEmpty())
    }

    @Test
    fun probeMessageIsWellFormedAndAsksForVideoTransmitters() {
        val root = OnvifXml.parse(WsDiscovery.probeMessage("uuid:1"))
        assertEquals("dn:NetworkVideoTransmitter", root.descendant("Types")!!.text)
        assertEquals("uuid:1", root.descendant("MessageID")!!.text)
    }

    @Test
    fun clientEmitsEachCameraOnceFromItsReplies() = runBlocking {
        val camera = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val responder = thread {
            camera.use { socket ->
                val buffer = ByteArray(65_535)
                repeat(2) {
                    val probe = DatagramPacket(buffer, buffer.size)
                    socket.receive(probe)
                    val text = String(probe.data, 0, probe.length)
                    check(text.contains("NetworkVideoTransmitter"))
                    val bytes = reply.toByteArray()
                    socket.send(DatagramPacket(bytes, bytes.size, probe.socketAddress))
                }
            }
        }
        val replies = WsDiscoveryClient(timeoutMs = 800, multicastAddress = "127.0.0.1", port = camera.localPort)
            .probe().toList()
        responder.join()
        assertEquals(1, replies.size)
        assertEquals("127.0.0.1", replies.single().sourceHost)
        assertEquals("Front Door", replies.single().match.name)
    }
}
