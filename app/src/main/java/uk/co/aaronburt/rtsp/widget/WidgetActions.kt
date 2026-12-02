package uk.co.aaronburt.rtsp.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import uk.co.aaronburt.rtsp.MainActivity
import uk.co.aaronburt.rtsp.OpenCamera

/** The refresh button. */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetScheduler.refreshNow(context)
    }
}

/**
 * Opens one camera's live view. The data URI only makes each camera's PendingIntent distinct, because
 * extras are ignored when Android decides whether two PendingIntents are the same.
 */
fun openCameraIntent(context: Context, cameraId: String): Intent =
    Intent(context, MainActivity::class.java).apply {
        action = OpenCamera.ACTION
        data = Uri.Builder().scheme("rtsp-widget").authority("camera").appendPath(cameraId).build()
        putExtra(OpenCamera.EXTRA_CAMERA_ID, cameraId)
        putExtra(OpenCamera.EXTRA_TOKEN, WidgetPreferences.create(context).intentToken)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
