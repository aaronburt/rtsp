package uk.co.aaronburt.rtsp.data

import uk.co.aaronburt.rtsp.playback.RecorderType

enum class Transport { Auto, Tcp, Udp }
enum class CameraConnectionStatus { Unknown, Checking, Online, Offline }

data class Camera(
    val id: String,
    val name: String,
    val url: String,
    val subUrl: String? = null,
    val username: String = "",
    val password: String = "",
    val transport: Transport = Transport.Tcp,
    val latencyMs: Int = 200,
    val autoReconnect: Boolean = true,
    val startMuted: Boolean = true,
    val favourite: Boolean = false,
    val online: Boolean = true,
    val offlineSince: String? = null,
    val lastFrameAt: String? = null,
    val connectionStatus: CameraConnectionStatus = if (online) CameraConnectionStatus.Online else CameraConnectionStatus.Offline,
    val connectionError: String? = null,
    /** How recordings are played back; see [RecorderType]. */
    val recorderType: RecorderType = RecorderType.Auto,
    /** The recorder channel (1-based) when it cannot be read from [url]. */
    val recorderChannel: Int? = null,
    /** The recorder's playback port when it is not the brand's default. */
    val recorderPort: Int? = null,
    val remoteUrl: String? = null,
    val remoteSubUrl: String? = null,
    val useRemote: Boolean = false,
) {
    val isRemote: Boolean get() = useRemote && !remoteUrl.isNullOrBlank()
    val activeUrl: String get() = if (isRemote) remoteUrl ?: url else url
    val activeSubUrl: String? get() = if (isRemote) remoteSubUrl else subUrl
}
