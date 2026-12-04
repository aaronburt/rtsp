package uk.co.aaronburt.rtsp.ui.cameras

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.co.aaronburt.rtsp.data.sampleCameras

class VisibleCamerasTest {
    private val cameras = sampleCameras()

    @Test
    fun keepsTheSavedOrder() {
        val result = visibleCameras(cameras, CameraFilter.All, "")
        assertEquals(cameras.map { it.id }, result.map { it.id })
    }

    @Test
    fun aReorderUnderAFilterKeepsHiddenCamerasInPlace() {
        val all = listOf("a", "b", "c", "d", "e")
        // Only b and d were shown, and d was dragged before b: they swap places and the rest stay put.
        assertEquals(listOf("a", "d", "c", "b", "e"), mergeVisibleOrder(all, listOf("d", "b")))
    }

    @Test
    fun aReorderOfEverythingIsTakenAsIs() {
        assertEquals(listOf("c", "a", "b"), mergeVisibleOrder(listOf("a", "b", "c"), listOf("c", "a", "b")))
    }

    @Test
    fun unknownIdsInAReorderAreIgnored() {
        assertEquals(listOf("b", "a"), mergeVisibleOrder(listOf("a", "b"), listOf("b", "gone", "a")))
    }

    @Test
    fun filtersOffline() {
        val result = visibleCameras(cameras, CameraFilter.Offline, "")
        assertEquals(listOf("back-gate"), result.map { it.id })
    }

    @Test
    fun filtersFavourites() {
        val result = visibleCameras(cameras, CameraFilter.Favourites, "")
        assertEquals(setOf("front-door", "driveway"), result.map { it.id }.toSet())
    }

    @Test
    fun searchesByNameIgnoringCase() {
        val result = visibleCameras(cameras, CameraFilter.All, "  GAR ")
        assertEquals(setOf("garden", "garage"), result.map { it.id }.toSet())
    }

    @Test
    fun combinesFilterAndSearch() {
        val result = visibleCameras(cameras, CameraFilter.Favourites, "door")
        assertEquals(listOf("front-door"), result.map { it.id })
    }
}
