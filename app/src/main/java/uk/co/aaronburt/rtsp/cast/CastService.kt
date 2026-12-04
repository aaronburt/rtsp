package uk.co.aaronburt.rtsp.cast

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.discovery.AndroidLocalNetwork
import uk.co.aaronburt.rtsp.player.LiveStreamController
import uk.co.aaronburt.rtsp.player.Media3Engine
import uk.co.aaronburt.rtsp.player.ReconnectPolicy
import uk.co.aaronburt.rtsp.player.StreamState
import uk.co.aaronburt.rtsp.player.toStreamConfig

private const val CHANNEL = "casting"
private const val NOTIFICATION_ID = 1101
private const val LOCK_TAG = "rtsp:casting"
private const val RECONNECT_ATTEMPTS = 10

/**
 * Casts a camera to a TV. The TV cannot play the camera's RTSP stream itself, so this service holds the
 * camera connection, repackages its video (without re-encoding) and serves it on the local network, then
 * tells the TV to play it. It runs in the foreground so casting carries on with the app closed or the
 * screen off, and its notification can stop it.
 */
class CastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: Session? = null
    /** Stopping the previous TV session, which a new one waits for so the two cannot overlap. */
    private var stopping: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val app get() = application as RtspApplication
    private val controller get() = app.container.casting as? ServiceCastController

    private class Session(
        val request: CastRequest,
        val server: CastHttpServer,
        val tap: CastStreamTap,
        val stream: LiveStreamController,
        val target: CastTargetSession,
    ) {
        var jobs = mutableListOf<Job>()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.cast_channel_name))
                .setDescription(getString(R.string.cast_channel_description))
                .build(),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(controller?.request)
        when (intent?.action) {
            ACTION_START -> controller?.request?.let(::begin) ?: finish()
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private fun begin(request: CastRequest) {
        val previous = session
        if (previous != null && previous.request == request) return
        previous?.let(::end)
        val casting = controller ?: return finish()
        val camera = app.container.cameraRepository.get(request.cameraId)
        val host = AndroidLocalNetwork(this).localAddress()?.address
        if (camera == null || host == null) {
            fail(request, getString(if (camera == null) R.string.cast_error_camera_missing else R.string.cast_error_no_wifi))
            return
        }
        val stream = CastStream()
        val server = try {
            CastHttpServer(stream).start()
        } catch (e: Exception) {
            fail(request, e.message ?: getString(R.string.cast_error_generic))
            return
        }
        val tap = CastStreamTap(stream) { mime ->
            scope.launch { fail(request, getString(R.string.cast_error_codec, mime ?: "?")) }
        }
        val player = LiveStreamController(
            Media3Engine(this, tap, headless = true),
            scope,
            ReconnectPolicy(maxAttempts = if (camera.autoReconnect) RECONNECT_ATTEMPTS else 0),
        )
        val target: CastTargetSession = when (val device = request.device) {
            is CastDevice.Chromecast -> ChromecastSession(device) { reason ->
                scope.launch { if (reason == null) stopCasting() else fail(request, reason) }
            }
            is CastDevice.Dlna -> DlnaSession(device)
        }
        val current = Session(request, server, tap, player, target)
        session = current
        holdLocks()
        player.setMuted(true)
        player.start(camera.toStreamConfig(), request.quality)
        current.jobs += scope.launch {
            player.state.collect { state ->
                if (state is StreamState.Failed) fail(request, getString(R.string.cast_error_stream, state.reason))
            }
        }
        current.jobs += scope.launch {
            try {
                stopping?.join()
                target.play(CastUrls(hls = server.hlsUrl(host), liveTs = server.liveTsUrl(host)), camera.name)
                if (session === current) {
                    casting.update(CastState.Active(request.cameraId, request.cameraName, request.device, connected = true))
                    updateNotification()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(request, e.message ?: getString(R.string.cast_error_generic))
            }
        }
        updateNotification()
    }

    private fun fail(request: CastRequest, message: String) {
        if (session?.request != null && session?.request != request) return
        controller?.request = null
        controller?.update(CastState.Failed(request.cameraId, message))
        finish()
    }

    private fun stopCasting() {
        controller?.request = null
        controller?.update(CastState.Idle)
        finish()
    }

    private fun finish() {
        session?.let(::end)
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun end(ended: Session) {
        ended.jobs.forEach { it.cancel() }
        ended.stream.release()
        ended.tap.release()
        // The service may be on its way out, so stopping the TV must not depend on its scope.
        val before = stopping
        stopping = CoroutineScope(Dispatchers.IO).launch {
            before?.join()
            withContext(NonCancellable) { ended.target.stop() }
            ended.server.close()
        }
        if (session === ended) session = null
    }

    override fun onDestroy() {
        session?.let(::end)
        if (controller?.state?.value is CastState.Active) controller?.update(CastState.Idle)
        controller?.request = null
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    private fun goForeground(request: CastRequest?) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(request), type)
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(session?.request)) }
    }

    private fun buildNotification(request: CastRequest?): Notification {
        val connected = (controller?.state?.value as? CastState.Active)?.connected == true
        val title = if (request == null) {
            getString(R.string.cast_notification_starting)
        } else {
            getString(R.string.cast_notification_title, request.cameraName, request.device.name)
        }
        val text = getString(if (connected) R.string.cast_notification_running else R.string.cast_notification_connecting)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent())
            .addAction(0, getString(R.string.cast_stop), stopIntent())
            .build()
    }

    private fun openAppIntent(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun stopIntent(): PendingIntent = PendingIntent.getService(
        this,
        0,
        Intent(this, CastService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // The TV pulls the stream from this phone, so keep the CPU and Wi-Fi awake while casting.
    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun holdLocks() {
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, LOCK_TAG)
                .apply { setReferenceCounted(false); acquire() }
        }
        if (wifiLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, LOCK_TAG)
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
        private const val ACTION_START = "uk.co.aaronburt.rtsp.action.START_CASTING"
        private const val ACTION_STOP = "uk.co.aaronburt.rtsp.action.STOP_CASTING"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, CastService::class.java).setAction(ACTION_START))
        }

        /** Stops casting if it is running. Does nothing otherwise. */
        fun stop(context: Context) {
            context.stopService(Intent(context, CastService::class.java))
        }
    }
}
