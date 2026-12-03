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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraRepository
import uk.co.aaronburt.rtsp.playback.PlaybackBackend
import uk.co.aaronburt.rtsp.playback.DownloadStatus
import uk.co.aaronburt.rtsp.playback.NoPlaybackDownloader
import uk.co.aaronburt.rtsp.playback.PlaybackBackendProvider
import uk.co.aaronburt.rtsp.playback.PlaybackDownloader
import uk.co.aaronburt.rtsp.playback.PlaybackException
import uk.co.aaronburt.rtsp.playback.PlaybackSource
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.playback.RecordingSpan
import uk.co.aaronburt.rtsp.player.VideoSampleTap
import uk.co.aaronburt.rtsp.recording.NoRecordingController
import uk.co.aaronburt.rtsp.recording.RecordingController
import uk.co.aaronburt.rtsp.recording.RecordingStatus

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
    /** True when the recorder can copy footage to the device, so the clip and download controls show. */
    val canDownload: Boolean = false,
    /** Start and end of the clip the person has marked to download, in recorder time. */
    val clipStart: LocalDateTime? = null,
    val clipEnd: LocalDateTime? = null,
    /** The download of this camera's footage; [DownloadStatus.Idle] when another camera's is running. */
    val download: DownloadStatus = DownloadStatus.Idle,
    /** Whether what is playing is being saved to a recording, and for how long. */
    val recording: Boolean = false,
    val recordingSeconds: Int = 0,
    val recordingError: String? = null,
    /** A problem with the marked clip, such as an end before the start. */
    val clipError: String? = null,
) {
    /** The marked clip, or null until both ends are set and the end is after the start. */
    val clip: Pair<LocalDateTime, LocalDateTime>? get() {
        val start = clipStart ?: return null
        val end = clipEnd ?: return null
        return if (end.isAfter(start)) start to end else null
    }

    /** Recordings merged where one file follows straight on from the last, for the timeline and list. */
    val segments: List<RecordingSpan> get() = mergeSpans(recordings)
}

class PlaybackViewModel(
    private val cameraId: String,
    private val repository: CameraRepository,
    private val backends: PlaybackBackendProvider,
    private val today: () -> LocalDate = LocalDate::now,
    private val downloader: PlaybackDownloader = NoPlaybackDownloader,
    /** Saves what is playing. Its key for this camera is [recordingKey]. */
    private val recorder: RecordingController = NoRecordingController,
    /** Where the player sends the video it decodes, for [recorder]. */
    val sampleTap: VideoSampleTap? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val recordingKey = playbackRecordingKey(cameraId)
    private val mutableState = MutableStateFlow(
        PlaybackState(camera = repository.get(cameraId), day = today(), today = today()),
    )
    val state: StateFlow<PlaybackState> = mutableState

    private var backend: PlaybackBackend? = null
    private var loadJob: Job? = null
    private var openJob: Job? = null

    init {
        load()
        observeDownload()
        observeRecording()
    }

    override fun onCleared() {
        recorder.stop(recordingKey)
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
                    recorder.stop(recordingKey)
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
            recorder.stop(recordingKey)
            mutableState.update { it.copy(source = null, ended = true) }
        }
    }

    fun onPlayerError(reason: String) {
        recorder.stop(recordingKey)
        mutableState.update { it.copy(playerError = reason) }
    }

    /** Starts or stops saving what is playing. It carries on across skips, as a new file for each stream. */
    fun toggleRecording() {
        val camera = mutableState.value.camera ?: return
        if (mutableState.value.recording) {
            recorder.stop(recordingKey)
        } else {
            mutableState.update { it.copy(recordingError = null) }
            recorder.start(recordingKey, camera.name + RECORDING_TITLE_SUFFIX)
        }
    }

    /** Marks where the clip to download starts: the time being played, or the one last picked. */
    fun markClipStart() {
        val position = mutableState.value.position ?: return
        mutableState.update { it.copy(clipStart = position.withNano(0), clipError = null) }
    }

    fun markClipEnd() {
        val position = mutableState.value.position ?: return
        mutableState.update { it.copy(clipEnd = position.withNano(0), clipError = null) }
    }

    fun clearClip() = mutableState.update { it.copy(clipStart = null, clipEnd = null, clipError = null) }

    /** Copies the marked clip to the device. */
    fun downloadClip() {
        val clip = mutableState.value.clip
        if (clip == null) {
            mutableState.update { it.copy(clipError = CLIP_NEEDS_RANGE) }
            return
        }
        download(clip.first, clip.second)
    }

    /** Copies one recording, or a run of touching recordings, to the device. */
    fun downloadSegment(segment: RecordingSpan) = download(segment.start, segment.end)

    fun cancelDownload() = downloader.cancel()

    fun dismissDownload() = downloader.dismiss()

    private fun download(from: LocalDateTime, to: LocalDateTime) {
        val camera = mutableState.value.camera ?: return
        val current = backend ?: return
        if (!current.canDownload) return
        downloader.start(camera.id, camera.name + RECORDING_TITLE_SUFFIX, current, mutableState.value.recordings, from, to)
    }

    private fun observeDownload() {
        viewModelScope.launch {
            downloader.status.collect { status ->
                val mine = when (status) {
                    DownloadStatus.Idle -> status
                    is DownloadStatus.Running -> status.takeIf { it.cameraId == cameraId }
                    is DownloadStatus.Done -> status.takeIf { it.cameraId == cameraId }
                    is DownloadStatus.Failed -> status.takeIf { it.cameraId == cameraId }
                }
                mutableState.update { it.copy(download = mine ?: DownloadStatus.Idle) }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeRecording() {
        viewModelScope.launch {
            recorder.status(recordingKey)
                .flatMapLatest { status -> elapsedSeconds(status) }
                .collect { seconds ->
                    mutableState.update { it.copy(recording = seconds != null, recordingSeconds = seconds ?: 0) }
                }
        }
        viewModelScope.launch {
            recorder.errors.collect { error ->
                if (error.cameraId == recordingKey) mutableState.update { it.copy(recordingError = error.message) }
            }
        }
    }

    private fun elapsedSeconds(status: RecordingStatus): Flow<Int?> = when (status) {
        RecordingStatus.Idle -> flowOf(null)
        RecordingStatus.Waiting -> flowOf(0)
        is RecordingStatus.Active -> flow {
            while (true) {
                emit(((clock() - status.startedAtMs) / 1000).toInt().coerceAtLeast(0))
                delay(1000)
            }
        }
    }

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
                mutableState.update { it.copy(type = resolved.type, canSearch = resolved.canSearch, canDownload = resolved.canDownload) }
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
        private const val RECORDING_TITLE_SUFFIX = " DVR"
        private const val CLIP_NEEDS_RANGE = "Set a start and an end, with the end after the start."

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val handle: SavedStateHandle = createSavedStateHandle()
                PlaybackViewModel(
                    cameraId = handle.get<String>(ARG_ID).orEmpty(),
                    repository = container.cameraRepository,
                    backends = container.playbackBackends,
                    downloader = container.playbackDownloader,
                    recorder = container.playbackRecorder,
                    sampleTap = container.playbackRecorder.tapFor(playbackRecordingKey(handle.get<String>(ARG_ID).orEmpty())),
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

/** The key playback recordings go by in the recorder, kept apart from a live recording of the same camera. */
internal fun playbackRecordingKey(cameraId: String) = "playback:$cameraId"
