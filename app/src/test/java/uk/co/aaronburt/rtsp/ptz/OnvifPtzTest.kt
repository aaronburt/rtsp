package uk.co.aaronburt.rtsp.ptz

import java.net.ServerSocket
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.discovery.onvif.FakeOnvifCamera

class OnvifPtzTest {
    private fun camera(username: String = "admin", password: String = "secret") =
        Camera(id = "ptz", name = "Drive", url = "rtsp://127.0.0.1:554/Streaming/Channels/101", username = username, password = password)

    private fun closedPort(): Int = ServerSocket(0).use { it.localPort }

    private fun FakeOnvifCamera.port() = URI(url).port

    @Test
    fun findsPtzOnALaterPortAndUsesTheMainProfile() = runBlocking {
        FakeOnvifCamera().use { fake ->
            val ptz = OnvifPtzConnector(ports = listOf(closedPort(), fake.port())).connect(camera())
            assertNotNull(ptz)
            ptz!!.move(0.5f, -0.25f, 0f)
            ptz.stop()
            val move = fake.bodies[fake.requests.indexOf("ContinuousMove")]
            assertTrue(move, "<tptz:ProfileToken>Profile_1</tptz:ProfileToken>" in move)
            assertTrue(move, "x=\"0.50\" y=\"-0.25\"" in move)
            assertTrue("Zoom" !in move)
            assertTrue("Stop" in fake.requests)
        }
    }

    @Test
    fun readsPresetsAndGoesToOne() = runBlocking {
        FakeOnvifCamera().use { fake ->
            val ptz = OnvifPtzConnector(ports = listOf(fake.port())).connect(camera())!!
            val presets = ptz.presets()
            assertEquals(listOf("Driveway", "2"), presets.map { it.label })
            ptz.gotoPreset("1")
            val goto = fake.bodies[fake.requests.indexOf("GotoPreset")]
            assertTrue(goto, "<tptz:PresetToken>1</tptz:PresetToken>" in goto)
        }
    }

    @Test
    fun zoomOnlyMoveSendsNoPanTilt() = runBlocking {
        FakeOnvifCamera().use { fake ->
            OnvifPtzConnector(ports = listOf(fake.port())).connect(camera())!!.move(0f, 0f, -1f)
            val move = fake.bodies[fake.requests.indexOf("ContinuousMove")]
            assertTrue(move, "<tt:Zoom x=\"-1.00\"/>" in move)
            assertTrue("PanTilt" !in move)
        }
    }

    @Test
    fun wrongPasswordMeansNoPtz() = runBlocking {
        FakeOnvifCamera().use { fake ->
            assertNull(OnvifPtzConnector(ports = listOf(fake.port())).connect(camera(password = "wrong")))
        }
    }

    @Test
    fun noOnvifMeansNoPtz() = runBlocking {
        assertNull(OnvifPtzConnector(ports = listOf(closedPort())).connect(camera()))
    }

    @Test
    fun credentialsInTheUrlAreUsed() = runBlocking {
        FakeOnvifCamera().use { fake ->
            val camera = Camera(id = "ptz", name = "Drive", url = "rtsp://admin:secret@127.0.0.1:554/live")
            assertNotNull(OnvifPtzConnector(ports = listOf(fake.port())).connect(camera))
        }
    }
}
