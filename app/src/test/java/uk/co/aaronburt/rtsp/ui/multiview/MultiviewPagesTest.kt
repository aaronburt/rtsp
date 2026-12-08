package uk.co.aaronburt.rtsp.ui.multiview

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera

class MultiviewPagesTest {
    private val cameras = (1..10).map { Camera(id = "c$it", name = "Cam $it", url = "rtsp://h/$it") }

    @Test
    fun noChoiceShowsEveryCamera() {
        assertEquals(cameras, multiviewCameras(cameras, emptyList()))
    }

    @Test
    fun aChoiceKeepsTheCameraListOrder() {
        assertEquals(listOf("c2", "c5"), multiviewCameras(cameras, listOf("c5", "c2")).map { it.id })
    }

    @Test
    fun aChoiceOfOnlyDeletedCamerasFallsBackToAll() {
        assertEquals(cameras, multiviewCameras(cameras, listOf("gone")))
    }

    @Test
    fun pagesSplitTheCamerasByLayoutCapacity() {
        assertEquals(3, pageCount(10, GridLayout.Quad))
        assertEquals(1, pageCount(0, GridLayout.Quad))
        assertEquals(2, pageCount(10, GridLayout.Nine))
        assertEquals(listOf("c9", "c10"), camerasOnPage(cameras, GridLayout.Quad, 2).map { it.id })
        assertEquals(listOf("c10"), camerasOnPage(cameras, GridLayout.Nine, 1).map { it.id })
    }

    @Test
    fun aPageBeyondTheEndShowsTheLastPage() {
        assertEquals(listOf("c10"), camerasOnPage(cameras, GridLayout.Nine, 7).map { it.id })
    }

    @Test
    fun changingLayoutKeepsTheFirstCameraOnScreen() {
        // Page 2 of 2x2 starts at c9, the last tile of page 0 of 3x3 (c1 to c9).
        assertEquals(0, pageAfterLayoutChange(2, GridLayout.Quad, GridLayout.Nine))
        // Page 1 of 2x2 starts at c5, which is page 4 of 1x1.
        assertEquals(4, pageAfterLayoutChange(1, GridLayout.Quad, GridLayout.Single))
        // Page 1 of 3x3 starts at c10, which is on page 2 of 2x2.
        assertEquals(2, pageAfterLayoutChange(1, GridLayout.Nine, GridLayout.Quad))
    }
}
