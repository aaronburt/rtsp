package uk.co.aaronburt.rtsp.shortcuts

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera

class CameraShortcutsTest {
    private fun camera(id: String, favourite: Boolean = false) =
        Camera(id = id, name = "Cam $id", url = "rtsp://host/$id", favourite = favourite)

    @Test
    fun favouritesComeFirstThenTheListOrder() {
        val cameras = listOf(camera("a"), camera("b", true), camera("c"), camera("d", true), camera("e"))
        assertEquals(listOf("b", "d", "a", "c"), shortcutCameras(cameras).map { it.cameraId })
    }

    @Test
    fun takesAtMostTheRequestedNumber() {
        val cameras = (1..9).map { camera("c$it") }
        assertEquals(1, shortcutCameras(cameras, max = 1).size)
        assertEquals(MAX_CAMERA_SHORTCUTS, shortcutCameras(cameras).size)
    }

    @Test
    fun keepsTheCameraName() {
        assertEquals(CameraShortcut("a", "Cam a"), shortcutCameras(listOf(camera("a"))).single())
    }
}
