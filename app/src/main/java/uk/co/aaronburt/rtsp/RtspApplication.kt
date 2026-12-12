package uk.co.aaronburt.rtsp

import uk.co.aaronburt.rtsp.playback.PlaybackBackends
import uk.co.aaronburt.rtsp.playback.PlaybackDownloads
import android.app.Application
import android.util.Log
import uk.co.aaronburt.rtsp.diagnostics.AppLog
import uk.co.aaronburt.rtsp.diagnostics.LogLevel
import android.os.Environment
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.glance.appwidget.updateAll
import uk.co.aaronburt.rtsp.alerts.AndroidOfflineNotifier
import uk.co.aaronburt.rtsp.alerts.CameraHealthWorker
import uk.co.aaronburt.rtsp.alerts.OfflineAlertMonitor
import uk.co.aaronburt.rtsp.alerts.OfflineAlerts
import uk.co.aaronburt.rtsp.alerts.SharedOfflineAlertStore
import uk.co.aaronburt.rtsp.alerts.networkKey
import uk.co.aaronburt.rtsp.cast.CastService
import uk.co.aaronburt.rtsp.cast.ChromecastDiscovery
import uk.co.aaronburt.rtsp.cast.ServiceCastController
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.ui.live.SharedZoomPresetStore
import uk.co.aaronburt.rtsp.data.PersistentCameraRepository
import uk.co.aaronburt.rtsp.data.MonitoredCameraRepository
import uk.co.aaronburt.rtsp.discovery.AndroidLocalNetwork
import uk.co.aaronburt.rtsp.discovery.NetworkCameraDiscovery
import uk.co.aaronburt.rtsp.player.Media3ConnectionTester
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.ptz.OnvifPtzConnector
import androidx.core.content.FileProvider
import uk.co.aaronburt.rtsp.recording.BackgroundRecordingController
import uk.co.aaronburt.rtsp.recording.DocumentTreeRecordingStore
import uk.co.aaronburt.rtsp.recording.FileRecordingStore
import uk.co.aaronburt.rtsp.recording.PruningRecordingStore
import uk.co.aaronburt.rtsp.recording.RecordingLibrary
import uk.co.aaronburt.rtsp.recording.RecordingRetention
import uk.co.aaronburt.rtsp.recording.SharedRetentionStore
import uk.co.aaronburt.rtsp.recording.RecordingService
import uk.co.aaronburt.rtsp.recording.SharedRecordingFolderPreference
import uk.co.aaronburt.rtsp.recording.StreamRecorder
import uk.co.aaronburt.rtsp.security.AppLock
import uk.co.aaronburt.rtsp.shortcuts.CameraShortcutPublisher
import uk.co.aaronburt.rtsp.shortcuts.shortcutCameras
import uk.co.aaronburt.rtsp.security.SharedAppLockStore
import uk.co.aaronburt.rtsp.snapshot.FileSnapshotStore
import uk.co.aaronburt.rtsp.storage.createSavedCameraRepository
import uk.co.aaronburt.rtsp.ui.settings.SharedDisplayPreferences
import uk.co.aaronburt.rtsp.ui.settings.SharedUiPreferences
import uk.co.aaronburt.rtsp.data.AndroidMobileDataCheck
import uk.co.aaronburt.rtsp.ui.settings.SharedStreamDefaultsPreferences
import uk.co.aaronburt.rtsp.update.Updater
import uk.co.aaronburt.rtsp.widget.RtspWidget
import uk.co.aaronburt.rtsp.widget.WidgetScheduler
import uk.co.aaronburt.rtsp.widget.WidgetUpdateObserver
import uk.co.aaronburt.rtsp.widget.widgetSignatures

class RtspApplication : Application() {
    lateinit var container: AppContainer
        private set

    /** Turns the samples of streams that [RecordingService] holds open into files. */
    lateinit var streamRecorder: StreamRecorder
        private set

    /** Notices cameras going offline, whatever checked them. */
    lateinit var offlineAlertMonitor: OfflineAlertMonitor
        private set

    val offlineAlerts: OfflineAlerts get() = container.offlineAlerts

    override fun onCreate() {
        super.onCreate()
        startLogging()
        val appRecordings = FileRecordingStore(
            directory = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir, "recordings"),
            toUri = { FileProvider.getUriForFile(this, "$packageName.recordings", it) },
        )
        val recordingStore = RecordingLibrary(
            appStorage = appRecordings,
            preference = SharedRecordingFolderPreference(getSharedPreferences("recording", MODE_PRIVATE)),
            openFolder = { DocumentTreeRecordingStore(contentResolver, it) },
        )
        val retention = RecordingRetention(
            store = recordingStore,
            settings = SharedRetentionStore(getSharedPreferences("recording", MODE_PRIVATE)),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        )
        // Every saved recording, live or downloaded, gives retention a chance to clear the oldest.
        val savingStore = PruningRecordingStore(recordingStore, retention::requestPrune)
        streamRecorder = StreamRecorder(savingStore)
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
            uiPreferences = SharedUiPreferences.create(this),
            mobileData = AndroidMobileDataCheck(this),
            deleteScope = scope,
            zoomPresets = SharedZoomPresetStore.create(this),
            recordingStore = recordingStore,
            replayStore = savingStore,
            recordingController = BackgroundRecordingController(streamRecorder) { RecordingService.start(this, it) },
            recordingFolders = recordingStore,
            connectionTester = connectionTester,
            streamDefaults = SharedStreamDefaultsPreferences.create(this),
            appLock = AppLock(SharedAppLockStore.create(this)),
            cameraDiscovery = NetworkCameraDiscovery(AndroidLocalNetwork(this)),
            playbackBackends = PlaybackBackends(),
            playbackDownloader = PlaybackDownloads(savingStore, CoroutineScope(SupervisorJob() + Dispatchers.Default)),
            playbackRecorder = StreamRecorder(savingStore),
            recordingRetention = retention,
            ptzConnector = OnvifPtzConnector(),
            casting = ServiceCastController(
                network = AndroidLocalNetwork(this),
                chromecasts = { ChromecastDiscovery(this).search() },
                startService = { CastService.start(this) },
                stopService = { CastService.stop(this) },
            ),
            offlineAlerts = OfflineAlerts(
                store = SharedOfflineAlertStore(getSharedPreferences(SharedOfflineAlertStore.PREFS, MODE_PRIVATE)),
                onEnabledChanged = { enabled ->
                    if (enabled) CameraHealthWorker.schedule(this) else CameraHealthWorker.cancel(this)
                },
            ),
        )
        retention.requestPrune()
        startOfflineAlerts()
        startShortcutUpdates()
        Updater.start(this)
        startWidgetUpdates()
    }

    /** Keeps the app log on disk, mirrors it to logcat and records crashes before the process dies. */
    private fun startLogging() {
        AppLog.buffer.mirror = { level, tag, message ->
            when (level) {
                LogLevel.Debug -> Log.d(tag, message)
                LogLevel.Info -> Log.i(tag, message)
                LogLevel.Warn -> Log.w(tag, message)
                LogLevel.Error -> Log.e(tag, message)
            }
        }
        AppLog.buffer.attach(File(filesDir, "logs"))
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            AppLog.e("Crash", "Uncaught exception on ${thread.name}", error)
            AppLog.buffer.flush()
            previous?.uncaughtException(thread, error)
        }
    }

    private fun startOfflineAlerts() {
        val network = AndroidLocalNetwork(this)
        offlineAlertMonitor = OfflineAlertMonitor(
            alerts = container.offlineAlerts,
            notifier = AndroidOfflineNotifier(this),
            network = { networkKey(network.localAddress()) },
        )
        offlineAlertMonitor.start(
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            container.cameraRepository.cameras,
            container.cameraRepository.loaded,
        )
        // Recreates the periodic check if it was lost, for example after the app's data was cleared.
        if (container.offlineAlerts.enabled.value) CameraHealthWorker.schedule(this)
    }

    /** Keeps the launcher's long-press shortcuts in step with the favourite cameras. */
    private fun startShortcutUpdates() {
        val publisher = CameraShortcutPublisher(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            container.cameraRepository.loaded.first { it }
            container.cameraRepository.cameras
                .map { cameras -> shortcutCameras(cameras) to cameras.map { it.id }.toSet() }
                .distinctUntilChanged()
                .collect { (shortcuts, ids) -> publisher.publish(shortcuts, ids) }
        }
    }

    /** Redraw the home screen widget whenever a snapshot or a camera's status changes. */
    private fun startWidgetUpdates() {
        val context = this
        WidgetUpdateObserver(
            signatures = widgetSignatures(
                container.cameraRepository.cameras,
                container.snapshotStore.snapshots,
                container.appLock.enabled,
            ),
            push = { if (WidgetScheduler.hasWidgets(context)) RtspWidget().updateAll(context) },
        ).start(CoroutineScope(SupervisorJob() + Dispatchers.Default))
        // Turning the app lock on must hide the widget's images at once, not after the usual throttle.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            container.appLock.enabled.drop(1).collect {
                if (WidgetScheduler.hasWidgets(context)) RtspWidget().updateAll(context)
            }
        }
        WidgetScheduler.ensureScheduled(this)
    }
}
