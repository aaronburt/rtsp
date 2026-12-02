package uk.co.aaronburt.rtsp.widget

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

class WidgetPreferences(private val prefs: SharedPreferences) {
    /** Background refreshes stream video from every shown camera, so by default they wait for an unmetered network. */
    var unmeteredOnly: Boolean
        get() = prefs.getBoolean(KEY_UNMETERED_ONLY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_UNMETERED_ONLY, value).apply()
        }

    /** A per-install secret that marks an open-camera intent as coming from this app's widget. */
    val intentToken: String
        get() = prefs.getString(KEY_INTENT_TOKEN, null) ?: synchronized(WidgetPreferences::class.java) {
            prefs.getString(KEY_INTENT_TOKEN, null) ?: UUID.randomUUID().toString().also {
                prefs.edit().putString(KEY_INTENT_TOKEN, it).commit()
            }
        }

    companion object {
        private const val PREFS = "widget"
        private const val KEY_UNMETERED_ONLY = "unmetered_only"
        private const val KEY_INTENT_TOKEN = "intent_token"

        fun create(context: Context) =
            WidgetPreferences(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}
