package uk.co.aaronburt.rtsp.discovery

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifCredentials
import uk.co.aaronburt.rtsp.discovery.onvif.OnvifDevice
import uk.co.aaronburt.rtsp.discovery.onvif.WsDiscoveryClient
import uk.co.aaronburt.rtsp.fixtures.Fixtures
import uk.co.aaronburt.rtsp.player.ConnectionResult
import uk.co.aaronburt.rtsp.player.Media3ConnectionTester

/**
 * Finds the fake ONVIF camera (tools/rtsp-fixtures/fake_onvif.py), reads its streams the way the add
 * camera form does, and plays what it found. The emulator cannot join the host's multicast group, so the
 * WS-Discovery probe goes to the host directly; everything after that is the app's normal path.
 */
class OnvifFixtureInstrumentedTest {
    private val host get() = Fixtures.host

    /** lookUpStreams never touches the network interface, so this needs nothing real. */
    private val noNetwork = object : LocalNetwork {
        override fun localAddress(): LocalAddress? = null
        override suspend fun <T> withMulticastLock(block: suspend () -> T): T = block()
    }

    private val discovery = NetworkCameraDiscovery(noNetwork)
    private val camera get() = DiscoveredCamera(host = host, name = null, onvifUrl = Fixtures.onvifDeviceUrl)

    @Before fun requireFixture() = Fixtures.assumeFakeDevices()

    @Test fun wsDiscoveryFindsTheCamera() = runBlocking {
        val replies = WsDiscoveryClient(timeoutMs = 3_000, multicastAddress = host, port = Fixtures.WS_DISCOVERY_PORT)
            .probe()
            .toList()

        assertEquals(replies.toString(), 1, replies.size)
        val found = replies.single().toCamera()
        assertEquals(host, found.host)
        assertEquals("Fixture Camera", found.name)
        assertEquals(Fixtures.onvifDeviceUrl, found.onvifUrl)
    }

    @Test fun lookUpStreamsReadsTheMainAndSubStream() = runBlocking {
        val result = discovery.lookUpStreams(camera, Fixtures.USERNAME, Fixtures.PASSWORD)

        // The camera reports its services and streams on 127.0.0.1, so these also check that the app
        // swaps in the address it reached the camera on.
        val expected = DiscoveredStreams(
            mainUrl = "rtsp://$host:18554/camera",
            subUrl = "rtsp://$host:28554/camera",
            name = "Fixture FX-100",
        )
        assertEquals(StreamLookup.Found(expected), result)
    }

    @Test fun aWrongPasswordFillsInTheUsualAddressWithANote() = runBlocking {
        val result = discovery.lookUpStreams(camera, Fixtures.USERNAME, "wrong")

        assertTrue(result.toString(), result is StreamLookup.Found && result.note.orEmpty().contains("rejected"))
    }

    @Test fun noUsernameAsksForCredentials() = runBlocking {
        val result = discovery.lookUpStreams(camera, "", "")

        assertTrue(result.toString(), result is StreamLookup.NeedsCredentials)
    }

    @Test fun theCameraReportsItsPtzService() = runBlocking {
        val device = OnvifDevice(Fixtures.onvifDeviceUrl, OnvifCredentials(Fixtures.USERNAME, Fixtures.PASSWORD))
        device.syncClock()

        assertEquals("http://$host:${Fixtures.ONVIF_PORT}/onvif/ptz_service", device.services().ptz)
        assertTrue(device.profiles().all { it.hasPtz })
    }

    @Test fun theDiscoveredStreamPlays() = runBlocking {
        val found = discovery.lookUpStreams(camera, Fixtures.USERNAME, Fixtures.PASSWORD) as StreamLookup.Found
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val discovered = Camera(
            id = "onvif-fixture",
            name = found.streams.name.orEmpty(),
            url = found.streams.mainUrl,
            subUrl = found.streams.subUrl,
            username = Fixtures.USERNAME,
            password = Fixtures.PASSWORD,
        )

        assertEquals(ConnectionResult.Available, Media3ConnectionTester(context).test(discovered))
    }
}
