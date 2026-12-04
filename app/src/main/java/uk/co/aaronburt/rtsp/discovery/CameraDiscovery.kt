package uk.co.aaronburt.rtsp.discovery

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifCredentials
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifDevice
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifException
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifParsers
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifProbeMatch
import uk.co.aaronburt.rtsp.discovery.onvif.WsDiscoveryClient
import uk.co.aaronburt.rtsp.discovery.onvif.WsDiscoveryReply

/**
 * A camera found on the local network. The same host can be reported by both ONVIF and the port scan,
 * so the form merges reports with [mergedWith].
 */
data class DiscoveredCamera(
    val host: String,
    /** The name the camera gives itself in its ONVIF scopes. */
    val name: String? = null,
    val brand: CameraBrand? = null,
    /** The ONVIF device service URL, when the camera answered WS-Discovery. */
    val onvifUrl: String? = null,
    /** The port an RTSP server answered on, when the port scan found it. */
    val rtspPort: Int? = null,
) {
    val title: String get() = name ?: brand?.label ?: host
    val supportsOnvif: Boolean get() = onvifUrl != null

    fun mergedWith(other: DiscoveredCamera): DiscoveredCamera = copy(
        name = name ?: other.name,
        brand = brand ?: other.brand,
        onvifUrl = onvifUrl ?: other.onvifUrl,
        rtspPort = rtspPort ?: other.rtspPort,
    )
}

data class DiscoveredStreams(val mainUrl: String, val subUrl: String?, val name: String?)

sealed interface StreamLookup {
    /**
     * Stream URLs to fill in. [note] is set when they are a guess from the brand's usual paths because
     * ONVIF could not be used, and says why.
     */
    data class Found(val streams: DiscoveredStreams, val note: String? = null) : StreamLookup

    /**
     * The camera needs a username and password before it will list its streams. [guess] is filled in
     * meanwhile, so the form is never left empty.
     */
    data class NeedsCredentials(val guess: DiscoveredStreams) : StreamLookup

    data class Failed(val reason: String) : StreamLookup
}

class NoLocalNetworkException : Exception("Connect to the Wi-Fi network your cameras are on, then scan again.")

interface CameraDiscovery {
    /** Emits cameras as they are found. Only runs while collected, so nothing scans in the background. */
    fun scan(): Flow<DiscoveredCamera>

    /** Works out [camera]'s main and sub stream URLs, using ONVIF where it can. */
    suspend fun lookUpStreams(camera: DiscoveredCamera, username: String, password: String): StreamLookup
}

object NoCameraDiscovery : CameraDiscovery {
    override fun scan(): Flow<DiscoveredCamera> = emptyFlow()
    override suspend fun lookUpStreams(camera: DiscoveredCamera, username: String, password: String): StreamLookup =
        StreamLookup.Failed("Camera discovery is unavailable")
}

/** The parts of the platform discovery needs: the Wi-Fi address and, on Android, a multicast lock. */
interface LocalNetwork {
    /** The IPv4 address on Wi-Fi or Ethernet, or null when the device is on neither. */
    fun localAddress(): LocalAddress?

    suspend fun <T> withMulticastLock(block: suspend () -> T): T
}

/**
 * Finds cameras in two ways at once: ONVIF WS-Discovery, which most branded cameras answer, and a scan
 * of the local subnet for RTSP servers, for cameras without ONVIF or networks that drop multicast.
 */
class NetworkCameraDiscovery(
    private val network: LocalNetwork,
    private val wsDiscovery: WsDiscoveryClient = WsDiscoveryClient(),
    private val portScanner: RtspPortScanner = RtspPortScanner(),
    private val onvifDevice: (url: String, credentials: OnvifCredentials?) -> OnvifDevice = { url, credentials ->
        OnvifDevice(url, credentials)
    },
) : CameraDiscovery {

    override fun scan(): Flow<DiscoveredCamera> = channelFlow {
        val local = network.localAddress()
        AppLog.i("Discovery", "Scan started, local address ${local?.address ?: "none"}/${local?.prefixLength ?: 0}")
        if (local == null) throw NoLocalNetworkException()
        network.withMulticastLock {
            coroutineScope {
                launch {
                    // A phone whose Wi-Fi drops multicast still gets results from the port scan.
                    runCatching { wsDiscovery.probe().collect { send(it.toCamera()) } }
                        .onFailure {
                            if (it is CancellationException) throw it
                            AppLog.w("Discovery", "WS-Discovery failed", it)
                        }
                }
                launch {
                    portScanner.scan(Subnet.hostsAround(local)).collect {
                        AppLog.i("Discovery", "RTSP server at ${it.host}:${it.port} server=${it.server.orEmpty()}")
                        send(it.toCamera())
                    }
                }
            }
        }
    }

    override suspend fun lookUpStreams(camera: DiscoveredCamera, username: String, password: String): StreamLookup {
        val credentials = OnvifCredentials(username.trim(), password)
        val guess = guessedStreams(camera)
        AppLog.i("Discovery", "Looking up streams for ${camera.host} (brand=${camera.brand}, onvif=${camera.onvifUrl ?: "unknown"}, credentials=${if (credentials.isBlank) "none" else "given"})")
        // A camera found only by the port scan may still speak ONVIF on one of the usual ports.
        val onvifUrls = camera.onvifUrl?.let(::listOf) ?: candidatePorts(camera).map { OnvifDevice.defaultDeviceUrl(camera.host, it) }
        return try {
            var lastError: OnvifException? = null
            for (url in onvifUrls) {
                try {
                    return StreamLookup.Found(onvifStreams(url, credentials, camera))
                } catch (e: OnvifException) {
                    // A closed port or a web server that is not ONVIF: try the next port.
                    val notOnvif = e.kind == OnvifException.Kind.Network || e.kind == OnvifException.Kind.BadResponse
                    if (camera.onvifUrl != null || !notOnvif) throw e
                    lastError = e
                }
            }
            throw lastError ?: OnvifException("No ONVIF service found", OnvifException.Kind.Network)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OnvifException) {
            AppLog.w("Discovery", "ONVIF lookup for ${camera.host} failed: ${e.kind} ${e.message}")
            when {
                e.kind == OnvifException.Kind.Unauthorized && credentials.isBlank -> StreamLookup.NeedsCredentials(guess)
                e.kind == OnvifException.Kind.Unauthorized -> StreamLookup.Found(guess, rejectedMessage(camera))
                camera.onvifUrl == null -> StreamLookup.Found(guess)
                else -> StreamLookup.Found(guess, "Could not read the camera's streams over ONVIF (${e.message}), so its usual stream address was filled in instead.")
            }
        } catch (e: Exception) {
            // Anything else (an odd response, a platform quirk) still leaves the form with an address to edit.
            val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            StreamLookup.Found(guess, "Could not read the camera's streams over ONVIF ($detail), so its usual stream address was filled in instead.")
        }
    }

    /** Tapo cameras serve ONVIF on 2020, so try that first for them. */
    private fun candidatePorts(camera: DiscoveredCamera): List<Int> =
        if (camera.brand == CameraBrand.Tapo) listOf(2020) + (OnvifDevice.COMMON_PORTS - 2020) else OnvifDevice.COMMON_PORTS

    private fun rejectedMessage(camera: DiscoveredCamera): String {
        val tapo = camera.brand == CameraBrand.Tapo || camera.onvifUrl?.contains(":2020/") == true
        return if (tapo) {
            "The camera rejected that username or password. Tapo cameras need the Camera Account from Advanced " +
                "settings in the Tapo app, not your TP-Link login. Its usual stream address was filled in instead."
        } else {
            "The camera rejected that username or password, so its usual stream address was filled in instead."
        }
    }

    private suspend fun onvifStreams(url: String, credentials: OnvifCredentials, camera: DiscoveredCamera): DiscoveredStreams {
        val device = onvifDevice(url, credentials)
        device.syncClock()
        val profiles = device.profiles()
        val (main, sub) = OnvifParsers.chooseStreams(profiles)
            ?: throw OnvifException("Camera has no media profiles", OnvifException.Kind.BadResponse)
        val mainUrl = device.streamUri(main.token)
        val subUrl = sub?.let { runCatching { device.streamUri(it.token) }.getOrNull() }?.takeIf { it != mainUrl }
        val name = camera.name ?: runCatching { device.deviceInformation().displayName }.getOrNull()?.takeIf { it.isNotBlank() }
        return DiscoveredStreams(mainUrl, subUrl, name)
    }

    /** Builds URLs from the brand's usual paths, or a bare address the user can finish themselves. */
    private fun guessedStreams(camera: DiscoveredCamera): DiscoveredStreams {
        val port = camera.rtspPort ?: 554
        val base = if (port == 554) "rtsp://${camera.host}" else "rtsp://${camera.host}:$port"
        val brand = camera.brand
        return DiscoveredStreams(
            mainUrl = base + (brand?.mainPath ?: "/"),
            subUrl = brand?.subPath?.let { base + it },
            name = camera.name ?: brand?.label,
        )
    }
}

internal fun WsDiscoveryReply.toCamera(): DiscoveredCamera {
    val url = match.deviceUrl(sourceHost)
    val host = url?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: sourceHost
    return DiscoveredCamera(
        host = host,
        name = match.name,
        // Tapo cameras call themselves "TP-IPC" or nothing useful, but always serve ONVIF on port 2020.
        brand = match.brandHint() ?: CameraBrand.Tapo.takeIf { url?.let { runCatching { java.net.URI(it).port }.getOrNull() } == 2020 },
        onvifUrl = url,
    )
}

private fun OnvifProbeMatch.brandHint(): CameraBrand? = CameraBrand.detect(manufacturer, hardware, name, *scopes.toTypedArray())

internal fun RtspEndpoint.toCamera(): DiscoveredCamera =
    DiscoveredCamera(host = host, brand = CameraBrand.detect(server), rtspPort = port)
