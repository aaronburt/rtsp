package uk.co.aaronburt.rtsp

/** The intent that opens a camera's live view, sent by the home screen widget. */
object OpenCamera {
    const val ACTION = "uk.co.aaronburt.rtsp.action.OPEN_CAMERA"
    const val EXTRA_CAMERA_ID = "uk.co.aaronburt.rtsp.extra.CAMERA_ID"

    /** The camera to open for an incoming intent, or null if the intent is not an open-camera request. */
    fun cameraIdFrom(action: String?, cameraId: String?): String? =
        if (action == ACTION) cameraId?.trim()?.takeIf { it.isNotEmpty() } else null
}

/** Each request is distinct, so opening the same camera twice navigates twice. */
data class OpenCameraRequest(val cameraId: String, val serial: Long)
