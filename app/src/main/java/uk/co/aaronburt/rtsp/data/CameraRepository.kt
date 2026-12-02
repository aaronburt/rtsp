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

    fun retry(id: String)

    fun refresh() {}

    fun reportConnection(id: String, online: Boolean) {}

    fun newId(): String
}

private val AlwaysLoaded: StateFlow<Boolean> = MutableStateFlow(true)
