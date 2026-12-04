package uk.co.aaronburt.rtsp.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GridGeometryTest {
    @Test
    fun cellsFillThePictureLeftToRightThenTopToBottom() {
        assertEquals(PixelRect(0, 0, 958, 538), GridGeometry.cell(0, 2, 2, 1920, 1080, 4))
        assertEquals(PixelRect(962, 0, 958, 538), GridGeometry.cell(1, 2, 2, 1920, 1080, 4))
        assertEquals(PixelRect(0, 542, 958, 538), GridGeometry.cell(2, 2, 2, 1920, 1080, 4))
        assertEquals(PixelRect(962, 542, 958, 538), GridGeometry.cell(3, 2, 2, 1920, 1080, 4))
    }

    @Test
    fun aSingleCellIsTheWholePicture() {
        assertEquals(PixelRect(0, 0, 1280, 720), GridGeometry.cell(0, 1, 1, 1280, 720, 4))
    }

    @Test
    fun cellsOfAThreeByTwoGridStayInsideThePicture() {
        val last = GridGeometry.cell(5, 3, 2, 1920, 1080, 4)
        assertEquals(PixelRect(1282, 542, 637, 538), last)
        assertTrue(last.x + last.width <= 1920 && last.y + last.height <= 1080)
    }

    @Test
    fun aWideVideoIsLetterboxedInASquarerCell() {
        val cell = PixelRect(0, 0, 640, 540)
        assertEquals(PixelRect(0, 90, 640, 360), GridGeometry.fit(cell, 1920, 1080))
    }

    @Test
    fun aNarrowVideoIsPillarboxedInAWiderCell() {
        val cell = PixelRect(100, 0, 960, 540)
        assertEquals(PixelRect(100 + 240, 0, 480, 540), GridGeometry.fit(cell, 640, 720))
    }

    @Test
    fun thePixelRatioCountsTowardsTheShape() {
        val cell = PixelRect(0, 0, 960, 540)
        // 1440 × 1080 with 4:3 pixels shows as 16:9.
        assertEquals(cell, GridGeometry.fit(cell, 1440, 1080, 4f / 3f))
    }

    @Test
    fun anUnknownSizeFillsTheCell() {
        val cell = PixelRect(10, 20, 300, 200)
        assertEquals(cell, GridGeometry.fit(cell, 0, 0))
    }

    @Test
    fun aGridNeedsAtLeastOneCell() {
        assertThrows(IllegalArgumentException::class.java) { CastGrid(emptyList(), 0, 2) }
    }
}
