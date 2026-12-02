package uk.co.aaronburt.rtsp

/** The intent that opens a camera's live view, sent by the home screen widget. */
object OpenCamera {
    const val ACTION = "uk.co.aaronburt.rtsp.action.OPEN_CAMERA"
    const val EXTRA_CAMERA_ID = "uk.co.aaronburt.rtsp.extra.CAMERA_ID"
    const val EXTRA_TOKEN = "uk.co.aaronburt.rtsp.extra.TOKEN"

    /**
     * The camera to open for an incoming intent, or null if it is not an open-camera request. MainActivity
     * is exported, so a request only counts when it carries this install's secret [expectedToken], which
     * only the widget's own PendingIntents hold.
     */
    fun cameraIdFrom(action: String?, cameraId: String?, token: String?, expectedToken: String): String? {
        if (action != ACTION || token.isNullOrEmpty() || token != expectedToken) return null
        return cameraId?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** Each request is distinct, so opening the same camera twice navigates twice. */
data class OpenCameraRequest(val cameraId: String, val serial: Long)
