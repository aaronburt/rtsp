package uk.co.aaronburt.rtsp.alerts

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.data.CameraConnectionStatus
import uk.co.aaronburt.rtsp.diagnostics.AppLog
import uk.co.aaronburt.rtsp.discovery.AndroidLocalNetwork
import uk.co.aaronburt.rtsp.widget.awaitLoadedCameras

/**
 * While offline alerts are on, checks every camera now and then so an outage is noticed without the app
 * open. It only runs on Wi-Fi or Ethernet: away from home a camera on a private address can't be reached,
 * and checking would only use mobile data. Cameras seen online in the last few minutes are not rechecked.
 */
class CameraHealthWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as RtspApplication
        if (!app.offlineAlerts.enabled.value) return Result.success()
        if (AndroidLocalNetwork(applicationContext).localAddress() == null) {
            AppLog.i(TAG, "Not on Wi-Fi or Ethernet; skipping camera checks")
            return Result.success()
        }
        val repository = app.container.cameraRepository
        if (awaitLoadedCameras(repository).isEmpty()) return Result.success()
        // The repository keeps its connection state on the main thread.
        withContext(Dispatchers.Main) { repository.refresh() }
        val settled = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
            repository.cameras.first { list -> list.none { it.connectionStatus == CameraConnectionStatus.Checking } }
        }
        if (settled == null) AppLog.w(TAG, "Some camera checks were still running after ${CHECK_TIMEOUT_MS / 1000}s")
        app.offlineAlertMonitor.check(repository.cameras.value)
        return Result.success()
    }

    companion object {
        private const val TAG = "OfflineAlerts"
        private const val WORK = "camera_health_periodic"
        private const val CHECK_TIMEOUT_MS = 4 * 60_000L
        const val INTERVAL_MINUTES = 15L

        fun schedule(context: Context, policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP) {
            val request = PeriodicWorkRequestBuilder<CameraHealthWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, policy, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }
}
