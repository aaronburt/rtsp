package uk.co.aaronburt.rtsp.shortcuts

import android.content.Context
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.diagnostics.AppLog
import uk.co.aaronburt.rtsp.widget.openCameraIntent

/** Most launchers show four shortcuts when the app icon is long-pressed. */
const val MAX_CAMERA_SHORTCUTS = 4

/** What a shortcut shows; a change to anything here republishes the shortcuts. */
data class CameraShortcut(val cameraId: String, val name: String)

/** Favourites first, then the rest, each in the order of the camera list. */
fun shortcutCameras(cameras: List<Camera>, max: Int = MAX_CAMERA_SHORTCUTS): List<CameraShortcut> =
    (cameras.filter { it.favourite } + cameras.filterNot { it.favourite })
        .take(max)
        .map { CameraShortcut(it.id, it.name) }

/**
 * Publishes long-press launcher shortcuts that open a camera's live view. They reuse the widget's signed
 * open-camera intent, so nothing else can open a camera through the exported activity. Shortcuts a
 * person pinned to their home screen are disabled when their camera is deleted.
 */
class CameraShortcutPublisher(private val context: Context) {
    fun publish(shortcuts: List<CameraShortcut>, allCameraIds: Set<String>) {
        try {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(1)
            val icon = IconCompat.createWithResource(context, R.drawable.ic_shortcut_camera)
            val infos = shortcuts.take(max).mapIndexed { rank, shortcut ->
                ShortcutInfoCompat.Builder(context, shortcutId(shortcut.cameraId))
                    .setShortLabel(shortcut.name.ifBlank { context.getString(R.string.shortcut_camera_fallback) })
                    .setLongLabel(shortcut.name.ifBlank { context.getString(R.string.shortcut_camera_fallback) })
                    .setIcon(icon)
                    .setRank(rank)
                    .setIntent(openCameraIntent(context, shortcut.cameraId))
                    .build()
            }
            // A camera that comes back (restored from a backup) may have a pinned shortcut that was disabled.
            if (infos.isNotEmpty()) ShortcutManagerCompat.enableShortcuts(context, infos)
            ShortcutManagerCompat.setDynamicShortcuts(context, infos)
            // An empty list can mean the cameras have not been read yet, so nothing is disabled then.
            if (allCameraIds.isEmpty()) return
            val gone = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .map { it.id }
                .filter { it.startsWith(PREFIX) && it.removePrefix(PREFIX) !in allCameraIds }
            if (gone.isNotEmpty()) {
                ShortcutManagerCompat.disableShortcuts(context, gone, context.getString(R.string.shortcut_camera_deleted))
            }
        } catch (error: Exception) {
            // Launchers can refuse shortcuts (rate limits, work profiles); the app works the same without them.
            AppLog.w(TAG, "Couldn't publish launcher shortcuts: ${error.message}")
        }
    }

    private companion object {
        const val TAG = "Shortcuts"
        const val PREFIX = "camera:"

        fun shortcutId(cameraId: String) = PREFIX + cameraId
    }
}
