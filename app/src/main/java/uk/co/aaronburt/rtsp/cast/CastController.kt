package uk.co.aaronburt.rtsp.cast

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import uk.co.aaronburt.rtsp.player.StreamQuality

/** Stands in for a camera id in [CastState] while the multiview grid is cast. */
const val MULTIVIEW_CAST_ID = "multiview"

/**
 * Cameras cast together as one tiled picture, filled left to right and top to bottom. Unlike a single
 * camera, the phone has to draw and re-encode the grid, so it costs much more battery and CPU.
 */
data class CastGrid(val cameraIds: List<String>, val columns: Int, val rows: Int) {
    init {
        require(columns > 0 && rows > 0) { "empty grid" }
    }
}

sealed interface CastState {
    data object Idle : CastState

    /** The camera (or [MULTIVIEW_CAST_ID]) and device being cast. [connected] turns true once the device has accepted the stream. */
    data class Active(
        val cameraId: String,
        val cameraName: String,
        val device: CastDevice,
        val connected: Boolean,
    ) : CastState

    data class Failed(val cameraId: String, val message: String) : CastState
}

/** Casts one camera, or the multiview grid, at a time to a TV. */
interface CastController {
    val state: StateFlow<CastState>

    /** Devices on the local network that can be cast to, growing as they answer, while collected. */
    fun devices(): Flow<List<CastDevice>>

    fun start(cameraId: String, cameraName: String, quality: StreamQuality, device: CastDevice)

    /** Casts [grid] as one video, named [title] on the TV. */
    fun startGrid(grid: CastGrid, title: String, quality: StreamQuality, device: CastDevice)

    fun stop()

    /** Clears a [CastState.Failed] once it has been shown. */
    fun dismissError()
}

object NoCasting : CastController {
    private val idle = MutableStateFlow<CastState>(CastState.Idle)
    override val state: StateFlow<CastState> = idle.asStateFlow()
    override fun devices(): Flow<List<CastDevice>> = emptyFlow()
    override fun start(cameraId: String, cameraName: String, quality: StreamQuality, device: CastDevice) = Unit
    override fun startGrid(grid: CastGrid, title: String, quality: StreamQuality, device: CastDevice) = Unit
    override fun stop() = Unit
    override fun dismissError() = Unit
}
