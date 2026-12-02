package uk.co.aaronburt.rtsp.widget

import android.content.Context
import android.content.SharedPreferences

class WidgetPreferences(private val prefs: SharedPreferences) {
    /** Background refreshes stream video from every shown camera, so by default they wait for an unmetered network. */
    var unmeteredOnly: Boolean
        get() = prefs.getBoolean(KEY_UNMETERED_ONLY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_UNMETERED_ONLY, value).apply()
        }

    companion object {
        private const val PREFS = "widget"
        private const val KEY_UNMETERED_ONLY = "unmetered_only"

        fun create(context: Context) =
            WidgetPreferences(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}
