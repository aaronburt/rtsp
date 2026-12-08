package uk.co.aaronburt.rtsp.recording

import android.content.SharedPreferences
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.aaronburt.rtsp.diagnostics.AppLog

/** The most space recordings may take up before the oldest are deleted. */
enum class RecordingSizeLimit(val bytes: Long?) {
    NoLimit(null),
    Gb5(5L * GB),
    Gb20(20L * GB),
    Gb50(50L * GB),
}

/** How old a recording may get before it is deleted. */
enum class RecordingAgeLimit(val days: Long?) {
    Never(null),
    Week(7),
    Month(30),
    ThreeMonths(90),
}

private const val GB = 1024L * 1024L * 1024L

data class RetentionPolicy(
    val size: RecordingSizeLimit = RecordingSizeLimit.NoLimit,
    val age: RecordingAgeLimit = RecordingAgeLimit.Never,
) {
    val isOff: Boolean get() = size.bytes == null && age.days == null
}

/**
 * The recordings [policy] says to delete: first anything older than the age limit, then the oldest of the
 * rest until what is left fits the size limit. The newest recording is always kept, so a single long
 * recording that is bigger than the limit on its own is not deleted the moment it is saved.
 */
fun recordingsToDelete(recordings: List<Recording>, policy: RetentionPolicy, nowMs: Long): List<Recording> {
    if (policy.isOff || recordings.size <= 1) return emptyList()
    val newestFirst = recordings.sortedByDescending { it.modifiedMs }
    val newest = newestFirst.first()
    val cutoff = policy.age.days?.let { nowMs - TimeUnit.DAYS.toMillis(it) }
    val doomed = LinkedHashSet<Recording>()
    if (cutoff != null) newestFirst.drop(1).filterTo(doomed) { it.modifiedMs < cutoff }
    val maxBytes = policy.size.bytes
    if (maxBytes != null) {
        var total = newestFirst.filterNot { it in doomed }.sumOf { it.sizeBytes }
        for (oldest in newestFirst.asReversed()) {
            if (total <= maxBytes) break
            if (oldest === newest || oldest in doomed) continue
            doomed += oldest
            total -= oldest.sizeBytes
        }
    }
    return newestFirst.filter { it in doomed }.asReversed()
}

/** Where the retention policy is kept. */
interface RetentionStore {
    var policy: RetentionPolicy
}

class InMemoryRetentionStore(override var policy: RetentionPolicy = RetentionPolicy()) : RetentionStore

class SharedRetentionStore(private val prefs: SharedPreferences) : RetentionStore {
    override var policy: RetentionPolicy
        get() = RetentionPolicy(
            size = prefs.getString(KEY_SIZE, null)
                ?.let { name -> RecordingSizeLimit.entries.firstOrNull { it.name == name } }
                ?: RecordingSizeLimit.NoLimit,
            age = prefs.getString(KEY_AGE, null)
                ?.let { name -> RecordingAgeLimit.entries.firstOrNull { it.name == name } }
                ?: RecordingAgeLimit.Never,
        )
        set(value) = prefs.edit().putString(KEY_SIZE, value.size.name).putString(KEY_AGE, value.age.name).apply()

    private companion object {
        const val KEY_SIZE = "retention_size"
        const val KEY_AGE = "retention_age"
    }
}

/**
 * Deletes old recordings so background recording cannot fill the phone. It runs when the app starts,
 * when the policy changes and after every saved recording. Only files this app named are ever listed,
 * so other videos in a shared save folder are never touched.
 */
class RecordingRetention(
    private val store: RecordingStore,
    private val settings: RetentionStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutablePolicy = MutableStateFlow(settings.policy)
    private val running = Mutex()

    val policy: StateFlow<RetentionPolicy> = mutablePolicy.asStateFlow()

    fun setSizeLimit(limit: RecordingSizeLimit) = update(mutablePolicy.value.copy(size = limit))

    fun setAgeLimit(limit: RecordingAgeLimit) = update(mutablePolicy.value.copy(age = limit))

    private fun update(policy: RetentionPolicy) {
        settings.policy = policy
        mutablePolicy.value = policy
        requestPrune()
    }

    /** Prunes in the background; the scope decides the thread. */
    fun requestPrune() {
        if (mutablePolicy.value.isOff) return
        scope.launch { prune() }
    }

    /** Returns how many recordings were deleted. */
    suspend fun prune(): Int = running.withLock {
        val policy = mutablePolicy.value
        if (policy.isOff) return 0
        val doomed = try {
            recordingsToDelete(store.list(), policy, clock())
        } catch (error: Exception) {
            AppLog.w(TAG, "Couldn't list recordings to prune: ${error.message}")
            return 0
        }
        var deleted = 0
        for (recording in doomed) {
            val ok = try {
                store.delete(recording.id)
            } catch (error: IOException) {
                false
            } catch (error: SecurityException) {
                false
            }
            if (ok) deleted++
        }
        if (doomed.isNotEmpty()) AppLog.i(TAG, "Deleted $deleted of ${doomed.size} old recordings")
        deleted
    }

    private companion object {
        const val TAG = "Retention"
    }
}

/** Passes everything to [delegate], and asks for old recordings to be pruned after each one is saved. */
class PruningRecordingStore(
    private val delegate: RecordingStore,
    private val afterCommit: () -> Unit,
) : RecordingStore by delegate {
    override fun commit(pending: PendingRecording) {
        delegate.commit(pending)
        afterCommit()
    }
}
