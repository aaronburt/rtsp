package uk.co.aaronburt.rtsp.discovery.onvif

import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uk.co.aaronburt.rtsp.discovery.CameraBrand
import uk.co.aaronburt.rtsp.discovery.DiscoveredCamera
import uk.co.aaronburt.rtsp.discovery.LocalAddress
import uk.co.aaronburt.rtsp.discovery.LocalNetwork
import uk.co.aaronburt.rtsp.discovery.NetworkCameraDiscovery
import uk.co.aaronburt.rtsp.discovery.StreamLookup

/** Cameras that check the WS-Security Created time against local time and refuse reused nonces (#28 follow-up). */
class TapoOnvifTest {
    private val network = object : LocalNetwork {
        override fun localAddress(): LocalAddress? = null
        override suspend fun <T> withMulticastLock(block: suspend () -> T): T = block()
    }

    @Test
    fun tapoStyleCameraAcceptsTheLoginAfterTryingItsLocalTime() = runBlocking {
        FakeOnvifCamera.tapo().use { camera ->
            val device = OnvifDevice(camera.url, OnvifCredentials("tapocam", "camera-account"))
            device.syncClock()
            val (main, sub) = OnvifParsers.chooseStreams(device.profiles())!!
            assertEquals("rtsp://127.0.0.1:554/Streaming/Channels/101", device.streamUri(main.token))
            assertEquals("rtsp://127.0.0.1:554/Streaming/Channels/102", device.streamUri(sub!!.token))
            // The offset that worked is kept, so later calls succeed first time.
            val local = Duration.ofHours(2).minusMinutes(17)
            assertTrue(device.soap.clockOffset.minus(local).abs() < Duration.ofMinutes(1))
        }
    }

    @Test
    fun cameraCheckingUtcWorksFirstTimeWithItsClockOffset() = runBlocking {
        FakeOnvifCamera(tokenClock = FakeOnvifCamera.TokenClock.Utc, clock = { java.time.Instant.now().plusSeconds(3_600) }).use { camera ->
            val device = OnvifDevice(camera.url, OnvifCredentials("admin", "secret"))
            device.syncClock()
            device.profiles()
            // GetSystemDateAndTime, GetCapabilities and GetProfiles, with no refused attempts.
            assertEquals(listOf("GetSystemDateAndTime", "GetCapabilities", "GetProfiles"), camera.requests)
        }
    }

    @Test
    fun digestRetrySendsAFreshNonce() = runBlocking {
        FakeOnvifCamera(requireHttpDigest = true, tokenClock = FakeOnvifCamera.TokenClock.Utc).use { camera ->
            val device = OnvifDevice(camera.url, OnvifCredentials("admin", "secret"))
            device.syncClock()
            assertEquals(2, device.profiles().size)
        }
    }

    @Test
    fun wrongPasswordStillFailsAfterTheAlternatives() = runBlocking {
        FakeOnvifCamera.tapo().use { camera ->
            val device = OnvifDevice(camera.url, OnvifCredentials("tapocam", "wrong"))
            device.syncClock()
            try {
                device.profiles()
                fail("Expected an authentication failure")
            } catch (e: OnvifException) {
                assertEquals(OnvifException.Kind.Unauthorized, e.kind)
            }
            // One attempt per distinct clock, not an endless retry that could lock the account.
            assertEquals(2, camera.requests.count { it == "GetCapabilities" })
        }
    }

    @Test
    fun discoveryFillsInTapoStreamsEvenThoughDeviceInformationIsRestricted() = runBlocking {
        FakeOnvifCamera.tapo().use { camera ->
            val found = DiscoveredCamera("127.0.0.1", name = null, brand = CameraBrand.Tapo, onvifUrl = camera.url)
            val result = NetworkCameraDiscovery(network).lookUpStreams(found, "tapocam", "camera-account") as StreamLookup.Found
            assertEquals("rtsp://127.0.0.1:554/Streaming/Channels/101", result.streams.mainUrl)
            assertEquals(null, result.note)
            assertEquals(null, result.streams.name)
        }
    }

    @Test
    fun rejectedTapoLoginExplainsWhichAccountToUse() = runBlocking {
        FakeOnvifCamera.tapo().use { camera ->
            val found = DiscoveredCamera("127.0.0.1", brand = CameraBrand.Tapo, onvifUrl = camera.url)
            val result = NetworkCameraDiscovery(network).lookUpStreams(found, "me@example.com", "cloud") as StreamLookup.Found
            assertTrue(result.note!!.contains("Camera Account"))
            assertEquals("rtsp://127.0.0.1/stream1", result.streams.mainUrl)
        }
    }

    @Test
    fun everyRequestAsksForItsOwnConnection() = runBlocking {
        // Tapo C510W 1.3.5 refuses every authenticated request after the first on a kept-alive connection.
        FakeOnvifCamera.tapo().use { camera ->
            val device = OnvifDevice(camera.url, OnvifCredentials("tapocam", "camera-account"))
            device.syncClock()
            device.profiles()
            assertTrue(camera.connectionHeaders.isNotEmpty())
            assertTrue(camera.connectionHeaders.all { it.equals("close", ignoreCase = true) })
        }
    }

    @Test
    fun tapoIsRecognisedFromItsScopeName() {
        assertEquals(CameraBrand.Tapo, CameraBrand.detect("onvif://www.onvif.org/name/TP-IPC"))
    }
}
