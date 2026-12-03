package uk.co.aaronburt.rtsp.discovery.onvif

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.concurrent.thread

/**
 * A minimal ONVIF camera on localhost. It checks the WS-Security password digest like a real camera,
 * and with [requireHttpDigest] it also answers 401 with a Digest challenge until one is sent.
 *
 * With [tokenClock] set, it reports [clock] from GetSystemDateAndTime and refuses a token whose Created
 * time is more than five minutes from it, or whose nonce it has already seen. [TokenClock.Local] checks
 * Created against the local time read as UTC, as TP-Link Tapo cameras do; see [tapo].
 */
class FakeOnvifCamera(
    private val username: String = "admin",
    private val password: String = "secret",
    private val requireHttpDigest: Boolean = false,
    private val streamHost: String = "0.0.0.0",
    private val tokenClock: TokenClock = TokenClock.Unchecked,
    private val clock: () -> Instant = Instant::now,
    private val utcOffset: Duration = Duration.ZERO,
    /** Answer GetDeviceInformation with NotAuthorized even for a good token, as some Tapo firmware does. */
    private val restrictDeviceInformation: Boolean = false,
) : AutoCloseable {
    enum class TokenClock { Unchecked, Utc, Local }

    private val seenNonces = mutableSetOf<String>()
    // A plain socket server: unit tests compile against android.jar, which has no com.sun.net.httpserver.
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val requests = mutableListOf<String>()
    /** The Body element of each request, as text, for checking PTZ arguments. */
    val bodies = mutableListOf<String>()
    /** The Connection header of each request. */
    val connectionHeaders = mutableListOf<String?>()
    private var lastToken: String = ""
    val url: String get() = "http://127.0.0.1:${server.localPort}/onvif/device_service"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { client.use(::handle) }
            }
        }
    }

    private fun handle(client: Socket) {
        val input = client.getInputStream().buffered()
        val headers = mutableMapOf<String, String>()
        generateSequence { readLine(input) }.drop(1).takeWhile { it.isNotEmpty() }.forEach { line ->
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val length = headers["content-length"]?.toInt() ?: 0
        val body = ByteArray(length).also { var read = 0; while (read < length) read += input.read(it, read, length - read) }
            .toString(Charsets.UTF_8)

        val root = OnvifXml.parse(body)
        val operation = root.child("Body")!!.children().first().name
        synchronized(requests) {
            requests += operation
            connectionHeaders += headers["connection"]
            bodies += body.substringAfter("Body>").substringBeforeLast("</")
        }
        root.descendant("ProfileToken")?.let { lastToken = it.text }
        var extraHeader = ""
        val (code, response) = when {
            operation == "GetSystemDateAndTime" -> 200 to envelope(dateTime())
            requireHttpDigest && headers["authorization"]?.startsWith("Digest") != true -> {
                extraHeader = "WWW-Authenticate: Digest realm=\"cam\", nonce=\"abc\", qop=\"auth\"\r\n"
                401 to ""
            }
            !validToken(body) -> 400 to envelope(NOT_AUTHORIZED)
            restrictDeviceInformation && operation == "GetDeviceInformation" -> 400 to envelope(NOT_AUTHORIZED)
            else -> 200 to envelope(respond(operation))
        }
        val bytes = response.toByteArray()
        val head = "HTTP/1.1 $code Status\r\nContent-Type: application/soap+xml\r\nContent-Length: ${bytes.size}\r\n" +
            extraHeader + "Connection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun readLine(input: java.io.InputStream): String? {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            line.append(c.toChar())
        }
    }

    private fun validToken(body: String): Boolean {
        val token = OnvifXml.parse(body).descendant("UsernameToken") ?: return false
        val nonce = Base64.getDecoder().decode(token.child("Nonce")!!.text)
        val created = token.child("Created")!!.text
        val digestOk = token.child("Username")!!.text == username &&
            token.child("Password")!!.text == WsSecurity.passwordDigest(nonce, created, password)
        if (!digestOk || tokenClock == TokenClock.Unchecked) return digestOk
        if (!synchronized(seenNonces) { seenNonces.add(token.child("Nonce")!!.text) }) return false
        val reference = if (tokenClock == TokenClock.Local) clock().plus(utcOffset) else clock()
        return Duration.between(Instant.parse(created), reference).abs() <= Duration.ofMinutes(5)
    }

    private fun dateTime(): String {
        if (tokenClock == TokenClock.Unchecked) return DATE_TIME
        fun block(element: String, instant: Instant): String {
            val t = instant.atOffset(ZoneOffset.UTC)
            return "<tt:$element><tt:Time><tt:Hour>${t.hour}</tt:Hour><tt:Minute>${t.minute}</tt:Minute>" +
                "<tt:Second>${t.second}</tt:Second></tt:Time><tt:Date><tt:Year>${t.year}</tt:Year>" +
                "<tt:Month>${t.monthValue}</tt:Month><tt:Day>${t.dayOfMonth}</tt:Day></tt:Date></tt:$element>"
        }
        val now = clock()
        return "<tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime><tt:DateTimeType>NTP</tt:DateTimeType>" +
            block("UTCDateTime", now) + block("LocalDateTime", now.plus(utcOffset)) +
            "</tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse>"
    }

    private fun respond(operation: String): String = when (operation) {
        "GetCapabilities" -> """<tds:GetCapabilitiesResponse><tds:Capabilities>
            <tt:Device><tt:XAddr>$url</tt:XAddr></tt:Device>
            <tt:Media><tt:XAddr>http://10.99.99.99:${server.localPort}/onvif/Media</tt:XAddr></tt:Media>
            <tt:PTZ><tt:XAddr>http://10.99.99.99:${server.localPort}/onvif/PTZ</tt:XAddr></tt:PTZ>
            </tds:Capabilities></tds:GetCapabilitiesResponse>"""
        "GetDeviceInformation" -> """<tds:GetDeviceInformationResponse><tds:Manufacturer>HIKVISION</tds:Manufacturer>
            <tds:Model>DS-2CD2143G2-I</tds:Model><tds:FirmwareVersion>V5.7</tds:FirmwareVersion>
            <tds:SerialNumber>123</tds:SerialNumber><tds:HardwareId>88</tds:HardwareId></tds:GetDeviceInformationResponse>"""
        "GetProfiles" -> PROFILES
        "GetStreamUri" -> """<trt:GetStreamUriResponse><trt:MediaUri>
            <tt:Uri>rtsp://$streamHost:554/Streaming/Channels/STREAM</tt:Uri></trt:MediaUri></trt:GetStreamUriResponse>"""
        "ContinuousMove" -> "<tptz:ContinuousMoveResponse/>"
        "Stop" -> "<tptz:StopResponse/>"
        "GotoPreset" -> "<tptz:GotoPresetResponse/>"
        "GetPresets" -> """<tptz:GetPresetsResponse>
            <tptz:Preset token="1"><tt:Name>Driveway</tt:Name></tptz:Preset>
            <tptz:Preset token="2"><tt:Name></tt:Name></tptz:Preset>
            </tptz:GetPresetsResponse>"""
        else -> "<s:Fault><s:Code><s:Value>s:Receiver</s:Value></s:Code><s:Reason><s:Text>Unsupported</s:Text></s:Reason></s:Fault>"
    }.replace("STREAM", if (lastToken == "Profile_2") "102" else "101")

    private fun envelope(body: String) = OnvifSoapClient.envelope("", body)

    override fun close() = server.close()

    companion object {
        /**
         * A Tapo-style camera: its clock runs [drift] from ours, it is in a UTC+2 time zone, it checks
         * tokens against local time, refuses reused nonces and restricts GetDeviceInformation.
         */
        fun tapo(drift: Duration = Duration.ofMinutes(-17)) = FakeOnvifCamera(
            username = "tapocam",
            password = "camera-account",
            tokenClock = TokenClock.Local,
            clock = { Instant.now().plus(drift) },
            utcOffset = Duration.ofHours(2),
            restrictDeviceInformation = true,
            streamHost = "0.0.0.0",
        )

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
