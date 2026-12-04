package uk.co.aaronburt.rtsp.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

interface CameraRepository {
    val cameras: StateFlow<List<Camera>>

    /** False until the saved cameras have been read, so a cold start is not mistaken for "no cameras". */
    val loaded: StateFlow<Boolean> get() = AlwaysLoaded

    fun get(id: String): Camera?

    fun save(camera: Camera)

    fun delete(id: String)

    fun setFavourite(id: String, favourite: Boolean)

    /** Saves the camera list order; see [uk.co.aaronburt.rtsp.storage.SavedCameraRepository.reorder]. */
    fun reorder(ids: List<String>)

    fun retry(id: String)

    fun refresh() {}

    fun reportConnection(id: String, online: Boolean) {}

    /**
     * Someone else is about to connect to this camera and will call [reportConnection] with the result,
     * so automatic checks leave it alone until then. Cameras often allow only a few RTSP sessions.
     */
    fun beginExternalCheck(id: String) {}

    /** Gives up a check started with [beginExternalCheck] without a result. */
    fun endExternalCheck(id: String) {}

    fun newId(): String
}

private val AlwaysLoaded: StateFlow<Boolean> = MutableStateFlow(true)
