package uk.co.aaronburt.rtsp

import android.content.Intent
import android.os.Bundle
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import uk.co.aaronburt.rtsp.ui.RtspApp
import uk.co.aaronburt.rtsp.ui.components.LocalRecordingController
import uk.co.aaronburt.rtsp.ui.components.LocalSnapshotRecorder
import uk.co.aaronburt.rtsp.ui.components.LocalSnapshotStore
import uk.co.aaronburt.rtsp.ui.live.Media3PlayerSlot
import uk.co.aaronburt.rtsp.ui.live.ActivityPictureInPicture
import uk.co.aaronburt.rtsp.ui.live.LocalPictureInPicture
import uk.co.aaronburt.rtsp.ui.theme.RtspTheme
import uk.co.aaronburt.rtsp.widget.WidgetPreferences

class MainActivity : ComponentActivity() {
    val pictureInPicture by lazy { ActivityPictureInPicture(this) }

    private var openCameraRequest by mutableStateOf<OpenCameraRequest?>(null)
    private var requestSerial = 0L

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pictureInPicture.onModeChanged(isInPictureInPictureMode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A recreated activity keeps its original intent, which must not open the camera a second time.
        if (savedInstanceState == null) handleOpenCamera(intent)
        val container = (application as RtspApplication).container
        setContent {
            RtspTheme {
                CompositionLocalProvider(
                    LocalSnapshotStore provides container.snapshotStore,
                    LocalSnapshotRecorder provides container.snapshotRecorder,
                    LocalRecordingController provides container.recordingController,
                    LocalPictureInPicture provides pictureInPicture,
                ) {
                    RtspApp(
                        container = container,
                        playerSlot = Media3PlayerSlot,
                        openCamera = openCameraRequest,
                        onOpenCameraHandled = { handled ->
                            if (openCameraRequest == handled) openCameraRequest = null
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenCamera(intent)
    }

    private fun handleOpenCamera(intent: Intent?) {
        val cameraId = OpenCamera.cameraIdFrom(
            action = intent?.action,
            cameraId = intent?.getStringExtra(OpenCamera.EXTRA_CAMERA_ID),
            token = intent?.getStringExtra(OpenCamera.EXTRA_TOKEN),
            expectedToken = WidgetPreferences.create(this).intentToken,
        ) ?: return
        openCameraRequest = OpenCameraRequest(cameraId, ++requestSerial)
    }
}
