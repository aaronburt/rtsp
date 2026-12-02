package uk.co.aaronburt.rtsp.widget

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import uk.co.aaronburt.rtsp.data.CameraRepository
import uk.co.aaronburt.rtsp.data.FakeCameraRepository

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetDataTest {
    private class LoadingRepository(val loadedState: MutableStateFlow<Boolean>) :
        CameraRepository by FakeCameraRepository() {
        override val loaded: StateFlow<Boolean> = loadedState
    }

    @Test
    fun anAlreadyLoadedRepositoryIsReadImmediately() = runTest {
        val repository = FakeCameraRepository()
        assertEquals(repository.cameras.value, awaitLoadedCameras(repository))
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun aRepositoryStillLoadingIsWaitedFor() = runTest {
        val loaded = MutableStateFlow(false)
        val repository = LoadingRepository(loaded)
        launch {
            delay(1_000)
            loaded.value = true
        }
        assertEquals(repository.cameras.value, awaitLoadedCameras(repository))
        assertEquals(1_000L, testScheduler.currentTime)
    }

    @Test
    fun aRepositoryThatNeverLoadsIsNotWaitedForForever() = runTest {
        val repository = LoadingRepository(MutableStateFlow(false))
        awaitLoadedCameras(repository)
        assertEquals(true, testScheduler.currentTime <= 3_250L)
    }
}
