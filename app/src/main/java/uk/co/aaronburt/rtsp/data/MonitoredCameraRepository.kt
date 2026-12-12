package uk.co.aaronburt.rtsp.data

import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uk.co.aaronburt.rtsp.player.CameraConnectionTester
import uk.co.aaronburt.rtsp.player.ConnectionResult

/** How long a camera confirmed online is trusted before [MonitoredCameraRepository.refresh] tests it again. */
const val ONLINE_RECHECK_MS = 5 * 60_000L

/**
 * Connection status is session data: never persist a guessed online flag with a saved camera.
 *
 * Every check streams video from the camera, so checks only run when something asks for them: [refresh]
 * from a screen that shows status, [retry], or an edited endpoint. Starting the process, for example
 * for the widget's background job, tests nothing.
 */
class MonitoredCameraRepository(
    private val delegate: CameraRepository,
    private val tester: CameraConnectionTester,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onlineRecheckMs: Long = ONLINE_RECHECK_MS,
) : CameraRepository by delegate {
    private data class Health(
        val status: CameraConnectionStatus,
        val reason: String? = null,
        val since: String? = null,
    )

    private val health = MutableStateFlow<Map<String, Health>>(emptyMap())
    private val jobs = mutableMapOf<String, Job>()
    private val external = mutableSetOf<String>()
    // When each camera was last seen online. Kept out of [health] so that confirming it emits nothing.
    private val confirmedAt = mutableMapOf<String, Long>()
    private val permits = Semaphore(2)

    override val cameras = combine(delegate.cameras, health) { list, states ->
        list.map { camera -> decorate(camera, states[camera.id]) }
    }.stateIn(
        scope, SharingStarted.Eagerly,
        delegate.cameras.value.map { decorate(it, null) },
    )

    init {
        scope.launch {
            var previous = emptyMap<String, Camera>()
            delegate.cameras.collect { list ->
                val current = list.associateBy { it.id }
                (previous.keys - current.keys).forEach { jobs.remove(it)?.cancel() }
                health.update { it.filterKeys(current::containsKey) }
                external.retainAll(current.keys)
                confirmedAt.keys.retainAll(current.keys)
                // Only an edited endpoint is rechecked here. A camera that has just loaded or been added
                // waits for refresh(), which the camera list calls as soon as it is on screen.
                list.filter { camera -> previous[camera.id]?.let { !sameEndpoint(it, camera) } == true }
                    .forEach { retry(it.id) }
                previous = current
            }
        }
    }

    override fun get(id: String): Camera? = delegate.get(id)?.let { decorate(it, health.value[id]) }

    /** Tests every camera that is not already being checked, except those seen online in the last few minutes. */
    override fun refresh() {
        val now = clock()
        delegate.cameras.value.forEach {
            if (jobs[it.id]?.isActive != true && it.id !in external && !recentlyOnline(it.id, now)) retry(it.id)
        }
    }

    override fun retry(id: String) {
        val camera = delegate.get(id) ?: return
        external -= id
        jobs.remove(id)?.cancel()
        setHealth(id, Health(CameraConnectionStatus.Checking))
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                permits.withPermit { tester.test(camera) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ConnectionResult.Failed("Could not connect to the camera")
            }
            if (!sameEndpoint(delegate.get(id), camera)) return@launch
            when (result) {
                ConnectionResult.Available -> markOnline(id)
                is ConnectionResult.Failed -> markOffline(id, result.reason)
            }
        }
        jobs[id] = job
        job.start()
    }

    override fun reportConnection(id: String, online: Boolean) {
        if (delegate.get(id) == null) return
        external -= id
        jobs.remove(id)?.cancel()
        if (online) {
            markOnline(id)
        } else if (health.value[id]?.status != CameraConnectionStatus.Offline) {
            // A repeated report keeps the time the camera first went offline.
            markOffline(id, null)
        }
    }

    override fun beginExternalCheck(id: String) {
        if (delegate.get(id) == null) return
        jobs.remove(id)?.cancel()
        external += id
        setHealth(id, Health(CameraConnectionStatus.Checking))
    }

    override fun endExternalCheck(id: String) {
        if (!external.remove(id)) return
        if (health.value[id]?.status == CameraConnectionStatus.Checking) health.update { it - id }
    }

    override fun delete(id: String) {
        external -= id
        jobs.remove(id)?.cancel()
        confirmedAt -= id
        health.update { it - id }
        delegate.delete(id)
    }

    private fun recentlyOnline(id: String, now: Long): Boolean {
        if (health.value[id]?.status != CameraConnectionStatus.Online) return false
        val at = confirmedAt[id] ?: return false
        return now - at < onlineRecheckMs
    }

    private fun markOnline(id: String) {
        confirmedAt[id] = clock()
        setHealth(id, Health(CameraConnectionStatus.Online))
    }

    private fun markOffline(id: String, reason: String?) {
        confirmedAt -= id
        setHealth(id, offline(reason))
    }

    private fun setHealth(id: String, value: Health) {
        health.update { it + (id to value) }
    }

    private fun offline(reason: String?) = Health(
        CameraConnectionStatus.Offline, reason,
        LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
    )

    private fun decorate(camera: Camera, value: Health?): Camera = camera.copy(
        online = value?.status != CameraConnectionStatus.Offline,
        connectionStatus = value?.status ?: CameraConnectionStatus.Unknown,
        connectionError = value?.reason,
        offlineSince = value?.since,
    )

    private fun sameEndpoint(first: Camera?, second: Camera): Boolean = first != null &&
        first.activeUrl == second.activeUrl && first.activeSubUrl == second.activeSubUrl &&
            first.isRemote == second.isRemote && first.username == second.username && first.password == second.password &&
            first.transport == second.transport && first.latencyMs == second.latencyMs
}
