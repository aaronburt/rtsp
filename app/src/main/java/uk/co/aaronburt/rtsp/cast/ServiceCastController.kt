package uk.co.aaronburt.rtsp.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.scan
import uk.co.aaronburt.rtsp.discovery.LocalNetwork
import uk.co.aaronburt.rtsp.player.StreamQuality

private const val DLNA_SEARCH_INTERVAL_MS = 10_000L

/** What [CastService] should cast next: one camera, or the multiview [grid] when it is set. */
data class CastRequest(
    val cameraId: String,
    val cameraName: String,
    val quality: StreamQuality,
    val device: CastDevice,
    val grid: CastGrid? = null,
)

/**
 * Keeps the casting state for the app and hands the work to [CastService], which holds the camera stream
 * and serves it to the TV while the app is in the background.
 */
class ServiceCastController(
    private val network: LocalNetwork,
    private val chromecasts: () -> Flow<CastDevice.Chromecast>,
    private val dlna: DlnaDiscovery = DlnaDiscovery(),
    private val startService: () -> Unit,
    private val stopService: () -> Unit,
) : CastController {
    private val mutableState = MutableStateFlow<CastState>(CastState.Idle)
    override val state: StateFlow<CastState> = mutableState.asStateFlow()

    /** Set by [start], taken by the service. */
    @Volatile
    internal var request: CastRequest? = null

    internal fun update(state: CastState) {
        mutableState.value = state
    }

    override fun devices(): Flow<List<CastDevice>> {
        val repeatedDlna = flow {
            while (true) {
                emitAll(dlna.search().catch { })
                delay(DLNA_SEARCH_INTERVAL_MS)
            }
        }
        val found = merge(chromecasts().catch { }, repeatedDlna)
            .scan(emptyList<CastDevice>()) { list, device -> if (list.any { it.id == device.id }) list else list + device }
        return flow { network.withMulticastLock { emitAll(found) } }.flowOn(Dispatchers.IO)
    }

    override fun start(cameraId: String, cameraName: String, quality: StreamQuality, device: CastDevice) {
        request = CastRequest(cameraId, cameraName, quality, device)
        mutableState.value = CastState.Active(cameraId, cameraName, device, connected = false)
        startService()
    }

    override fun startGrid(grid: CastGrid, title: String, quality: StreamQuality, device: CastDevice) {
        request = CastRequest(MULTIVIEW_CAST_ID, title, quality, device, grid)
        mutableState.value = CastState.Active(MULTIVIEW_CAST_ID, title, device, connected = false)
        startService()
    }

    override fun stop() {
        request = null
        if (mutableState.value is CastState.Active) mutableState.value = CastState.Idle
        stopService()
    }

    override fun dismissError() {
        if (mutableState.value is CastState.Failed) mutableState.value = CastState.Idle
    }
}
