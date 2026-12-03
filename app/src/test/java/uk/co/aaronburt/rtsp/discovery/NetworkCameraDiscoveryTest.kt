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
            val result = discovery.lookUpStreams(DiscoveredCamera("127.0.0.1", onvifUrl = camera.url), "", "")
            assertEquals(StreamLookup.NeedsCredentials, result)
        }
    }

    @Test
    fun wrongPasswordIsReported() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val result = discovery.lookUpStreams(DiscoveredCamera("127.0.0.1", onvifUrl = camera.url), "admin", "nope")
            assertTrue(result is StreamLookup.Failed)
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
