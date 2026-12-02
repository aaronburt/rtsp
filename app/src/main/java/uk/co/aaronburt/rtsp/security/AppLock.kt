package uk.co.aaronburt.rtsp.security

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long the app can stay in the background before it asks to be unlocked again. */
enum class AppLockTimeout(val millis: Long) {
    Immediately(0),
    OneMinute(60_000),
    FiveMinutes(5 * 60_000),
}

/** Where the app lock settings are kept. */
interface AppLockStore {
    var enabled: Boolean
    var timeout: AppLockTimeout
}

class InMemoryAppLockStore(
    override var enabled: Boolean = false,
    override var timeout: AppLockTimeout = AppLockTimeout.Immediately,
) : AppLockStore

class SharedAppLockStore(private val prefs: SharedPreferences) : AppLockStore {
    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    override var timeout: AppLockTimeout
        get() = prefs.getString(KEY_TIMEOUT, null)
            ?.let { name -> AppLockTimeout.entries.firstOrNull { it.name == name } }
            ?: AppLockTimeout.Immediately
        set(value) = prefs.edit().putString(KEY_TIMEOUT, value.name).apply()

    companion object {
        private const val PREFS = "app_lock"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_TIMEOUT = "timeout"

        fun create(context: Context) =
            SharedAppLockStore(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }
}

/**
 * Decides when the app is locked. It starts locked whenever the lock is on, and locks again when the
 * app comes back after being in the background for at least the chosen timeout.
 *
 * The clock is monotonic (time since boot), so changing the phone's date or time cannot skip the lock.
 */
class AppLock(
    private val store: AppLockStore,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val mutableEnabled = MutableStateFlow(store.enabled)
    private val mutableTimeout = MutableStateFlow(store.timeout)
    private val mutableLocked = MutableStateFlow(store.enabled)
    private var backgroundedAt: Long? = null

    val enabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()
    val timeout: StateFlow<AppLockTimeout> = mutableTimeout.asStateFlow()
    val locked: StateFlow<Boolean> = mutableLocked.asStateFlow()

    /**
     * True while the system unlock prompt is showing. On some Android versions the PIN or pattern screen
     * is a separate activity, which stops ours; that must not count as leaving the app.
     */
    var authenticating: Boolean = false

    /** Turning the lock on does not lock straight away, since the person has just proved who they are. */
    fun setEnabled(enabled: Boolean) {
        store.enabled = enabled
        mutableEnabled.value = enabled
        if (!enabled) mutableLocked.value = false
    }

    fun setTimeout(timeout: AppLockTimeout) {
        store.timeout = timeout
        mutableTimeout.value = timeout
    }

    fun onBackground() {
        if (!authenticating) backgroundedAt = clock()
    }

    fun onForeground() {
        val since = backgroundedAt ?: return
        backgroundedAt = null
        if (mutableEnabled.value && clock() - since >= mutableTimeout.value.millis) mutableLocked.value = true
    }

    fun unlock() {
        mutableLocked.value = false
    }
}
