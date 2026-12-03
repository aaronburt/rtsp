package uk.co.aaronburt.rtsp.discovery

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.discovery.onvif.FakeOnvifCamera

class NetworkCameraDiscoveryTest {
    private val network = object : LocalNetwork {
        override fun localAddress(): LocalAddress? = null
        override suspend fun <T> withMulticastLock(block: suspend () -> T): T = block()
    }
    private val discovery = NetworkCameraDiscovery(network)

    @Test
    fun onvifCameraGivesItsMainAndSubStreams() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val result = discovery.lookUpStreams(DiscoveredCamera("127.0.0.1", onvifUrl = camera.url), "admin", "secret")
            assertEquals(
                StreamLookup.Found(
                    DiscoveredStreams(
                        mainUrl = "rtsp://127.0.0.1:554/Streaming/Channels/101",
                        subUrl = "rtsp://127.0.0.1:554/Streaming/Channels/102",
                        name = "HIKVISION DS-2CD2143G2-I",
                    ),
                ),
                result,
            )
        }
    }

    @Test
    fun onvifCameraWithoutCredentialsAsksForThem() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val found = DiscoveredCamera("127.0.0.1", brand = CameraBrand.Hikvision, onvifUrl = camera.url)
            val result = discovery.lookUpStreams(found, "", "") as StreamLookup.NeedsCredentials
            // The brand's usual address is filled in meanwhile, so the URL box is never left empty.
            assertEquals("rtsp://127.0.0.1/Streaming/Channels/101", result.guess.mainUrl)
            assertEquals("rtsp://127.0.0.1/Streaming/Channels/102", result.guess.subUrl)
        }
    }

    @Test
    fun wrongPasswordIsReported() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val result = discovery.lookUpStreams(DiscoveredCamera("127.0.0.1", onvifUrl = camera.url), "admin", "nope")
                as StreamLookup.Found
            assertEquals("rtsp://127.0.0.1/", result.streams.mainUrl)
            assertTrue(result.note!!.contains("rejected"))
        }
    }

    @Test
    fun rtspOnlyCameraGetsItsBrandPaths() = runBlocking {
        // Nothing answers ONVIF on 127.0.0.2:80, so the brand's usual paths are suggested.
        val camera = DiscoveredCamera("127.0.0.2", brand = CameraBrand.Reolink, rtspPort = 8554)
        val result = discovery.lookUpStreams(camera, "admin", "secret") as StreamLookup.Found
        assertEquals("rtsp://127.0.0.2:8554/h264Preview_01_main", result.streams.mainUrl)
        assertEquals("rtsp://127.0.0.2:8554/h264Preview_01_sub", result.streams.subUrl)
        assertEquals("Reolink", result.streams.name)
    }

    @Test
    fun unexpectedOnvifErrorsStillFillInAnAddress() = runBlocking {
        val broken = NetworkCameraDiscovery(network, onvifDevice = { _, _ -> throw IllegalStateException("parser quirk") })
        val camera = DiscoveredCamera("10.0.0.9", brand = CameraBrand.Tapo, onvifUrl = "http://10.0.0.9:2020/onvif/device_service")
        val result = broken.lookUpStreams(camera, "admin", "secret") as StreamLookup.Found
        assertEquals("rtsp://10.0.0.9/stream1", result.streams.mainUrl)
        assertEquals("rtsp://10.0.0.9/stream2", result.streams.subUrl)
        assertTrue(result.note!!.contains("parser quirk"))
    }

    @Test
    fun onvifCameraThatStopsAnsweringStillFillsInAnAddress() = runBlocking {
        val camera = DiscoveredCamera("127.0.0.1", onvifUrl = "http://127.0.0.1:1/onvif/device_service")
        val result = discovery.lookUpStreams(camera, "admin", "secret") as StreamLookup.Found
        assertEquals("rtsp://127.0.0.1/", result.streams.mainUrl)
        assertTrue(result.note != null)
    }

    @Test
    fun scanWithoutWifiFails() = runBlocking {
        val error = runCatching { discovery.scan().collect {} }.exceptionOrNull()
        assertTrue(error is NoLocalNetworkException)
    }

    @Test
    fun mergingKeepsTheOnvifDetailsAndThePort() {
        val onvif = DiscoveredCamera("10.0.0.2", name = "Porch", onvifUrl = "http://10.0.0.2/onvif/device_service")
        val rtsp = DiscoveredCamera("10.0.0.2", rtspPort = 554)
        assertEquals(onvif.copy(rtspPort = 554), rtsp.mergedWith(onvif))
        assertEquals(onvif.copy(rtspPort = 554), onvif.mergedWith(rtsp))
    }
}
