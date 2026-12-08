package uk.co.aaronburt.rtsp.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraConnectionStatus
import uk.co.aaronburt.rtsp.discovery.LocalAddress

class OfflineAlertsTest {
    private val home = "192.168.1.0/24"
    private val elsewhere = "10.0.0.0/24"

    private fun camera(status: CameraConnectionStatus, url: String = "rtsp://192.168.1.20:554/stream1", id: String = "a") =
        Camera(id = id, name = "Front door", url = url, connectionStatus = status, online = status != CameraConnectionStatus.Offline)

    private fun alerts(store: OfflineAlertStore = InMemoryOfflineAlertStore(enabled = true)) = OfflineAlerts(store)

    @Test fun alertsOnceWhenACameraSeenOnlineGoesOffline() {
        val alerts = alerts()
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Online)), home).isEmpty)
        assertEquals(listOf("a"), alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).wentOffline.map { it.id })
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).isEmpty)
    }

    @Test fun recoveryClearsTheAlertAndAllowsANewOne() {
        val alerts = alerts()
        alerts.update(listOf(camera(CameraConnectionStatus.Online)), home)
        alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home)
        assertEquals(listOf("a"), alerts.update(listOf(camera(CameraConnectionStatus.Online)), home).recovered)
        assertEquals(1, alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).wentOffline.size)
    }

    @Test fun staysQuietAwayFromTheCamerasNetwork() {
        val alerts = alerts()
        alerts.update(listOf(camera(CameraConnectionStatus.Online)), home)
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Offline)), elsewhere).isEmpty)
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Offline)), null).isEmpty)
        // Back home it is still offline, which is worth an alert.
        assertEquals(1, alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).wentOffline.size)
    }

    @Test fun aCameraNeverSeenOnlineDoesNotAlert() {
        assertTrue(alerts().update(listOf(camera(CameraConnectionStatus.Offline)), home).isEmpty)
    }

    @Test fun aPublicCameraAlertsFromAnyNetwork() {
        val alerts = alerts()
        val url = "rtsp://user:pw@cams.example.com:8554/live"
        alerts.update(listOf(camera(CameraConnectionStatus.Online, url)), null)
        assertEquals(1, alerts.update(listOf(camera(CameraConnectionStatus.Offline, url)), elsewhere).wentOffline.size)
    }

    @Test fun nothingAlertsWhileTurnedOffButStatusIsStillLearned() {
        val store = InMemoryOfflineAlertStore(enabled = false)
        val alerts = OfflineAlerts(store)
        alerts.update(listOf(camera(CameraConnectionStatus.Online)), home)
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).isEmpty)
        alerts.setEnabled(true)
        assertEquals(1, alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).wentOffline.size)
    }

    @Test fun rememberedAcrossProcesses() {
        val store = InMemoryOfflineAlertStore(enabled = true)
        alerts(store).update(listOf(camera(CameraConnectionStatus.Online)), home)
        alerts(store).update(listOf(camera(CameraConnectionStatus.Offline)), home)
        assertTrue(alerts(store).update(listOf(camera(CameraConnectionStatus.Offline)), home).isEmpty)
    }

    @Test fun checkingAndUnknownChangeNothing() {
        val alerts = alerts()
        alerts.update(listOf(camera(CameraConnectionStatus.Online)), home)
        alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home)
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Checking)), home).isEmpty)
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Unknown)), home).isEmpty)
        assertTrue(alerts.update(listOf(camera(CameraConnectionStatus.Offline)), home).isEmpty)
    }

    @Test fun deletedCamerasAreForgotten() {
        val store = InMemoryOfflineAlertStore(enabled = true)
        val alerts = alerts(store)
        alerts.update(listOf(camera(CameraConnectionStatus.Online), camera(CameraConnectionStatus.Online, id = "b")), home)
        alerts.update(listOf(camera(CameraConnectionStatus.Online, id = "b")), home)
        assertFalse("a" in store.seenFrom)
    }

    @Test fun networkKeyIsTheSubnet() {
        assertEquals("192.168.1.0/24", networkKey(LocalAddress("192.168.1.37", 24)))
        assertEquals("10.1.0.0/16", networkKey(LocalAddress("10.1.200.4", 16)))
        assertNull(networkKey(null))
    }

    @Test fun hostComesFromTheUrl() {
        assertEquals("192.168.1.20", cameraHost("rtsp://admin:p%40ss@192.168.1.20:554/h264"))
        assertEquals("cams.example.com", cameraHost("rtsp://cams.example.com/live"))
        assertNull(cameraHost("not a url"))
    }

    @Test fun privateAddresses() {
        listOf("10.0.0.1", "172.16.4.2", "172.31.0.1", "192.168.0.10", "169.254.1.1").forEach { assertTrue(it, isPrivateHost(it)) }
        listOf("172.32.0.1", "8.8.8.8", "cams.example.com", null).forEach { assertFalse("$it", isPrivateHost(it)) }
    }
}
