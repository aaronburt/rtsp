package uk.co.aaronburt.rtsp.discovery

/**
 * Brands with well-known RTSP paths, used to suggest a URL for cameras that do not speak ONVIF.
 * [keywords] are matched against ONVIF scopes, device information and the RTSP Server header.
 */
enum class CameraBrand(
    val label: String,
    val mainPath: String,
    val subPath: String?,
    private val keywords: List<String>,
) {
    Hikvision("Hikvision", "/Streaming/Channels/101", "/Streaming/Channels/102", listOf("hikvision", "hik", "annke")),
    Dahua(
        "Dahua",
        "/cam/realmonitor?channel=1&subtype=0",
        "/cam/realmonitor?channel=1&subtype=1",
        listOf("dahua", "amcrest", "lorex", "imou"),
    ),
    Reolink("Reolink", "/h264Preview_01_main", "/h264Preview_01_sub", listOf("reolink")),
    Tapo("TP-Link Tapo", "/stream1", "/stream2", listOf("tapo", "tplink", "tpipc", "vigi")),
    Uniview("Uniview", "/unicast/c1/s0/live", "/unicast/c1/s1/live", listOf("uniview", "unv")),
    Axis("Axis", "/axis-media/media.amp", null, listOf("axis")),
    Foscam("Foscam", "/videoMain", "/videoSub", listOf("foscam")),
    ;

    fun matches(hint: String): Boolean {
        val lower = hint.lowercase()
        val tokens = lower.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        val joined = lower.filter { it.isLetterOrDigit() }
        // Short keywords must be a whole word, so "unv" does not match "universal".
        return keywords.any { it in tokens || (it.length >= 5 && it in joined) }
    }

    companion object {
        fun detect(vararg hints: String?): CameraBrand? {
            val present = hints.filterNotNull().filter { it.isNotBlank() }
            return entries.firstOrNull { brand -> present.any(brand::matches) }
        }
    }
}
