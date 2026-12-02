package uk.co.aaronburt.rtsp.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.snapshot.BackgroundSnapshotCapturer

/** Takes a fresh snapshot of every camera a placed widget shows, then redraws the widgets. */
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // The refresh button and the periodic job can overlap; one run at a time keeps connections per camera at one.
        runLock.withLock { refresh() }
        RtspWidget().updateAll(applicationContext)
        return Result.success()
    }

    private suspend fun refresh() {
        val layouts = WidgetScheduler.layouts(applicationContext)
        // The widgets may all have been removed since this run was queued.
        if (layouts.isEmpty()) return
        val container = (applicationContext as RtspApplication).container
        val repository = container.cameraRepository
        val pending = mutableSetOf<String>()
        try {
            val targets = camerasToRefresh(orderForWidget(awaitLoadedCameras(repository)), layouts)
            // The repository keeps its connection state on the main thread.
            withContext(Dispatchers.Main) {
                // Stops the app's own startup checks from opening a second session to the same cameras.
                targets.forEach { repository.beginExternalCheck(it.id) }
                pending += targets.map { it.id }
            }
            WidgetRefresher(
                capturer = BackgroundSnapshotCapturer(applicationContext, container.connectionTester),
                store = container.snapshotStore,
                report = { id, online ->
                    withContext(Dispatchers.Main) {
                        pending -= id
                        repository.reportConnection(id, online)
                    }
                },
            ).refresh(targets)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed run is not worth a retry: the next one is at most 30 minutes away.
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                pending.forEach(repository::endExternalCheck)
            }
        }
    }

    private companion object {
        val runLock = Mutex()
    }
}
