package uk.co.aaronburt.rtsp.ui.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode { System, Light, Dark }

/** Settings for how the app looks and where it opens. Kept apart from [DisplayPreferences] so each stays small. */
interface UiPreferences {
    val themeMode: StateFlow<ThemeMode>

    /** Live view starts on the sub stream when the phone is on mobile data. */
    val subStreamOnMobileData: StateFlow<Boolean>

    /** Opening the app goes back to the camera or multiview that was open last. */
    val resumeLastView: StateFlow<Boolean>

    /** Snapshots saved to the gallery get the camera name and time drawn in a corner. */
    val stampSnapshots: StateFlow<Boolean>

    /** The last screen worth going back to, as a route, or null for the camera list. */
    val lastView: String?

    fun setThemeMode(mode: ThemeMode)

    fun setSubStreamOnMobileData(enabled: Boolean)

    fun setResumeLastView(enabled: Boolean)

    fun setStampSnapshots(enabled: Boolean)

    fun setLastView(route: String?)
}

class InMemoryUiPreferences(
    themeMode: ThemeMode = ThemeMode.Dark,
    subStreamOnMobileData: Boolean = true,
    resumeLastView: Boolean = false,
    stampSnapshots: Boolean = true,
    lastView: String? = null,
) : UiPreferences {
    private var storedLastView = lastView
    override val lastView: String? get() = storedLastView

    private val mutableThemeMode = MutableStateFlow(themeMode)
    private val mutableSubStream = MutableStateFlow(subStreamOnMobileData)
    private val mutableResume = MutableStateFlow(resumeLastView)
    private val mutableStamp = MutableStateFlow(stampSnapshots)

    override val themeMode: StateFlow<ThemeMode> = mutableThemeMode.asStateFlow()
    override val subStreamOnMobileData: StateFlow<Boolean> = mutableSubStream.asStateFlow()
    override val resumeLastView: StateFlow<Boolean> = mutableResume.asStateFlow()
    override val stampSnapshots: StateFlow<Boolean> = mutableStamp.asStateFlow()

    override fun setThemeMode(mode: ThemeMode) {
        mutableThemeMode.value = mode
    }

    override fun setSubStreamOnMobileData(enabled: Boolean) {
        mutableSubStream.value = enabled
    }

    override fun setResumeLastView(enabled: Boolean) {
        mutableResume.value = enabled
    }

    override fun setStampSnapshots(enabled: Boolean) {
        mutableStamp.value = enabled
    }

    override fun setLastView(route: String?) {
        storedLastView = route
    }
}

class SharedUiPreferences(private val prefs: SharedPreferences) : UiPreferences {
    private val mutableThemeMode = MutableStateFlow(
        ThemeMode.entries.firstOrNull { it.name == prefs.getString(KEY_THEME, null) } ?: ThemeMode.Dark,
    )
    private val mutableSubStream = MutableStateFlow(prefs.getBoolean(KEY_SUB_ON_MOBILE, true))
    private val mutableResume = MutableStateFlow(prefs.getBoolean(KEY_RESUME, false))
    private val mutableStamp = MutableStateFlow(prefs.getBoolean(KEY_STAMP, true))

    override val themeMode: StateFlow<ThemeMode> = mutableThemeMode.asStateFlow()
    override val subStreamOnMobileData: StateFlow<Boolean> = mutableSubStream.asStateFlow()
    override val resumeLastView: StateFlow<Boolean> = mutableResume.asStateFlow()
    override val stampSnapshots: StateFlow<Boolean> = mutableStamp.asStateFlow()

    override val lastView: String?
        get() = prefs.getString(KEY_LAST_VIEW, null)

    override fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
        mutableThemeMode.value = mode
    }

    override fun setSubStreamOnMobileData(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SUB_ON_MOBILE, enabled).apply()
        mutableSubStream.value = enabled
    }

    override fun setResumeLastView(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RESUME, enabled).apply()
        mutableResume.value = enabled
    }

    override fun setStampSnapshots(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STAMP, enabled).apply()
        mutableStamp.value = enabled
    }

    override fun setLastView(route: String?) {
        if (route == lastView) return
        prefs.edit().putString(KEY_LAST_VIEW, route).apply()
    }

    companion object {
        private const val PREFS = "ui"
        private const val KEY_THEME = "theme"
        private const val KEY_SUB_ON_MOBILE = "sub_stream_on_mobile_data"
        private const val KEY_RESUME = "resume_last_view"
        private const val KEY_STAMP = "stamp_snapshots"
        private const val KEY_LAST_VIEW = "last_view"

        fun create(context: Context) = SharedUiPreferences(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}
