package uk.co.aaronburt.rtsp.recording

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.player.LiveStreamController
import uk.co.aaronburt.rtsp.player.Media3Engine
import uk.co.aaronburt.rtsp.player.ReconnectPolicy
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.player.StreamState
import uk.co.aaronburt.rtsp.player.toStreamConfig

private const val RECONNECT_ATTEMPTS = 10
private const val ONGOING_CHANNEL = "recording"
private const val ALERT_CHANNEL = "recording_alerts"
private const val ONGOING_ID = 1001
private const val ALERT_ID = 1002
private const val WAKE_LOCK_TAG = "rtsp:recording"

/**
 * Keeps recordings going while the app is in the background or the screen is locked. Each recorded camera
 * gets its own connection to the camera's main stream, separate from any live view, so that closing the
 * live view or the app does not end the recording. A notification shows what is recording and can stop it.
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = mutableMapOf<String, Session>()
    private var errorWatch: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val app get() = application as RtspApplication
    private val recorder get() = app.streamRecorder

    private class Session(
        val camera: Camera,
        val controller: LiveStreamController,
        var status: RecordingStatus = RecordingStatus.Waiting,
        var state: StreamState = StreamState.Idle,
    ) {
        var watch: Job? = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        errorWatch = scope.launch {
            recorder.errors.collect { error ->
                val name = sessions[error.cameraId]?.camera?.name ?: app.container.cameraRepository.get(error.cameraId)?.name
                postAlert(getString(R.string.recording_stopped_title, name ?: getString(R.string.recording_camera_fallback)), error.message)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires the service to go into the foreground promptly after it is started.
        goForeground()
        when (intent?.action) {
            ACTION_START -> intent.getStringExtra(EXTRA_CAMERA_ID)?.let(::open)
            ACTION_STOP -> sessions.keys.toList().forEach(recorder::stop)
        }
        stopIfIdle()
        // If Android kills the process, the stream connection is gone, so there is nothing to resume.
        return START_NOT_STICKY
    }

    private fun open(cameraId: String) {
        if (cameraId in sessions) return
        val camera = app.container.cameraRepository.get(cameraId)
        if (camera == null || recorder.status(cameraId).value == RecordingStatus.Idle) {
            recorder.stop(cameraId)
            return
        }
        val attempts = if (camera.autoReconnect) RECONNECT_ATTEMPTS else 0
        val controller = LiveStreamController(
            Media3Engine(this, recorder.tapFor(cameraId), headless = true),
            scope,
            ReconnectPolicy(maxAttempts = attempts),
        )
        val session = Session(camera, controller)
        sessions[cameraId] = session
        holdLocks()
        controller.setMuted(true)
        controller.start(camera.toStreamConfig(), StreamQuality.Main)
        session.watch = scope.launch {
            combine(recorder.status(cameraId), controller.state) { status, state -> status to state }.collect { (status, state) ->
                session.status = status
                session.state = state
                when {
                    status == RecordingStatus.Idle -> close(cameraId)
                    state is StreamState.Failed -> {
                        // The file so far was already saved when the stream dropped.
                        recorder.stop(cameraId)
                        recorder.reportError(cameraId, getString(R.string.recording_stream_lost, state.reason))
                    }
                    else -> updateNotification()
                }
            }
        }
    }

    private fun close(cameraId: String) {
        val session = sessions.remove(cameraId) ?: return
        session.watch?.cancel()
        session.controller.release()
        stopIfIdle()
    }

    private fun stopIfIdle() {
        if (sessions.isNotEmpty()) {
            updateNotification()
            return
        }
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // Stopping saves whatever has been recorded so far.
        sessions.keys.toList().forEach { id ->
            recorder.stop(id)
            sessions.remove(id)?.controller?.release()
        }
        errorWatch?.cancel()
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    private fun goForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, ONGOING_ID, buildNotification(), type)
    }

    @SuppressLint("MissingPermission") // Checked by canNotify().
    private fun updateNotification() {
        if (canNotify()) NotificationManagerCompat.from(this).notify(ONGOING_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val active = sessions.values.filter { it.status is RecordingStatus.Active && it.state == StreamState.Playing }
        val names = sessions.values.map { it.camera.name }
        val title = when {
            names.isEmpty() -> getString(R.string.recording_notification_starting)
            names.size == 1 -> getString(R.string.recording_notification_title, names.first())
            else -> resources.getQuantityString(R.plurals.recording_notification_title_many, names.size, names.size)
        }
        val text = when {
            sessions.values.any { it.state is StreamState.Reconnecting } -> getString(R.string.recording_notification_reconnecting)
            active.size < sessions.size -> getString(R.string.recording_notification_waiting)
            names.size > 1 -> names.joinToString()
            else -> getString(R.string.recording_notification_running)
        }
        val startedAt = active.mapNotNull { (it.status as? RecordingStatus.Active)?.startedAtMs }.minOrNull()
        val builder = NotificationCompat.Builder(this, ONGOING_CHANNEL)
            .setSmallIcon(R.drawable.ic_videocam)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent())
            .addAction(0, getString(R.string.stop_recording), stopIntent())
        if (startedAt != null) builder.setWhen(startedAt).setShowWhen(true).setUsesChronometer(true)
        return builder.build()
    }

    @SuppressLint("MissingPermission") // Checked by canNotify().
    private fun postAlert(title: String, message: String) {
        if (!canNotify()) return
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_videocam_off)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(this).notify(ALERT_ID, notification)
    }

    private fun canNotify(): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(this).areNotificationsEnabled()

    private fun openAppIntent(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun stopIntent(): PendingIntent = PendingIntent.getService(
        this,
        0,
        Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createChannels() {
        val manager = NotificationManagerCompat.from(this)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(ONGOING_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.recording_channel_name))
                .setDescription(getString(R.string.recording_channel_description))
                .build(),
        )
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(ALERT_CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(getString(R.string.recording_alert_channel_name))
                .setDescription(getString(R.string.recording_alert_channel_description))
                .build(),
        )
    }

    // The foreground service keeps the process alive; these keep the CPU and Wi-Fi awake with the screen off.
    // A recording runs until the person stops it. The newer low-latency Wi-Fi mode only applies in the foreground.
    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun holdLocks() {
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply { setReferenceCounted(false); acquire() }
        }
        if (wifiLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WAKE_LOCK_TAG)
                ?.apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        wifiLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
    }

    companion object {
        private const val ACTION_START = "uk.co.aaronburt.rtsp.action.START_RECORDING"
        private const val ACTION_STOP = "uk.co.aaronburt.rtsp.action.STOP_RECORDING"
        private const val EXTRA_CAMERA_ID = "uk.co.aaronburt.rtsp.extra.RECORD_CAMERA_ID"

        fun start(context: Context, cameraId: String) {
            val intent = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CAMERA_ID, cameraId)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
