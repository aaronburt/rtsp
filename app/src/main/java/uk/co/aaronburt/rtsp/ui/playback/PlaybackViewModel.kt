package uk.co.aaronburt.rtsp.ui.playback

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraRepository
import uk.co.aaronburt.rtsp.playback.PlaybackBackend
import uk.co.aaronburt.rtsp.playback.PlaybackBackendProvider
import uk.co.aaronburt.rtsp.playback.PlaybackException
import uk.co.aaronburt.rtsp.playback.PlaybackSource
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.playback.RecordingSpan

data class PlaybackState(
    val camera: Camera? = null,
    val day: LocalDate,
    val today: LocalDate,
    val type: RecorderType? = null,
    /** False for recorder types that cannot list recordings: the timeline then just picks a time. */
    val canSearch: Boolean = true,
    val loading: Boolean = false,
    val recordings: List<RecordingSpan> = emptyList(),
    /** Why the recorder or its recordings could not be reached. */
    val error: String? = null,
    val source: PlaybackSource? = null,
    /** Bumped on every new stream, so asking for the same time twice still restarts the player. */
    val sourceGeneration: Int = 0,
    val paused: Boolean = false,
    /** The recorder time being shown, or the time that will play next. */
    val position: LocalDateTime? = null,
    val playerError: String? = null,
    val ended: Boolean = false,
) {
    /** Recordings merged where one file follows straight on from the last, for the timeline and list. */
    val segments: List<RecordingSpan> get() = mergeSpans(recordings)
}

class PlaybackViewModel(
    private val cameraId: String,
    private val repository: CameraRepository,
    private val backends: PlaybackBackendProvider,
    private val today: () -> LocalDate = LocalDate::now,
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        PlaybackState(camera = repository.get(cameraId), day = today(), today = today()),
    )
    val state: StateFlow<PlaybackState> = mutableState

    private var backend: PlaybackBackend? = null
    private var loadJob: Job? = null
    private var openJob: Job? = null

    init {
        load()
    }

    fun previousDay() = showDay(mutableState.value.day.minusDays(1))

    fun nextDay() {
        val next = mutableState.value.day.plusDays(1)
        if (!next.isAfter(today())) showDay(next)
    }

    fun showDay(day: LocalDate) {
        if (day == mutableState.value.day) return
        openJob?.cancel()
        mutableState.update {
            it.copy(day = day, today = today(), recordings = emptyList(), source = null, position = null, ended = false, playerError = null)
        }
        load()
    }

    fun retry() {
        backend = null
        load()
    }

    /** Plays from [time] on the shown day, or from the next recording after it. */
    fun playAt(time: LocalDateTime) {
        val current = backend ?: return
        openJob?.cancel()
        mutableState.update { it.copy(position = time, playerError = null, ended = false, paused = false) }
        openJob = viewModelScope.launch {
            val source = try {
                current.open(time, mutableState.value.recordings)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutableState.update { it.copy(playerError = describe(e)) }
                return@launch
            }
            mutableState.update { state ->
                if (source == null) {
                    state.copy(source = null, ended = true)
                } else {
                    state.copy(source = source, position = source.start, sourceGeneration = state.sourceGeneration + 1)
                }
            }
        }
    }

    fun togglePause() = mutableState.update { it.copy(paused = !it.paused) }

    /** Jumps by [seconds] from the current position by opening a new stream there. */
    fun skip(seconds: Long) {
        val position = mutableState.value.position ?: return
        val target = position.plusSeconds(seconds)
        val day = mutableState.value.day
        val clamped = when {
            target.isBefore(day.atStartOfDay()) -> day.atStartOfDay()
            !target.isBefore(day.plusDays(1).atStartOfDay()) -> day.atTime(23, 59, 59)
            else -> target
        }
        playAt(clamped)
    }

    /** The player reports how far into the current stream it is. */
    fun onProgress(elapsedMs: Long) {
        val source = mutableState.value.source ?: return
        mutableState.update { it.copy(position = source.start.plus(Duration.ofMillis(elapsedMs.coerceAtLeast(0)))) }
    }

    /** The current stream finished: carry on with the next recording, so a day plays through. */
    fun onEnded() {
        val state = mutableState.value
        val source = state.source ?: return
        val reached = state.position ?: source.start
        val next = state.recordings.filter { it.start.isAfter(source.start) && !it.end.isBefore(reached) }.minByOrNull { it.start }
        if (state.canSearch && next != null) {
            playAt(if (next.start.isAfter(reached)) next.start else reached)
        } else {
            mutableState.update { it.copy(source = null, ended = true) }
        }
    }

    fun onPlayerError(reason: String) = mutableState.update { it.copy(playerError = reason) }

    private fun load() {
        loadJob?.cancel()
        val camera = repository.get(cameraId) ?: run {
            mutableState.update { it.copy(camera = null) }
            return
        }
        val day = mutableState.value.day
        mutableState.update { it.copy(camera = camera, loading = true, error = null) }
        loadJob = viewModelScope.launch {
            try {
                val resolved = backend ?: backends.forCamera(camera).also { backend = it }
                mutableState.update { it.copy(type = resolved.type, canSearch = resolved.canSearch) }
                val recordings = if (resolved.canSearch) resolved.recordings(day) else emptyList()
                mutableState.update { if (it.day == day) it.copy(recordings = recordings, loading = false) else it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                mutableState.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is PlaybackException -> e.message ?: "Playback failed"
        else -> e.message?.let { "Playback failed: $it" } ?: "Playback failed"
    }

    companion object {
        const val ARG_ID = "id"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val handle: SavedStateHandle = createSavedStateHandle()
                PlaybackViewModel(
                    cameraId = handle.get<String>(ARG_ID).orEmpty(),
                    repository = container.cameraRepository,
                    backends = container.playbackBackends,
                )
            }
        }
    }
}

/** Joins spans that touch or overlap (allowing [gapSeconds] between them) into continuous segments. */
internal fun mergeSpans(spans: List<RecordingSpan>, gapSeconds: Long = 2): List<RecordingSpan> {
    val merged = mutableListOf<RecordingSpan>()
    for (span in spans.sortedBy { it.start }) {
        val last = merged.lastOrNull()
        if (last != null && !span.start.isAfter(last.end.plusSeconds(gapSeconds))) {
            if (span.end.isAfter(last.end)) merged[merged.lastIndex] = last.copy(end = span.end, reference = null)
        } else {
            merged += span.copy(reference = null)
        }
    }
    return merged
}
