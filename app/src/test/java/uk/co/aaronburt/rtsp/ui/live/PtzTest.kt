package uk.co.aaronburt.rtsp.ui.live

import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.FakeCameraRepository
import uk.co.aaronburt.rtsp.ptz.NoPtz
import uk.co.aaronburt.rtsp.ptz.PtzConnector
import uk.co.aaronburt.rtsp.ptz.PtzController
import uk.co.aaronburt.rtsp.ptz.PtzPreset

@OptIn(ExperimentalCoroutinesApi::class)
class PtzTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private val camera = Camera(id = "cam", name = "Drive", url = "rtsp://10.0.0.5/live")

    private class FakePtz(private val failMoves: Boolean = false) : PtzController {
        val commands = mutableListOf<String>()
        override suspend fun move(pan: Float, tilt: Float, zoom: Float) {
            if (failMoves) throw IllegalStateException("Busy")
            commands += "move $pan $tilt $zoom"
        }
        override suspend fun stop() { commands += "stop" }
        override suspend fun presets() = listOf(PtzPreset("1", "Gate"))
        override suspend fun gotoPreset(token: String) { commands += "preset $token" }
    }

    private fun viewModel(connector: PtzConnector) =
        LiveViewModel("cam", FakeCameraRepository(listOf(camera)), ptzConnector = connector)

    @Test
    fun showsPtzAndSendsCommandsInOrder() = runTest(dispatcher) {
        val ptz = FakePtz()
        val vm = viewModel { ptz }
        advanceUntilIdle()
        assertTrue(vm.state.value.ptzAvailable)
        assertEquals(listOf("Gate"), vm.state.value.ptzPresets.map { it.label })
        vm.ptzMove(0.5f, 0f)
        advanceUntilIdle()
        vm.ptzStop()
        advanceUntilIdle()
        vm.ptzGotoPreset("1")
        advanceUntilIdle()
        assertEquals(listOf("move 0.5 0.0 0.0", "stop", "preset 1"), ptz.commands)
    }

    @Test
    fun onlyTheNewestQueuedCommandIsSent() = runTest(dispatcher) {
        val ptz = FakePtz()
        val vm = viewModel { ptz }
        advanceUntilIdle()
        vm.ptzMove(0.1f, 0f)
        vm.ptzMove(0.2f, 0f)
        vm.ptzStop()
        advanceUntilIdle()
        // The first move may already be on its way; the one replaced before sending never is.
        assertEquals("stop", ptz.commands.last())
        assertFalse("move 0.2 0.0 0.0" in ptz.commands)
    }

    @Test
    fun camerasWithoutPtzHideThePanel() = runTest(dispatcher) {
        val vm = viewModel(NoPtz)
        advanceUntilIdle()
        assertFalse(vm.state.value.ptzAvailable)
        vm.ptzMove(1f, 0f)
        advanceUntilIdle()
    }

    @Test
    fun failedCommandsShowAnError() = runTest(dispatcher) {
        val vm = viewModel { FakePtz(failMoves = true) }
        advanceUntilIdle()
        vm.ptzMove(1f, 0f)
        advanceUntilIdle()
        assertEquals("Busy", vm.state.value.ptzError)
        vm.ptzStop()
        advanceUntilIdle()
        assertEquals(null, vm.state.value.ptzError)
    }

    @Test
    fun joystickMapsTouchesToSpeeds() {
        assertEquals(0f to 0f, joystickSpeeds(Offset(50f, 50f), 100f))
        assertEquals(1f to 0f, joystickSpeeds(Offset(100f, 50f), 100f))
        assertEquals(0f to 1f, joystickSpeeds(Offset(50f, 0f), 100f))
        assertEquals(-0.5f to 0f, joystickSpeeds(Offset(25f, 50f), 100f))
        // Outside the pad is clamped to the edge.
        assertEquals(0f to -1f, joystickSpeeds(Offset(50f, 400f), 100f))
    }
}
