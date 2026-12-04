package uk.co.aaronburt.rtsp.cast

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import uk.co.aaronburt.rtsp.player.StreamQuality

sealed interface CastState {
    data object Idle : CastState

    /** The camera and device being cast. [connected] turns true once the device has accepted the stream. */
    data class Active(
        val cameraId: String,
        val cameraName: String,
        val device: CastDevice,
        val connected: Boolean,
    ) : CastState

    data class Failed(val cameraId: String, val message: String) : CastState
}

/** Casts one camera at a time to a TV. */
interface CastController {
    val state: StateFlow<CastState>

    /** Devices on the local network that can be cast to, growing as they answer, while collected. */
    fun devices(): Flow<List<CastDevice>>

    fun start(cameraId: String, cameraName: String, quality: StreamQuality, device: CastDevice)

    fun stop()

    /** Clears a [CastState.Failed] once it has been shown. */
    fun dismissError()
}

object NoCasting : CastController {
    private val idle = MutableStateFlow<CastState>(CastState.Idle)
    override val state: StateFlow<CastState> = idle.asStateFlow()
    override fun devices(): Flow<List<CastDevice>> = emptyFlow()
    override fun start(cameraId: String, cameraName: String, quality: StreamQuality, device: CastDevice) = Unit
    override fun stop() = Unit
    override fun dismissError() = Unit
}
