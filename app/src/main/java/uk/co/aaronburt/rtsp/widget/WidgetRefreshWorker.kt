package uk.co.aaronburt.rtsp.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.snapshot.BackgroundSnapshotCapturer

/** Takes a fresh snapshot of every camera a placed widget shows, then redraws the widgets. */
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val layouts = WidgetScheduler.layouts(applicationContext)
        // The widgets may all have been removed since this run was queued.
        if (layouts.isEmpty()) return Result.success()
        try {
            val container = (applicationContext as RtspApplication).container
            val repository = container.cameraRepository
            val targets = camerasToRefresh(orderForWidget(awaitLoadedCameras(repository)), layouts)
            WidgetRefresher(
                capturer = BackgroundSnapshotCapturer(applicationContext, container.connectionTester),
                store = container.snapshotStore,
                report = { id, online ->
                    // The repository keeps its connection state on the main thread.
                    withContext(Dispatchers.Main) { repository.reportConnection(id, online) }
                },
            ).refresh(targets)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed run is not worth a retry: the next one is at most 30 minutes away.
        }
        RtspWidget().updateAll(applicationContext)
        return Result.success()
    }
}
