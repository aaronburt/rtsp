package uk.co.aaronburt.rtsp.ptz

import kotlinx.coroutines.CancellationException
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.splitCredentials
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifCredentials
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifDevice
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifException
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifParsers
import uk.co.aaronburt.rtsp.playback.RecorderAddress

data class PtzPreset(val token: String, val name: String) {
    val label: String get() = name.ifBlank { token }
}

/**
 * Pan, tilt and zoom for one camera. Speeds run from -1 to 1: positive pan turns right, positive
 * tilt turns up and positive zoom zooms in. A move keeps going until [stop] or the next move.
 */
interface PtzController {
    suspend fun move(pan: Float, tilt: Float, zoom: Float)
    suspend fun stop()
    suspend fun presets(): List<PtzPreset>
    suspend fun gotoPreset(token: String)
}

/** Finds a camera's PTZ controls, or null when the camera cannot pan, tilt or zoom. */
fun interface PtzConnector {
    suspend fun connect(camera: Camera): PtzController?
}

/** For tests and previews: no camera has PTZ. */
val NoPtz = PtzConnector { null }

/**
 * Reaches PTZ over ONVIF on the camera's own host. Saved cameras only know their RTSP address, so the
 * usual ONVIF ports are tried in turn: 80, then the ports some brands use instead (8899 on many
 * Xiongmai-based cameras, 2020 on TP-Link Tapo, 8000 and 8080 on others).
 */
class OnvifPtzConnector(
    private val ports: List<Int> = DEFAULT_PORTS,
    private val device: (url: String, credentials: OnvifCredentials?) -> OnvifDevice = { url, credentials ->
        OnvifDevice(url, credentials)
    },
) : PtzConnector {
    override suspend fun connect(camera: Camera): PtzController? {
        val address = RecorderAddress.parse(camera.activeUrl) ?: return null
        // Logins can be saved separately, in the URL's user info, or XMEye-style in its path.
        val userInfo = splitCredentials(camera.activeUrl)
        val credentials = OnvifCredentials(
            camera.username.ifEmpty { userInfo.username ?: address.username.orEmpty() },
            camera.password.ifEmpty { userInfo.password ?: address.password.orEmpty() },
        )
        for (port in ports) {
            val onvif = device(OnvifDevice.defaultDeviceUrl(address.host, port), credentials)
            try {
                onvif.syncClock()
                val ptzUrl = onvif.services().ptz ?: return null
                val profiles = onvif.profiles().filter { it.hasPtz }
                // Prefer the main stream's profile, as cameras tie PTZ limits to it.
                val profile = OnvifParsers.chooseStreams(profiles)?.first ?: return null
                return OnvifPtz(onvif, ptzUrl, profile.token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OnvifException) {
                // A closed port or a web server that is not ONVIF: try the next port. A camera that
                // answered ONVIF but refused the login has no other port to offer.
                if (e.kind == OnvifException.Kind.Unauthorized || e.kind == OnvifException.Kind.Fault) return null
            }
        }
        return null
    }

    companion object {
        val DEFAULT_PORTS = OnvifDevice.COMMON_PORTS
    }
}

/** ONVIF PTZ service calls (ContinuousMove, Stop, GetPresets, GotoPreset) for one media profile. */
class OnvifPtz(
    private val device: OnvifDevice,
    private val ptzUrl: String,
    private val profileToken: String,
) : PtzController {
    private val token get() = "<tptz:ProfileToken>${escape(profileToken)}</tptz:ProfileToken>"

    override suspend fun move(pan: Float, tilt: Float, zoom: Float) {
        val velocity = buildString {
            if (pan != 0f || tilt != 0f) append("<tt:PanTilt x=\"${speed(pan)}\" y=\"${speed(tilt)}\"/>")
            if (zoom != 0f) append("<tt:Zoom x=\"${speed(zoom)}\"/>")
        }
        if (velocity.isEmpty()) return stop()
        device.soap.call(ptzUrl, "<tptz:ContinuousMove>$token<tptz:Velocity>$velocity</tptz:Velocity></tptz:ContinuousMove>")
    }

    override suspend fun stop() {
        device.soap.call(ptzUrl, "<tptz:Stop>$token<tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>true</tptz:Zoom></tptz:Stop>")
    }

    override suspend fun presets(): List<PtzPreset> =
        PtzParsers.presets(device.soap.call(ptzUrl, "<tptz:GetPresets>$token</tptz:GetPresets>"))

    override suspend fun gotoPreset(token: String) {
        device.soap.call(
            ptzUrl,
            "<tptz:GotoPreset>${this.token}<tptz:PresetToken>${escape(token)}</tptz:PresetToken></tptz:GotoPreset>",
        )
    }

    companion object {
        internal fun speed(value: Float): String = "%.2f".format(java.util.Locale.ROOT, value.coerceIn(-1f, 1f))

        private fun escape(value: String): String = value
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")
    }
}

object PtzParsers {
    fun presets(body: org.w3c.dom.Element): List<PtzPreset> {
        val result = mutableListOf<PtzPreset>()
        val nodes = body.getElementsByTagNameNS("*", "Preset")
        for (i in 0 until nodes.length) {
            val preset = nodes.item(i) as org.w3c.dom.Element
            val token = preset.getAttribute("token").takeIf { it.isNotBlank() } ?: continue
            val nameNodes = preset.getElementsByTagNameNS("*", "Name")
            val name = if (nameNodes.length > 0) nameNodes.item(0).textContent.orEmpty().trim() else ""
            result += PtzPreset(token, name)
        }
        return result
    }
}
