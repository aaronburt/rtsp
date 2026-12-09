package uk.co.aaronburt.rtsp.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Holds a deleted camera back for a few seconds so it can be undone. The camera disappears from every
 * list at once, but the saved camera, its snapshot and its settings are only removed once the time is up
 * or [commit] is called. If the app is killed in between, the camera is simply kept.
 */
class UndoableDeleteRepository(
    private val delegate: CameraRepository,
    private val scope: CoroutineScope,
    private val undoWindowMs: Long = UNDO_WINDOW_MS,
) : CameraRepository by delegate {
    private val pending = MutableStateFlow<Map<String, Camera>>(emptyMap())
    private val timers = mutableMapOf<String, Job>()
    private val mutableLastDeleted = MutableStateFlow<Camera?>(null)

    /** The camera deleted most recently that can still be brought back. */
    val lastDeleted: StateFlow<Camera?> = mutableLastDeleted.asStateFlow()

    override val cameras: StateFlow<List<Camera>> = combine(delegate.cameras, pending) { cameras, hidden ->
        if (hidden.isEmpty()) cameras else cameras.filterNot { it.id in hidden }
    }.stateIn(scope, SharingStarted.Eagerly, delegate.cameras.value)

    override fun get(id: String): Camera? = if (id in pending.value) null else delegate.get(id)

    override fun delete(id: String) {
        val camera = delegate.get(id) ?: return
        pending.update { it + (id to camera) }
        mutableLastDeleted.value = camera
        timers.remove(id)?.cancel()
        timers[id] = scope.launch {
            delay(undoWindowMs)
            commit(id)
        }
    }

    /** Brings a deleted camera back, if it has not been removed for good yet. */
    fun undo(id: String) {
        if (id !in pending.value) return
        timers.remove(id)?.cancel()
        pending.update { it - id }
        mutableLastDeleted.update { if (it?.id == id) null else it }
    }

    /** Removes a deleted camera for good, now rather than when the undo time runs out. */
    fun commit(id: String) {
        if (id !in pending.value) return
        timers.remove(id)?.cancel()
        delegate.delete(id)
        pending.update { it - id }
        mutableLastDeleted.update { if (it?.id == id) null else it }
    }

    companion object {
        const val UNDO_WINDOW_MS = 10_000L
    }
}
