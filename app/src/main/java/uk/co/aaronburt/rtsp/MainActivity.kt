package uk.co.aaronburt.rtsp

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.security.AppLock
import uk.co.aaronburt.rtsp.security.BiometricDeviceAuthenticator
import uk.co.aaronburt.rtsp.security.LocalDeviceAuthenticator
import uk.co.aaronburt.rtsp.security.LockScreen
import uk.co.aaronburt.rtsp.ui.RtspApp
import uk.co.aaronburt.rtsp.ui.components.LocalSnapshotRecorder
import uk.co.aaronburt.rtsp.ui.components.LocalSnapshotStore
import uk.co.aaronburt.rtsp.ui.live.Media3PlayerSlot
import uk.co.aaronburt.rtsp.ui.playback.Media3PlaybackVideo
import uk.co.aaronburt.rtsp.ui.live.ActivityPictureInPicture
import uk.co.aaronburt.rtsp.ui.live.LocalPictureInPicture
import uk.co.aaronburt.rtsp.ui.theme.RtspTheme
import uk.co.aaronburt.rtsp.ui.settings.ThemeMode
import uk.co.aaronburt.rtsp.widget.WidgetPreferences

// A FragmentActivity because the system biometric prompt is hosted in a fragment.
class MainActivity : FragmentActivity() {
    val pictureInPicture by lazy { ActivityPictureInPicture(this) }

    private var openCameraRequest by mutableStateOf<OpenCameraRequest?>(null)
    private var requestSerial = 0L
    private lateinit var appLock: AppLock

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pictureInPicture.onModeChanged(isInPictureInPictureMode)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pictureInPicture.onUserLeaveHint()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A recreated activity keeps its original intent, which must not open the camera a second time.
        if (savedInstanceState == null) handleOpenCamera(intent)
        val container = (application as RtspApplication).container
        appLock = container.appLock
        val authenticator = BiometricDeviceAuthenticator(this, appLock)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                appLock.enabled.collect(::hideFromRecents)
            }
        }
        setContent {
            val themeMode by container.uiPreferences.themeMode.collectAsStateWithLifecycle()
            val darkTheme = when (themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            DisposableEffect(darkTheme) {
                // Status and navigation bar icons follow the app's theme rather than the system's.
                val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            RtspTheme(darkTheme = darkTheme) {
                val locked by appLock.locked.collectAsStateWithLifecycle()
                // Keeps the app's screens and back stack while the lock screen replaces them.
                val screens = rememberSaveableStateHolder()
                CompositionLocalProvider(LocalDeviceAuthenticator provides authenticator) {
                    if (locked) {
                        val promptTitle = stringResource(R.string.app_lock_prompt_title)
                        LockScreen(
                            onUnlock = {
                                // If the screen lock was removed there is nothing to check against, so
                                // the app lock turns itself off rather than locking the person out.
                                if (authenticator.isAvailable()) {
                                    authenticator.authenticate(promptTitle, appLock::unlock)
                                } else {
                                    appLock.setEnabled(false)
                                }
                            },
                        )
                    } else {
                        screens.SaveableStateProvider(APP_STATE_KEY) {
                            CompositionLocalProvider(
                                LocalSnapshotStore provides container.snapshotStore,
                                LocalSnapshotRecorder provides container.snapshotRecorder,
                                LocalPictureInPicture provides pictureInPicture,
                            ) {
                                RtspApp(
                                    container = container,
                                    playerSlot = Media3PlayerSlot,
                                    playbackVideo = Media3PlaybackVideo,
                                    openCamera = openCameraRequest,
                                    onOpenCameraHandled = { handled ->
                                        if (openCameraRequest == handled) openCameraRequest = null
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        appLock.onForeground()
    }

    override fun onStop() {
        super.onStop()
        // Rotating or resizing recreates the activity without the person leaving the app.
        if (!isChangingConfigurations) appLock.onBackground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenCamera(intent)
    }

    /** Keeps camera feeds out of the recent apps preview while the app lock is on. */
    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!hide)
        } else if (hide) {
            // Older Android versions have no recents-only switch, so this also blocks screenshots.
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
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

    private companion object {
        const val APP_STATE_KEY = "app"
    }
}
