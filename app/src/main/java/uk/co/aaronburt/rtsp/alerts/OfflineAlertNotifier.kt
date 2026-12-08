package uk.co.aaronburt.rtsp.alerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.widget.openCameraIntent

/** Shows and clears the notifications for cameras that went offline. */
interface OfflineNotifier {
    fun wentOffline(camera: Camera)

    fun recovered(cameraId: String)
}

/** One notification per camera. Tapping it opens that camera; it goes away by itself once the camera is back. */
class AndroidOfflineNotifier(context: Context) : OfflineNotifier {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)

    @SuppressLint("MissingPermission") // Checked by canNotify().
    override fun wentOffline(camera: Camera) {
        if (!canNotify()) return
        createChannel()
        val id = notificationId(camera.id)
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_videocam_off)
            .setContentTitle(context.getString(R.string.offline_alert_title, camera.name))
            .setContentText(context.getString(R.string.offline_alert_body, time))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    id,
                    openCameraIntent(context, camera.id),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setAutoCancel(true)
            .build()
        manager.notify(TAG, id, notification)
    }

    override fun recovered(cameraId: String) {
        manager.cancel(TAG, notificationId(cameraId))
    }

    private fun canNotify(): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled()

    private fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.offline_alert_channel_name))
                .setDescription(context.getString(R.string.offline_alert_channel_description))
                .build(),
        )
    }

    private companion object {
        const val CHANNEL = "camera_offline"
        const val TAG = "camera_offline"

        fun notificationId(cameraId: String) = cameraId.hashCode()
    }
}
