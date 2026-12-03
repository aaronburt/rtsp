package uk.co.aaronburt.rtsp.discovery.onvif

import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OnvifDeviceTest {
    @Test
    fun readsProfilesAndStreamUrisWithAPasswordDigest() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val device = OnvifDevice(camera.url, OnvifCredentials("admin", "secret"))
            device.syncClock()
            val profiles = device.profiles()
            assertEquals(listOf("Profile_2", "Profile_1"), profiles.map { it.token })
            val (main, sub) = OnvifParsers.chooseStreams(profiles)!!
            assertEquals("Profile_1", main.token)
            assertTrue(main.hasPtz)
            // The camera reported 0.0.0.0, so the address it answered on is used instead.
            assertEquals("rtsp://127.0.0.1:554/Streaming/Channels/101", device.streamUri(main.token))
            assertEquals("rtsp://127.0.0.1:554/Streaming/Channels/102", device.streamUri(sub!!.token))
            assertEquals("HIKVISION DS-2CD2143G2-I", device.deviceInformation().displayName)
        }
    }

    @Test
    fun servicesKeepTheReachableHostAndExposePtz() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val services = OnvifDevice(camera.url, OnvifCredentials("admin", "secret")).services()
            assertTrue(services.media!!.startsWith("http://127.0.0.1:"))
            assertTrue(services.ptz!!.endsWith("/onvif/PTZ"))
        }
    }

    @Test
    fun wrongPasswordIsReportedAsUnauthorized() = runBlocking {
        FakeOnvifCamera().use { camera ->
            try {
                OnvifDevice(camera.url, OnvifCredentials("admin", "wrong")).profiles()
                fail("Expected an authentication failure")
            } catch (e: OnvifException) {
                assertEquals(OnvifException.Kind.Unauthorized, e.kind)
            }
        }
    }

    @Test
    fun retriesWithHttpDigestWhenTheCameraChallenges() = runBlocking {
        FakeOnvifCamera(requireHttpDigest = true).use { camera ->
            val profiles = OnvifDevice(camera.url, OnvifCredentials("admin", "secret")).profiles()
            assertEquals(2, profiles.size)
        }
    }

    @Test
    fun clockSyncUsesTheCameraTime() = runBlocking {
        FakeOnvifCamera().use { camera ->
            val ourTime = Instant.parse("2026-12-03T10:00:00Z")
            val device = OnvifDevice(camera.url, null, now = { ourTime })
            device.syncClock()
            assertEquals(Duration.ofMinutes(30).plusSeconds(5), device.soap.clockOffset)
        }
    }

    @Test
    fun unreachableCameraIsANetworkError() = runBlocking {
        try {
            OnvifDevice("http://127.0.0.1:1/onvif/device_service", null).profiles()
            fail("Expected a network failure")
        } catch (e: OnvifException) {
            assertEquals(OnvifException.Kind.Network, e.kind)
        }
    }

    @Test
    fun chooseStreamsKeepsCameraOrderWithoutResolutions() {
        val first = OnvifProfile("a", "", null, null, null, false)
        val second = OnvifProfile("b", "", null, null, null, false)
        assertEquals(first to second, OnvifParsers.chooseStreams(listOf(first, second)))
        assertNull(OnvifParsers.chooseStreams(emptyList()))
    }

    @Test
    fun chooseStreamsSkipsAnEqualResolutionForTheSubStream() {
        val main = OnvifProfile("a", "", 1920, 1080, "H264", false)
        val copy = OnvifProfile("b", "", 1920, 1080, "H264", false)
        assertEquals(main to null, OnvifParsers.chooseStreams(listOf(main, copy)))
    }

    @Test
    fun fixStreamHostOnlyReplacesUnusableHosts() {
        assertEquals("rtsp://10.0.0.5:554/a", OnvifDevice.fixStreamHost("rtsp://0.0.0.0:554/a", "10.0.0.5"))
        assertEquals("rtsp://10.0.0.5/a?b=1", OnvifDevice.fixStreamHost("rtsp://127.0.0.1/a?b=1", "10.0.0.5"))
        assertEquals("rtsp://192.168.1.9/a", OnvifDevice.fixStreamHost("rtsp://192.168.1.9/a", "10.0.0.5"))
    }

    @Test
    fun faultsWithoutAnAuthCodeAreOrdinaryFaults() {
        val fault = OnvifXml.parse(
            OnvifSoapClient.envelope(
                "",
                "<s:Fault><s:Code><s:Value>s:Receiver</s:Value></s:Code><s:Reason><s:Text>Action not supported</s:Text></s:Reason></s:Fault>",
            ),
        ).descendant("Fault")!!
        val error = OnvifSoapClient.faultException(fault)
        assertEquals(OnvifException.Kind.Fault, error.kind)
        assertEquals("Action not supported", error.message)
        assertFalse(error.kind == OnvifException.Kind.Unauthorized)
    }
}
