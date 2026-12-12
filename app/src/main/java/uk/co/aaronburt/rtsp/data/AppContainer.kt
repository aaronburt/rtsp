package uk.co.aaronburt.rtsp.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import uk.co.aaronburt.rtsp.alerts.InMemoryOfflineAlertStore
import uk.co.aaronburt.rtsp.alerts.OfflineAlerts
import uk.co.aaronburt.rtsp.cast.CastController
import uk.co.aaronburt.rtsp.cast.NoCasting
import uk.co.aaronburt.rtsp.discovery.CameraDiscovery
import uk.co.aaronburt.rtsp.discovery.NoCameraDiscovery
import uk.co.aaronburt.rtsp.playback.NoPlayback
import uk.co.aaronburt.rtsp.playback.NoPlaybackDownloader
import uk.co.aaronburt.rtsp.playback.PlaybackDownloader
import uk.co.aaronburt.rtsp.playback.PlaybackBackendProvider
import uk.co.aaronburt.rtsp.ptz.NoPtz
import uk.co.aaronburt.rtsp.ptz.PtzConnector
import uk.co.aaronburt.rtsp.recording.NoRecordingController
import uk.co.aaronburt.rtsp.security.AppLock
import uk.co.aaronburt.rtsp.security.InMemoryAppLockStore
import uk.co.aaronburt.rtsp.recording.NoRecordingStore
import uk.co.aaronburt.rtsp.recording.RecordingController
import uk.co.aaronburt.rtsp.recording.RecordingFolderSettings
import uk.co.aaronburt.rtsp.recording.RecordingRetention
import uk.co.aaronburt.rtsp.recording.RecordingStore
import uk.co.aaronburt.rtsp.recording.StreamRecorder
import uk.co.aaronburt.rtsp.snapshot.NoSnapshotStore
import uk.co.aaronburt.rtsp.snapshot.SnapshotPruningRepository
import uk.co.aaronburt.rtsp.snapshot.SnapshotRecorder
import uk.co.aaronburt.rtsp.snapshot.SnapshotStore
import uk.co.aaronburt.rtsp.snapshot.StoreSnapshotRecorder
import uk.co.aaronburt.rtsp.ui.live.InMemoryZoomPresetStore
import uk.co.aaronburt.rtsp.ui.live.ZoomPresetStore
import uk.co.aaronburt.rtsp.ui.settings.DisplayPreferences
import uk.co.aaronburt.rtsp.ui.settings.InMemoryDisplayPreferences
import uk.co.aaronburt.rtsp.ui.settings.InMemoryUiPreferences
import uk.co.aaronburt.rtsp.ui.settings.UiPreferences
import uk.co.aaronburt.rtsp.player.CameraConnectionTester
import uk.co.aaronburt.rtsp.player.NoConnectionTester
import uk.co.aaronburt.rtsp.ui.settings.StreamDefaultsPreferences
import uk.co.aaronburt.rtsp.ui.settings.InMemoryStreamDefaultsPreferences

class AppContainer(
    repository: CameraRepository = FakeCameraRepository(),
    val snapshotStore: SnapshotStore = NoSnapshotStore,
    val displayPreferences: DisplayPreferences = InMemoryDisplayPreferences(),
    val recordingStore: RecordingStore = NoRecordingStore,
    val recordingController: RecordingController = NoRecordingController,
    /** Null where recordings can only be kept in app storage, as in tests. */
    val recordingFolders: RecordingFolderSettings? = null,
    /** Deletes old recordings. Null where nothing is pruned, as in tests. */
    val recordingRetention: RecordingRetention? = null,
    val connectionTester: CameraConnectionTester = NoConnectionTester,
    val streamDefaults: StreamDefaultsPreferences = InMemoryStreamDefaultsPreferences(),
    val appLock: AppLock = AppLock(InMemoryAppLockStore()),
    val cameraDiscovery: CameraDiscovery = NoCameraDiscovery,
    val playbackBackends: PlaybackBackendProvider = NoPlayback,
    /** Copies recorder footage to the device. */
    val playbackDownloader: PlaybackDownloader = NoPlaybackDownloader,
    /** Saves what the Playback screen is showing, as a recording. */
    val playbackRecorder: StreamRecorder = StreamRecorder(NoRecordingStore),
    val ptzConnector: PtzConnector = NoPtz,
    /** Casts a camera to a TV on the local network. */
    val casting: CastController = NoCasting,
    /** Notifies when a camera goes offline. */
    val offlineAlerts: OfflineAlerts = OfflineAlerts(InMemoryOfflineAlertStore()),
    /** Theme, start-up screen and other look-and-feel settings. */
    val uiPreferences: UiPreferences = InMemoryUiPreferences(),
    val mobileData: MobileDataCheck = NeverOnMobileData,
    /** Where held-back deletes finish; it outlives any screen. */
    deleteScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    /** Saved zoom positions for each camera. */
    val zoomPresets: ZoomPresetStore = InMemoryZoomPresetStore(),
    val replayStore: RecordingStore = NoRecordingStore,
) {
    /** Deletes wait a few seconds for an undo before they reach storage and the snapshot store. */
    val undoableDeletes = UndoableDeleteRepository(SnapshotPruningRepository(repository, snapshotStore), deleteScope)

    val cameraRepository: CameraRepository = undoableDeletes

    val snapshotRecorder: SnapshotRecorder = StoreSnapshotRecorder(
        snapshotStore,
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )
}
