package uk.co.aaronburt.rtsp.ui.form

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.FakeCameraRepository
import uk.co.aaronburt.rtsp.discovery.CameraDiscovery
import uk.co.aaronburt.rtsp.discovery.DiscoveredCamera
import uk.co.aaronburt.rtsp.discovery.DiscoveredStreams
import uk.co.aaronburt.rtsp.discovery.NoLocalNetworkException
import uk.co.aaronburt.rtsp.discovery.StreamLookup

@OptIn(ExperimentalCoroutinesApi::class)
class CameraDiscoveryFormTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private class FakeDiscovery(
        private val found: () -> Flow<DiscoveredCamera> = { flow {} },
        private val lookup: (DiscoveredCamera, String, String) -> StreamLookup = { _, _, _ -> StreamLookup.Failed("none") },
    ) : CameraDiscovery {
        val lookups = mutableListOf<Triple<String, String, String>>()
        override fun scan(): Flow<DiscoveredCamera> = found()
        override suspend fun lookUpStreams(camera: DiscoveredCamera, username: String, password: String): StreamLookup {
            lookups += Triple(camera.host, username, password)
            return lookup(camera, username, password)
        }
    }

    private fun form(discovery: CameraDiscovery) =
        CameraFormViewModel(null, FakeCameraRepository(emptyList()), discovery = discovery)

    @Test
    fun scanListsCamerasAsTheyArriveAndMergesTheSameHost() = runTest {
        val channel = Channel<DiscoveredCamera>(Channel.UNLIMITED)
        val vm = form(FakeDiscovery(found = { channel.consumeAsFlow() }))
        vm.scanNetwork()
        runCurrent()
        assertTrue(vm.state.value.discovery.scanning)

        channel.send(DiscoveredCamera("192.168.1.30", rtspPort = 554))
        channel.send(DiscoveredCamera("192.168.1.20", rtspPort = 554))
        channel.send(DiscoveredCamera("192.168.1.30", name = "Porch", onvifUrl = "http://192.168.1.30/onvif/device_service"))
        runCurrent()
        val cameras = vm.state.value.discovery.cameras
        assertEquals(listOf("192.168.1.30", "192.168.1.20"), cameras.map { it.host })
        assertEquals("Porch", cameras.first().title)
        assertEquals(554, cameras.first().rtspPort)

        channel.close()
        runCurrent()
        assertFalse(vm.state.value.discovery.scanning)
        assertTrue(vm.state.value.discovery.scanned)
        assertNull(vm.state.value.discovery.message)
    }

    @Test
    fun emptyScanSaysNothingWasFound() = runTest {
        val vm = form(FakeDiscovery())
        vm.scanNetwork()
        runCurrent()
        assertEquals(CameraFormViewModel.NOTHING_FOUND, vm.state.value.discovery.message)
    }

    @Test
    fun scanOffWifiExplainsWhy() = runTest {
        val vm = form(FakeDiscovery(found = { flow { throw NoLocalNetworkException() } }))
        vm.scanNetwork()
        runCurrent()
        assertEquals(NoLocalNetworkException().message, vm.state.value.discovery.message)
        assertFalse(vm.state.value.discovery.scanning)
    }

    @Test
    fun tappingACameraFillsInTheFormWithTheEnteredCredentials() = runTest {
        val discovery = FakeDiscovery(lookup = { _, _, _ ->
            StreamLookup.Found(DiscoveredStreams("rtsp://192.168.1.30/Streaming/Channels/101", "rtsp://192.168.1.30/Streaming/Channels/102", "Porch"))
        })
        val vm = form(discovery)
        vm.setUsername("admin")
        vm.setPassword("secret")
        vm.useDiscoveredCamera(DiscoveredCamera("192.168.1.30", onvifUrl = "http://192.168.1.30/onvif/device_service"))
        assertEquals("192.168.1.30", vm.state.value.discovery.resolvingHost)
        runCurrent()

        assertEquals(listOf(Triple("192.168.1.30", "admin", "secret")), discovery.lookups)
        val state = vm.state.value
        assertEquals("Porch", state.name)
        assertEquals("rtsp://192.168.1.30/Streaming/Channels/101", state.url)
        assertEquals("rtsp://192.168.1.30/Streaming/Channels/102", state.subUrl)
        assertEquals("192.168.1.30", state.discovery.selectedHost)
        assertNull(state.discovery.resolvingHost)
        assertTrue(vm.save())
    }

    @Test
    fun aNameTheUserTypedIsKept() = runTest {
        val vm = form(FakeDiscovery(lookup = { _, _, _ -> StreamLookup.Found(DiscoveredStreams("rtsp://h/a", null, "Camera")) }))
        vm.setName("Garage")
        vm.useDiscoveredCamera(DiscoveredCamera("h"))
        runCurrent()
        assertEquals("Garage", vm.state.value.name)
        assertEquals("", vm.state.value.subUrl)
    }

    @Test
    fun cameraNeedingCredentialsFillsTheUsualAddressAndAsksForThem() = runTest {
        val guess = DiscoveredStreams("rtsp://h/Streaming/Channels/101", "rtsp://h/Streaming/Channels/102", "Hikvision")
        val vm = form(FakeDiscovery(lookup = { _, _, _ -> StreamLookup.NeedsCredentials(guess) }))
        vm.useDiscoveredCamera(DiscoveredCamera("h", onvifUrl = "http://h/onvif/device_service"))
        runCurrent()
        assertTrue(vm.state.value.discovery.message!!.contains("username and password"))
        assertEquals("rtsp://h/Streaming/Channels/101", vm.state.value.url)
        assertEquals("rtsp://h/Streaming/Channels/102", vm.state.value.subUrl)
        assertEquals("h", vm.state.value.discovery.selectedHost)
    }

    @Test
    fun aGuessedAddressIsFilledInWithItsNote() = runTest {
        val vm = form(FakeDiscovery(lookup = { _, _, _ -> StreamLookup.Found(DiscoveredStreams("rtsp://h/", null, null), "ONVIF failed") }))
        vm.useDiscoveredCamera(DiscoveredCamera("h", onvifUrl = "http://h/onvif/device_service"))
        runCurrent()
        assertEquals("rtsp://h/", vm.state.value.url)
        assertEquals("h", vm.state.value.name)
        assertEquals("ONVIF failed", vm.state.value.discovery.message)
    }
}
