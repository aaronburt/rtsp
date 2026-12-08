package uk.co.aaronburt.rtsp.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaTest {
    @Test
    fun readsTheLocationFromASearchReply() {
        val reply = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation: http://192.168.1.40:1440/\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        assertEquals("http://192.168.1.40:1440/", Dlna.parseSearchReply(reply))
        assertNull(Dlna.parseSearchReply("NOTIFY * HTTP/1.1\r\nLOCATION: http://x/\r\n\r\n"))
    }

    @Test
    fun readsTheRendererFromItsDescription() {
        val xml = """<?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>[LG] webOS TV OLED55</friendlyName>
                <UDN>uuid:1234</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/RenderingControl/control</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>AVTransport/control</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>"""
        val device = Dlna.parseDescription(xml, "http://192.168.1.40:1440/desc/device.xml")!!
        assertEquals("[LG] webOS TV OLED55", device.name)
        assertEquals("dlna:uuid:1234", device.id)
        assertEquals("http://192.168.1.40:1440/desc/AVTransport/control", device.avTransportUrl)
    }

    @Test
    fun aDeviceWithoutAvTransportIsNotARenderer() {
        val xml = "<root><device><friendlyName>NAS</friendlyName><serviceList/></device></root>"
        assertNull(Dlna.parseDescription(xml, "http://192.168.1.2/"))
    }

    @Test
    fun metadataEscapesTheTitleAndUrl() {
        val didl = Dlna.didl("http://p/a?x=1&y=2", "Front <door>")
        assertTrue(didl.contains("Front &lt;door&gt;"))
        assertTrue(didl.contains("http://p/a?x=1&amp;y=2"))
        assertTrue(didl.contains("http-get:*:video/mp2t:DLNA.ORG_OP=00"))
    }

    @Test
    fun readsTheTransportStateFromGetTransportInfo() {
        val reply = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
            <u:GetTransportInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
            <CurrentTransportState>TRANSITIONING</CurrentTransportState>
            <CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>
            </u:GetTransportInfoResponse></s:Body></s:Envelope>"""
        assertEquals("TRANSITIONING", Dlna.parseTransportState(reply))
        assertNull(Dlna.parseTransportState("<s:Envelope/>"))
    }

    @Test
    fun loadingAndPlayingCountAsStarted() {
        assertTrue(Dlna.isStartingOrPlaying("PLAYING"))
        assertTrue(Dlna.isStartingOrPlaying("TRANSITIONING"))
        assertFalse(Dlna.isStartingOrPlaying("STOPPED"))
        assertFalse(Dlna.isStartingOrPlaying("NO_MEDIA_PRESENT"))
    }
}
