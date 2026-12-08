package uk.co.aaronburt.rtsp.shortcuts

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import uk.co.aaronburt.rtsp.MainActivity
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.widget.openCameraIntent

/**
 * A Quick Settings tile. While anything is recording it shows as on, and a tap stops every recording.
 * Otherwise a tap opens the first favourite camera (or the first camera), unlocking the phone first.
 */
class CameraTileService : TileService() {
    private val app get() = application as RtspApplication

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        val recording = app.streamRecorder.recordingCameraIds()
        if (recording.isNotEmpty()) {
            recording.forEach(app.streamRecorder::stop)
            // Stopping finishes the files in the background, so the status is not Idle yet.
            refresh(recording = 0)
            return
        }
        if (isLocked) unlockAndRun(::openCamera) else openCamera()
    }

    // The Intent overload is only used below Android 14, where the PendingIntent one doesn't exist.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openCamera() {
        val first = shortcutCameras(app.container.cameraRepository.cameras.value, max = 1).firstOrNull()
        val intent = first?.let { openCameraIntent(this, it.cameraId) }
            ?: Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refresh(recording: Int = app.streamRecorder.recordingCameraIds().size) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_videocam)
        if (recording > 0) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = getString(R.string.tile_stop_recording)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = resources.getQuantityString(R.plurals.tile_recording_count, recording, recording)
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = getString(R.string.tile_label)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = shortcutCameras(app.container.cameraRepository.cameras.value, max = 1)
                    .firstOrNull()?.name
            }
        }
        tile.updateTile()
    }
}
