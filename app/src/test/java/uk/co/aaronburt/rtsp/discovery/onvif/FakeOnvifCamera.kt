package uk.co.aaronburt.rtsp.discovery.onvif

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Base64

/**
 * A minimal ONVIF camera on localhost. It checks the WS-Security password digest like a real camera,
 * and with [requireHttpDigest] it also answers 401 with a Digest challenge until one is sent.
 */
class FakeOnvifCamera(
    private val username: String = "admin",
    private val password: String = "secret",
    private val requireHttpDigest: Boolean = false,
    private val streamHost: String = "0.0.0.0",
) : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val requests = mutableListOf<String>()
    private var lastToken: String = ""
    val url: String get() = "http://127.0.0.1:${server.address.port}/onvif/device_service"

    init {
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val root = OnvifXml.parse(body)
            val operation = root.child("Body")!!.children().first().name
            requests += operation
            root.descendant("ProfileToken")?.let { lastToken = it.text }
            val (code, response) = when {
                operation == "GetSystemDateAndTime" -> 200 to envelope(DATE_TIME)
                requireHttpDigest && exchange.requestHeaders.getFirst("Authorization")?.startsWith("Digest") != true -> {
                    exchange.responseHeaders.add("WWW-Authenticate", "Digest realm=\"cam\", nonce=\"abc\", qop=\"auth\"")
                    401 to ""
                }
                !validToken(body) -> 400 to envelope(NOT_AUTHORIZED)
                else -> 200 to envelope(respond(operation))
            }
            val bytes = response.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/soap+xml")
            exchange.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
    }

    private fun validToken(body: String): Boolean {
        val token = OnvifXml.parse(body).descendant("UsernameToken") ?: return false
        val nonce = Base64.getDecoder().decode(token.child("Nonce")!!.text)
        val created = token.child("Created")!!.text
        return token.child("Username")!!.text == username &&
            token.child("Password")!!.text == WsSecurity.passwordDigest(nonce, created, password)
    }

    private fun respond(operation: String): String = when (operation) {
        "GetCapabilities" -> """<tds:GetCapabilitiesResponse><tds:Capabilities>
            <tt:Device><tt:XAddr>$url</tt:XAddr></tt:Device>
            <tt:Media><tt:XAddr>http://10.99.99.99:${server.address.port}/onvif/Media</tt:XAddr></tt:Media>
            <tt:PTZ><tt:XAddr>http://10.99.99.99:${server.address.port}/onvif/PTZ</tt:XAddr></tt:PTZ>
            </tds:Capabilities></tds:GetCapabilitiesResponse>"""
        "GetDeviceInformation" -> """<tds:GetDeviceInformationResponse><tds:Manufacturer>HIKVISION</tds:Manufacturer>
            <tds:Model>DS-2CD2143G2-I</tds:Model><tds:FirmwareVersion>V5.7</tds:FirmwareVersion>
            <tds:SerialNumber>123</tds:SerialNumber><tds:HardwareId>88</tds:HardwareId></tds:GetDeviceInformationResponse>"""
        "GetProfiles" -> PROFILES
        "GetStreamUri" -> """<trt:GetStreamUriResponse><trt:MediaUri>
            <tt:Uri>rtsp://$streamHost:554/Streaming/Channels/STREAM</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse>"""
        else -> "<s:Fault><s:Code><s:Value>s:Receiver</s:Value></s:Code><s:Reason><s:Text>Unsupported</s:Text></s:Reason></s:Fault>"
    }.replace("STREAM", if (lastToken == "Profile_2") "102" else "101")

    private fun envelope(body: String) = OnvifSoapClient.envelope("", body)

    override fun close() = server.stop(0)

    companion object {
        const val DATE_TIME = """<tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime>
            <tt:DateTimeType>NTP</tt:DateTimeType><tt:UTCDateTime>
            <tt:Time><tt:Hour>10</tt:Hour><tt:Minute>30</tt:Minute><tt:Second>5</tt:Second></tt:Time>
            <tt:Date><tt:Year>2026</tt:Year><tt:Month>12</tt:Month><tt:Day>3</tt:Day></tt:Date>
            </tt:UTCDateTime></tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse>"""

        const val NOT_AUTHORIZED = """<s:Fault><s:Code><s:Value>s:Sender</s:Value><s:Subcode>
            <s:Value>ter:NotAuthorized</s:Value></s:Subcode></s:Code>
            <s:Reason><s:Text xml:lang="en">Sender not Authorized</s:Text></s:Reason></s:Fault>"""

        const val PROFILES = """<trt:GetProfilesResponse>
            <trt:Profiles token="Profile_2" fixed="true"><tt:Name>subStream</tt:Name>
              <tt:VideoEncoderConfiguration token="VE2"><tt:Name>VE2</tt:Name><tt:Encoding>H264</tt:Encoding>
              <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
            </trt:Profiles>
            <trt:Profiles token="Profile_1" fixed="true"><tt:Name>mainStream</tt:Name>
              <tt:VideoEncoderConfiguration token="VE1"><tt:Name>VE1</tt:Name><tt:Encoding>H265</tt:Encoding>
              <tt:Resolution><tt:Width>2560</tt:Width><tt:Height>1440</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
              <tt:PTZConfiguration token="PTZ1"/>
            </trt:Profiles>
            </trt:GetProfilesResponse>"""
    }

}
