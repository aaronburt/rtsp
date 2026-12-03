package uk.co.aaronburt.rtsp.playback

import java.net.URLDecoder
import java.time.LocalDateTime

/**
 * How the app reaches a camera's recordings. [Auto] works it out from the live URL; the others are the
 * per-brand compatibility modes a user can pick when Auto guesses wrong.
 */
enum class RecorderType {
    Auto,

    /** Xiongmai/XMEye/Sofia recorders and rebadges (Floureon and many others), over DVR-IP on port 34567. */
    Xmeye,

    /** Hikvision (and Annke and other OEMs) RTSP playback via /Streaming/tracks. */
    Hikvision,

    /** Dahua (and Amcrest, Lorex and other OEMs) RTSP playback via /cam/playback. */
    Dahua,

    /** Playback turned off for this camera. */
    Off,
    ;

    companion object {
        fun fromName(name: String?): RecorderType = entries.firstOrNull { it.name == name } ?: Auto
    }
}

/** Footage that exists on the recorder, in the recorder's wall-clock time. [reference] is backend-specific. */
data class RecordingSpan(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val reference: String? = null,
) {
    operator fun contains(time: LocalDateTime): Boolean = !time.isBefore(start) && time.isBefore(end)
}

/**
 * The parts of a camera's live URL that playback needs, whatever its brand: the host, the RTSP port, the
 * channel (1-based, as recorders number them) and any credentials carried in the path or query.
 */
data class RecorderAddress(
    val host: String,
    val rtspPort: Int,
    val channel: Int?,
    val username: String?,
    val password: String?,
    val path: String,
) {
    companion object {
        private val CHANNEL_PARAM = Regex("""(?i)(?:^|[?&/;])channel=(\d+)""")
        private val HIK_CHANNEL = Regex("""(?i)/Streaming/(?:Channels|tracks)/(\d+)""")

        fun parse(url: String): RecorderAddress? {
            val trimmed = url.trim()
            val schemeEnd = trimmed.indexOf("://").takeIf { it > 0 } ?: return null
            val rest = trimmed.substring(schemeEnd + 3)
            val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, authorityEnd).substringAfterLast('@')
            val path = rest.substring(authorityEnd)
            val (host, port) = splitHostPort(authority) ?: return null
            val params = queryParams(path)
            val channel = CHANNEL_PARAM.find(path)?.groupValues?.get(1)?.toIntOrNull()
                ?: HIK_CHANNEL.find(path)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it >= 100) it / 100 else it }
            return RecorderAddress(
                host = host,
                rtspPort = port ?: 554,
                channel = channel,
                username = params["user"] ?: params["username"],
                password = params["password"] ?: params["pwd"],
                path = path,
            )
        }

        private fun splitHostPort(authority: String): Pair<String, Int?>? {
            if (authority.isEmpty()) return null
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']').takeIf { it > 0 } ?: return null
                val port = authority.substring(close + 1).removePrefix(":").toIntOrNull()
                return authority.substring(0, close + 1) to port
            }
            val colon = authority.lastIndexOf(':')
            return if (colon < 0) authority to null else authority.substring(0, colon) to authority.substring(colon + 1).toIntOrNull()
        }

        /** Key/value pairs from the query and from XMEye-style paths such as "/user=admin&password=x&channel=1". */
        private fun queryParams(path: String): Map<String, String> =
            path.split('?', '&', '/', ';')
                .mapNotNull { part ->
                    val eq = part.indexOf('=').takeIf { it > 0 } ?: return@mapNotNull null
                    val key = part.substring(0, eq).lowercase()
                    // XMEye URLs end in "stream=0.sdp", so strip a trailing ".sdp" from values.
                    val value = part.substring(eq + 1).removeSuffix(".sdp")
                    key to (runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value))
                }
                .toMap()
    }
}

/** Guesses the recorder type from a live URL's path, which is usually enough to tell the brands apart. */
fun detectRecorderType(url: String): RecorderType? {
    val path = url.substringAfter("://").let { rest -> rest.indexOfAny(charArrayOf('/', '?')).let { if (it < 0) "" else rest.substring(it) } }
        .lowercase()
    return when {
        "/streaming/channels/" in path || "/streaming/tracks/" in path || "/isapi/" in path -> RecorderType.Hikvision
        "/cam/realmonitor" in path || "/cam/playback" in path -> RecorderType.Dahua
        // XMEye live URLs: /user=admin&password=x&channel=1&stream=0.sdp
        ("user=" in path && "channel=" in path) || (".sdp" in path && "stream=" in path) -> RecorderType.Xmeye
        else -> null
    }
}
