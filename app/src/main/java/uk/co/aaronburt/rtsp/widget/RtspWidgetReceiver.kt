package uk.co.aaronburt.rtsp.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

class RtspWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RtspWidget()

    /** The first widget was placed: start the background refresh. */
    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetScheduler.schedulePeriodic(context, WidgetPreferences.create(context).unmeteredOnly)
    }

    /** The last widget was removed: nothing needs refreshing any more. */
    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetScheduler.cancelPeriodic(context)
    }
}
