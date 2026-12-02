package uk.co.aaronburt.rtsp.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Background refresh for the widget. There is one periodic job while a widget is placed, and a one-off
 * job for the refresh button. Both are ordinary work: no foreground service, no exact alarm.
 */
object WidgetScheduler {
    const val PERIODIC_WORK = "widget_refresh_periodic"
    const val MANUAL_WORK = "widget_refresh_now"
    const val REFRESH_INTERVAL_MINUTES = 30L

    fun schedulePeriodic(
        context: Context,
        unmeteredOnly: Boolean,
        policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP,
    ) {
        val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(REFRESH_INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(constraints(if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK, policy, request)
    }

    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK)
    }

    /** The refresh button. Someone asked for it, so any connected network will do. */
    fun refreshNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setConstraints(constraints(NetworkType.CONNECTED))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(MANUAL_WORK, ExistingWorkPolicy.KEEP, request)
    }

    /** Re-creates the periodic job after the network setting changed, if a widget is placed. */
    fun onNetworkSettingChanged(context: Context) {
        if (hasWidgets(context)) {
            schedulePeriodic(
                context,
                WidgetPreferences.create(context).unmeteredOnly,
                ExistingPeriodicWorkPolicy.UPDATE,
            )
        }
    }

    /** Makes sure the periodic job exists while a widget does, for example after the data was cleared. */
    fun ensureScheduled(context: Context) {
        if (hasWidgets(context)) schedulePeriodic(context, WidgetPreferences.create(context).unmeteredOnly)
    }

    fun hasWidgets(context: Context): Boolean = widgetIds(context).isNotEmpty()

    /** Layouts every placed widget may show, in portrait and in landscape. */
    fun layouts(context: Context): List<WidgetLayout> {
        val manager = AppWidgetManager.getInstance(context)
        return widgetIds(context).flatMap { id ->
            val options = manager.getAppWidgetOptions(id)
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            listOf(layoutFor(minWidth, maxHeight), layoutFor(maxWidth, minHeight))
        }
    }

    private fun widgetIds(context: Context): IntArray = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, RtspWidgetReceiver::class.java))

    private fun constraints(network: NetworkType) = Constraints.Builder().setRequiredNetworkType(network).build()
}
