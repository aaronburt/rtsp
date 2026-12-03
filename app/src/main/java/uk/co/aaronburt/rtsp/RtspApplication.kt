package uk.co.aaronburt.rtsp

import android.app.Application
import android.os.Environment
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import androidx.glance.appwidget.updateAll
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.data.PersistentCameraRepository
import uk.co.aaronburt.rtsp.data.MonitoredCameraRepository
import uk.co.aaronburt.rtsp.discovery.AndroidLocalNetwork
import uk.co.aaronburt.rtsp.discovery.NetworkCameraDiscovery
import uk.co.aaronburt.rtsp.player.Media3ConnectionTester
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.recording.FileRecordingStore
import uk.co.aaronburt.rtsp.recording.StreamRecorder
import uk.co.aaronburt.rtsp.security.AppLock
import uk.co.aaronburt.rtsp.security.SharedAppLockStore
import uk.co.aaronburt.rtsp.snapshot.FileSnapshotStore
import uk.co.aaronburt.rtsp.storage.createSavedCameraRepository
import uk.co.aaronburt.rtsp.ui.settings.SharedDisplayPreferences
import uk.co.aaronburt.rtsp.ui.settings.SharedStreamDefaultsPreferences
import uk.co.aaronburt.rtsp.update.Updater
import uk.co.aaronburt.rtsp.widget.RtspWidget
import uk.co.aaronburt.rtsp.widget.WidgetScheduler
import uk.co.aaronburt.rtsp.widget.WidgetUpdateObserver
import uk.co.aaronburt.rtsp.widget.widgetSignatures

class RtspApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val recordingStore = FileRecordingStore(
            File(getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir, "recordings"),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val connectionTester = Media3ConnectionTester(this)
        container = AppContainer(
            repository = MonitoredCameraRepository(
                delegate = PersistentCameraRepository(
                    saved = createSavedCameraRepository(this),
                    scope = scope,
                ),
                // Status checks only need to know the camera streams, so they use the lighter sub stream.
                tester = Media3ConnectionTester(this, StreamQuality.Sub),
                scope = scope,
            ),
            snapshotStore = FileSnapshotStore(File(filesDir, "snapshots")),
            displayPreferences = SharedDisplayPreferences.create(this),
            recordingStore = recordingStore,
            recordingController = StreamRecorder(recordingStore),
            connectionTester = connectionTester,
            streamDefaults = SharedStreamDefaultsPreferences.create(this),
            appLock = AppLock(SharedAppLockStore.create(this)),
            cameraDiscovery = NetworkCameraDiscovery(AndroidLocalNetwork(this)),
        )
        Updater.start(this)
        startWidgetUpdates()
    }

    /** Redraw the home screen widget whenever a snapshot or a camera's status changes. */
    private fun startWidgetUpdates() {
        val context = this
        WidgetUpdateObserver(
            signatures = widgetSignatures(container.cameraRepository.cameras, container.snapshotStore.snapshots),
            push = { if (WidgetScheduler.hasWidgets(context)) RtspWidget().updateAll(context) },
        ).start(CoroutineScope(SupervisorJob() + Dispatchers.Default))
        WidgetScheduler.ensureScheduled(this)
    }
}
