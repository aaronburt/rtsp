package uk.co.aaronburt.rtsp.discovery.onvif

import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.w3c.dom.Element

data class OnvifDeviceInfo(
    val manufacturer: String,
    val model: String,
    val firmwareVersion: String,
    val serialNumber: String,
) {
    /** "Hikvision DS-2CD2143G2-I", without repeating the maker when the model already starts with it. */
    val displayName: String
        get() = when {
            model.isBlank() -> manufacturer
            manufacturer.isBlank() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }.trim()
}

/** Service URLs from GetCapabilities. [ptz] is null when the camera cannot pan, tilt or zoom. */
data class OnvifServices(
    val device: String,
    val media: String?,
    val ptz: String?,
)

data class OnvifProfile(
    val token: String,
    val name: String,
    val width: Int?,
    val height: Int?,
    val encoding: String?,
    /** True when the profile has a PTZ configuration, so PTZ commands can use its token. */
    val hasPtz: Boolean,
) {
    val pixels: Int get() = (width ?: 0) * (height ?: 0)
}

/**
 * One ONVIF device, reached through its device service URL. This covers what discovery needs (device
 * information, media profiles and stream URIs) and exposes [services] and [soap] so PTZ can add its
 * own operations on the same authenticated connection.
 */
class OnvifDevice(
    val deviceUrl: String,
    credentials: OnvifCredentials?,
    val soap: OnvifSoapClient = OnvifSoapClient(credentials),
    private val now: () -> Instant = Instant::now,
) {
    private var cachedServices: OnvifServices? = null

    val host: String? get() = runCatching { URI(deviceUrl).host }.getOrNull()

    /**
     * Reads the camera's clock, which needs no credentials, so the WS-Security timestamp matches it.
     * Cameras with a wrong clock otherwise reject correct passwords. Failure leaves the offset at zero.
     */
    suspend fun syncClock() {
        val body = runCatching { soap.call(deviceUrl, "<tds:GetSystemDateAndTime/>", authenticate = false) }.getOrNull()
            ?: return
        val ourTime = now()
        val utc = OnvifParsers.systemDateTime(body)?.let { Duration.between(ourTime, it) }
        // Tapo and some other cameras check the token against their local time, read as if it were UTC.
        val local = OnvifParsers.localDateTime(body)?.let { Duration.between(ourTime, it) }
        val candidates = listOfNotNull(utc, local).ifEmpty { listOf(Duration.ZERO) }
        val distinct = candidates.fold(emptyList<Duration>()) { kept, offset ->
            if (kept.any { it.minus(offset).abs() < CLOCK_TOLERANCE }) kept else kept + offset
        }
        soap.clockOffset = distinct.first()
        soap.alternativeClockOffsets = distinct.drop(1)
    }

    suspend fun deviceInformation(): OnvifDeviceInfo =
        OnvifParsers.deviceInformation(soap.call(deviceUrl, "<tds:GetDeviceInformation/>"))

    suspend fun services(): OnvifServices {
        cachedServices?.let { return it }
        val body = soap.call(deviceUrl, "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>")
        val parsed = OnvifParsers.capabilities(body, deviceUrl)
        val reachableHost = host
        // Some cameras report their services on an address the phone cannot reach (behind NAT or an
        // unconfigured interface), so keep the host the device service answered on.
        return parsed.copy(
            media = parsed.media?.let { rebaseHost(it, reachableHost) },
            ptz = parsed.ptz?.let { rebaseHost(it, reachableHost) },
        ).also { cachedServices = it }
    }

    suspend fun profiles(): List<OnvifProfile> {
        val media = services().media ?: deviceUrl
        return OnvifParsers.profiles(soap.call(media, "<trt:GetProfiles/>"))
    }

    suspend fun streamUri(profileToken: String): String {
        val media = services().media ?: deviceUrl
        val body = soap.call(
            media,
            "<trt:GetStreamUri><trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream>" +
                "<tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup>" +
                "<trt:ProfileToken>${OnvifXml.escape(profileToken)}</trt:ProfileToken></trt:GetStreamUri>",
        )
        val uri = OnvifParsers.streamUri(body)
        return fixStreamHost(uri, host)
    }

    companion object {
        /** Offsets closer than this are treated as the same: cameras accept a few minutes of drift. */
        private val CLOCK_TOLERANCE: Duration = Duration.ofMinutes(2)

        /** Ports ONVIF services usually listen on: 80, Dahua's 8899, Tapo's 2020, Reolink's 8000 and 8080. */
        val COMMON_PORTS = listOf(80, 8899, 2020, 8000, 8080)

        /** The usual device service path, for cameras found without WS-Discovery. */
        fun defaultDeviceUrl(host: String, port: Int = 80): String =
            if (port == 80) "http://$host/onvif/device_service" else "http://$host:$port/onvif/device_service"

        internal fun rebaseHost(url: String, host: String?): String {
            if (host == null) return url
            val uri = runCatching { URI(url) }.getOrNull() ?: return url
            if (uri.host == null || uri.host == host) return url
            return URI(uri.scheme, uri.userInfo, host, uri.port, uri.path, uri.query, uri.fragment).toString()
        }

        /** Replaces an unusable host in a stream URI (0.0.0.0, localhost) with the camera's address. */
        fun fixStreamHost(uri: String, host: String?): String {
            if (host == null) return uri
            val authorityStart = uri.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: return uri
            val authorityEnd = uri.indexOfAny(charArrayOf('/', '?'), authorityStart).let { if (it < 0) uri.length else it }
            val authority = uri.substring(authorityStart, authorityEnd)
            val userInfo = authority.substringBeforeLast('@', "").let { if (it.isEmpty()) "" else "$it@" }
            val hostPort = authority.substringAfterLast('@')
            val currentHost = hostPort.substringBeforeLast(':').takeIf { ':' in hostPort } ?: hostPort
            val port = if (':' in hostPort) ":" + hostPort.substringAfterLast(':') else ""
            val unusable = currentHost.isEmpty() || currentHost == "0.0.0.0" || currentHost == "localhost" ||
                currentHost.startsWith("127.")
            if (!unusable) return uri
            return uri.substring(0, authorityStart) + userInfo + host + port + uri.substring(authorityEnd)
        }
    }
}

/** Parsers for ONVIF response bodies, kept separate so they can be tested against captured responses. */
object OnvifParsers {
    fun systemDateTime(body: Element): Instant? = dateTime(body, "UTCDateTime")

    /** The camera's LocalDateTime, read as if it were UTC, for cameras that check tokens against it. */
    fun localDateTime(body: Element): Instant? = dateTime(body, "LocalDateTime")

    private fun dateTime(body: Element, element: String): Instant? {
        val utc = body.descendant(element) ?: return null
        val date = utc.child("Date") ?: return null
        val time = utc.child("Time") ?: return null
        return runCatching {
            LocalDateTime.of(
                date.child("Year")!!.text.toInt(),
                date.child("Month")!!.text.toInt(),
                date.child("Day")!!.text.toInt(),
                time.child("Hour")!!.text.toInt(),
                time.child("Minute")!!.text.toInt(),
                time.child("Second")!!.text.toInt(),
            ).toInstant(ZoneOffset.UTC)
        }.getOrNull()
    }

    fun deviceInformation(body: Element): OnvifDeviceInfo {
        val response = body.descendant("GetDeviceInformationResponse") ?: body
        fun field(name: String) = response.child(name)?.text.orEmpty()
        return OnvifDeviceInfo(field("Manufacturer"), field("Model"), field("FirmwareVersion"), field("SerialNumber"))
    }

    fun capabilities(body: Element, deviceUrl: String): OnvifServices {
        val capabilities = body.descendant("Capabilities")
        fun xAddr(section: String) = capabilities?.child(section)?.child("XAddr")?.text?.takeIf { it.isNotBlank() }
        return OnvifServices(
            device = xAddr("Device") ?: deviceUrl,
            media = xAddr("Media"),
            ptz = xAddr("PTZ"),
        )
    }

    fun profiles(body: Element): List<OnvifProfile> = body.descendants("Profiles").mapNotNull { profile ->
        val token = profile.getAttribute("token").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val encoder = profile.child("VideoEncoderConfiguration")
        val resolution = encoder?.child("Resolution")
        OnvifProfile(
            token = token,
            name = profile.child("Name")?.text.orEmpty(),
            width = resolution?.child("Width")?.text?.toIntOrNull(),
            height = resolution?.child("Height")?.text?.toIntOrNull(),
            encoding = encoder?.child("Encoding")?.text?.takeIf { it.isNotBlank() },
            hasPtz = profile.child("PTZConfiguration") != null,
        )
    }

    fun streamUri(body: Element): String =
        body.descendant("MediaUri")?.child("Uri")?.text?.takeIf { it.isNotBlank() }
            ?: throw OnvifException("Camera did not return a stream address", OnvifException.Kind.BadResponse)

    /**
     * Picks the main stream (the profile with the most pixels) and a sub stream (the next profile with
     * fewer pixels). Profiles without a video encoder, such as audio-only ones, are skipped when any
     * profile has one. Without resolutions, the camera's own order is kept: first is main, second is sub.
     */
    fun chooseStreams(profiles: List<OnvifProfile>): Pair<OnvifProfile, OnvifProfile?>? {
        val video = profiles.filter { it.pixels > 0 }.ifEmpty { return profiles.firstOrNull()?.let { it to profiles.getOrNull(1) } }
        val sorted = video.sortedByDescending { it.pixels }
        val main = sorted.first()
        val sub = sorted.firstOrNull { it.pixels < main.pixels }
        return main to sub
    }
}
