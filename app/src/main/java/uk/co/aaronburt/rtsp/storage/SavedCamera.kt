package uk.co.aaronburt.rtsp.storage

import uk.co.aaronburt.rtsp.playback.RecorderType

enum class CameraTransport { Auto, Tcp, Udp }

enum class StreamKind { Main, Sub }

data class SavedCamera(
    val id: String,
    val name: String,
    val mainUrl: String,
    val subUrl: String? = null,
    val username: String = "",
    val password: String = "",
    val transport: CameraTransport = CameraTransport.Tcp,
    val latencyMs: Int = 200,
    val autoReconnect: Boolean = true,
    val startMuted: Boolean = true,
    val favourite: Boolean = false,
    val createdAt: Long = 0,
    val recorderType: RecorderType = RecorderType.Auto,
    val recorderChannel: Int? = null,
    val recorderPort: Int? = null,
    val sortOrder: Int = 0,
    val remoteUrl: String? = null,
    val remoteSubUrl: String? = null,
    val useRemote: Boolean = false,
) {
    private val isRemote: Boolean get() = useRemote && !remoteUrl.isNullOrBlank()
    private val activeSubUrl: String? get() = if (isRemote) remoteSubUrl else subUrl
    val hasSubStream: Boolean get() = !activeSubUrl.isNullOrBlank()

    fun streamUrl(kind: StreamKind): String {
        val main = if (isRemote) remoteUrl ?: mainUrl else mainUrl
        val base = if (kind == StreamKind.Sub) activeSubUrl?.takeIf { it.isNotBlank() } ?: main else main
        return if (isRemote && splitUrlCredentials(base).username != null) base else injectUrlCredentials(base, username, password)
    }

    override fun toString(): String =
        "SavedCamera(id=$id, name=$name, transport=$transport, hasPassword=${password.isNotEmpty()})"
}
