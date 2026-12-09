package uk.co.aaronburt.rtsp.ui.live

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.FakeCameraRepository
import uk.co.aaronburt.rtsp.player.StreamQuality

@OptIn(ExperimentalCoroutinesApi::class)
class LiveNavigationTest {
    @Before fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun neighboursWrapRoundTheList() {
        val ids = listOf("a", "b", "c")
        assertEquals("c" to "b", neighbours(ids, "a"))
        assertEquals("a" to "c", neighbours(ids, "b"))
        assertEquals("b" to "a", neighbours(ids, "c"))
    }

    @Test
    fun aSingleOrMissingCameraHasNoNeighbours() {
        assertEquals(null to null, neighbours(listOf("a"), "a"))
        assertEquals(null to null, neighbours(listOf("a", "b"), "x"))
    }

    @Test
    fun swipeLeftGoesToTheNextCamera() {
        assertEquals(SwipeDirection.Next, swipeDirection(dx = -200f, dy = 10f, minDistance = 100f))
        assertEquals(SwipeDirection.Previous, swipeDirection(dx = 200f, dy = -10f, minDistance = 100f))
    }

    @Test
    fun shortOrMostlyVerticalDragsAreNotSwipes() {
        assertNull(swipeDirection(dx = -60f, dy = 0f, minDistance = 100f))
        assertNull(swipeDirection(dx = -200f, dy = 150f, minDistance = 100f))
    }

    @Test
    fun subStreamOnlyOnMobileDataWithTheSettingOn() {
        assertEquals(StreamQuality.Sub, startingQuality(subStreamOnMobileData = true, onMobileData = true))
        assertEquals(StreamQuality.Main, startingQuality(subStreamOnMobileData = true, onMobileData = false))
        assertEquals(StreamQuality.Main, startingQuality(subStreamOnMobileData = false, onMobileData = true))
    }

    @Test
    fun viewModelKnowsTheCamerasEitherSide() {
        val repository = FakeCameraRepository(
            listOf("a", "b", "c").map { Camera(id = it, name = it, url = "rtsp://h/$it") },
        )
        val state = LiveViewModel("b", repository, initialQuality = StreamQuality.Sub).state.value
        assertEquals("a", state.previousCameraId)
        assertEquals("c", state.nextCameraId)
        assertEquals(StreamQuality.Sub, state.quality)
    }
}
