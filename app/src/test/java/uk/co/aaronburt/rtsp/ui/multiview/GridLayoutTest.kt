package uk.co.aaronburt.rtsp.ui.multiview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridLayoutTest {
    @Test fun nineShowsThreeByThree() {
        assertEquals(3, GridLayout.Nine.columns)
        assertEquals(3, GridLayout.Nine.rows)
    }

    @Test fun onlyNineForcesSubStreams() {
        assertFalse(GridLayout.Nine.allowsMainStream)
        GridLayout.entries.filter { it != GridLayout.Nine }.forEach { assertTrue(it.allowsMainStream) }
    }

    @Test fun existingLayoutsKeepTheirSavedPositions() {
        assertEquals(listOf("Single", "Quad", "Six", "Nine"), GridLayout.entries.map { it.name })
    }
}
