package uk.co.aaronburt.rtsp.alerts

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.diagnostics.AppLog

/**
 * Watches camera status, whoever checked it (the camera list, multiview, the widget's refresh or
 * [CameraHealthWorker]), and notifies when a camera goes offline.
 */
class OfflineAlertMonitor(
    private val alerts: OfflineAlerts,
    private val notifier: OfflineNotifier,
    /** [networkKey] of the phone's current local network. */
    private val network: () -> String?,
) {
    fun start(scope: CoroutineScope, cameras: StateFlow<List<Camera>>, loaded: StateFlow<Boolean>): Job = scope.launch {
        loaded.first { it }
        cameras
            .map { list -> list.map { Triple(it.id, it.connectionStatus, it.url) } }
            .distinctUntilChanged()
            .collect { check(cameras.value) }
    }

    /** Safe to call from several places at once: each outage is only reported once. */
    fun check(cameras: List<Camera>) {
        val changes = try {
            alerts.update(cameras, network())
        } catch (error: Exception) {
            AppLog.w(TAG, "Couldn't check for offline cameras: ${error.message}")
            return
        }
        changes.wentOffline.forEach { camera ->
            AppLog.i(TAG, "${camera.name} went offline; notifying")
            notifier.wentOffline(camera)
        }
        changes.recovered.forEach(notifier::recovered)
    }

    private companion object {
        const val TAG = "OfflineAlerts"
    }
}
