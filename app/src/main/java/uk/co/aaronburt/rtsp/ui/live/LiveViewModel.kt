package uk.co.aaronburt.rtsp.ui.live

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.cast.CastController
import uk.co.aaronburt.rtsp.cast.NoCasting
import uk.co.aaronburt.rtsp.data.AppContainer
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraRepository
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.ptz.NoPtz
import uk.co.aaronburt.rtsp.ptz.PtzConnector
import uk.co.aaronburt.rtsp.ptz.PtzController
import uk.co.aaronburt.rtsp.ptz.PtzPreset
import uk.co.aaronburt.rtsp.player.StreamStatus
import uk.co.aaronburt.rtsp.recording.NoRecordingController
import uk.co.aaronburt.rtsp.recording.RecordingController
import uk.co.aaronburt.rtsp.recording.RecordingStatus

data class LiveState(
    val camera: Camera? = null,
    val quality: StreamQuality = StreamQuality.Main,
    val muted: Boolean = true,
    val recording: Boolean = false,
    val recordingSeconds: Int = 0,
    val recordingError: String? = null,
    val detailsOpen: Boolean = false,
    /** True once the camera has answered with PTZ controls. */
    val ptzAvailable: Boolean = false,
    val ptzPresets: List<PtzPreset> = emptyList(),
    val ptzError: String? = null,
    /** The cameras either side of this one in list order, for swiping; null when there is only one. */
    val previousCameraId: String? = null,
    val nextCameraId: String? = null,
)

/** The cameras before and after [id] in [ids], wrapping round at the ends. */
internal fun neighbours(ids: List<String>, id: String): Pair<String?, String?> {
    val index = ids.indexOf(id)
    if (index < 0 || ids.size < 2) return null to null
    return ids[(index - 1 + ids.size) % ids.size] to ids[(index + 1) % ids.size]
}

private sealed interface PtzCommand {
    data class Move(val pan: Float, val tilt: Float, val zoom: Float) : PtzCommand
    data object Stop : PtzCommand
    data class Preset(val token: String) : PtzCommand
}

class LiveViewModel(
    private val cameraId: String,
    private val repository: CameraRepository,
    private val recorder: RecordingController = NoRecordingController,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ptzConnector: PtzConnector = NoPtz,
    /** Casting to a TV. The screen talks to it directly: its state is app-wide, not this screen's. */
    val casting: CastController = NoCasting,
    /** The stream to start on; the sub stream when the phone is on mobile data and that setting is on. */
    initialQuality: StreamQuality = StreamQuality.Main,
) : ViewModel() {
    // Conflated, so a held joystick never queues up stale moves: only the newest command is sent.
    private val ptzCommands = Channel<PtzCommand>(Channel.CONFLATED)
    @Volatile private var ptzController: PtzController? = null
    @Volatile private var ptzMoving = false

    private val mutableState = MutableStateFlow(
        LiveState(
            camera = repository.get(cameraId),
            quality = initialQuality,
            muted = repository.get(cameraId)?.startMuted ?: true,
        ).withNeighbours(repository.cameras.value),
    )
    val state: StateFlow<LiveState> = mutableState

    init {
        observeRecording()
        connectPtz()
        viewModelScope.launch {
            repository.cameras.collect { cameras ->
                mutableState.update {
                    it.copy(camera = cameras.firstOrNull { camera -> camera.id == cameraId }).withNeighbours(cameras)
                }
            }
        }
    }

    private fun LiveState.withNeighbours(cameras: List<Camera>): LiveState {
        val (previous, next) = neighbours(cameras.map { it.id }, cameraId)
        return copy(previousCameraId = previous, nextCameraId = next)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeRecording() {
        viewModelScope.launch {
            recorder.status(cameraId)
                .flatMapLatest { status -> elapsedSeconds(status) }
                .collect { seconds ->
                    mutableState.update { it.copy(recording = seconds != null, recordingSeconds = seconds ?: 0) }
                }
        }
        viewModelScope.launch {
            recorder.errors.collect { error ->
                if (error.cameraId == cameraId) mutableState.update { it.copy(recordingError = error.message) }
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

    private fun connectPtz() {
        if (ptzConnector === NoPtz) return
        viewModelScope.launch {
            repository.cameras
                .mapNotNull { cameras -> cameras.firstOrNull { it.id == cameraId } }
                .distinctUntilChanged { old, new ->
                    old.activeUrl == new.activeUrl && old.username == new.username && old.password == new.password
                }
                .collectLatest { camera ->
                    val controller = try {
                        ptzConnector.connect(camera)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    } ?: return@collectLatest
                    ptzController = controller
                    mutableState.update { it.copy(ptzAvailable = true) }
                    try {
                        coroutineScope {
                            launch { sendPtzCommands(controller) }
                            val presets = try {
                                controller.presets()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                            mutableState.update { it.copy(ptzPresets = presets) }
                        }
                    } finally {
                        stopPtz()
                        mutableState.update {
                            it.copy(ptzAvailable = false, ptzPresets = emptyList(), ptzError = null)
                        }
                        ptzCommands.tryReceive()
                    }
                }
        }
    }

    private suspend fun sendPtzCommands(controller: PtzController) {
        for (command in ptzCommands) {
            try {
                when (command) {
                    is PtzCommand.Move -> controller.move(command.pan, command.tilt, command.zoom)
                    PtzCommand.Stop -> controller.stop()
                    is PtzCommand.Preset -> controller.gotoPreset(command.token)
                }
                ptzMoving = command is PtzCommand.Move
                if (mutableState.value.ptzError != null) mutableState.update { it.copy(ptzError = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { it.copy(ptzError = e.message ?: "The camera did not accept the command") }
            }
        }
    }

    /** Starts or changes a continuous move; speeds run from -1 to 1. */
    fun ptzMove(pan: Float, tilt: Float, zoom: Float = 0f) {
        if (!mutableState.value.ptzAvailable) return
        ptzCommands.trySend(if (pan == 0f && tilt == 0f && zoom == 0f) PtzCommand.Stop else PtzCommand.Move(pan, tilt, zoom))
    }

    fun ptzStop() {
        if (mutableState.value.ptzAvailable) ptzCommands.trySend(PtzCommand.Stop)
    }

    fun ptzGotoPreset(token: String) {
        if (mutableState.value.ptzAvailable) ptzCommands.trySend(PtzCommand.Preset(token))
    }

    override fun onCleared() {
        ptzCommands.close()
    }

    private fun stopPtz() {
        val controller = ptzController ?: return
        ptzController = null
        // Stop an in-flight move even if the screen or its connection has just closed.
        if (ptzMoving) CoroutineScope(Dispatchers.IO).launch { runCatching { controller.stop() } }
        ptzMoving = false
    }

    fun setQuality(quality: StreamQuality) {
        mutableState.update { it.copy(quality = quality) }
    }

    fun reportConnection(status: StreamStatus) {
        when (status) {
            StreamStatus.Live -> repository.reportConnection(cameraId, true)
            StreamStatus.Error -> repository.reportConnection(cameraId, false)
            StreamStatus.Pending -> Unit
        }
    }

    fun toggleMuted() {
        mutableState.update { it.copy(muted = !it.muted) }
    }

    fun toggleDetails() {
        mutableState.update { it.copy(detailsOpen = !it.detailsOpen) }
    }

    fun selectRemote(useRemote: Boolean) {
        val camera = repository.get(cameraId) ?: return
        if (camera.remoteUrl.isNullOrBlank() || camera.useRemote == useRemote) return
        repository.save(camera.copy(useRemote = useRemote))
    }

    fun toggleFavourite() {
        val camera = mutableState.value.camera ?: return
        repository.setFavourite(camera.id, !camera.favourite)
    }

    fun toggleRecording() {
        val camera = mutableState.value.camera ?: return
        if (mutableState.value.recording) {
            recorder.stop(camera.id)
        } else {
            mutableState.update { it.copy(recordingError = null) }
            recorder.start(camera.id, camera.name)
        }
    }

    companion object {
        const val ARG_ID = "id"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val handle: SavedStateHandle = createSavedStateHandle()
                LiveViewModel(
                    cameraId = checkNotNull(handle[ARG_ID]),
                    repository = container.cameraRepository,
                    recorder = container.recordingController,
                    ptzConnector = container.ptzConnector,
                    casting = container.casting,
                    initialQuality = startingQuality(
                        subStreamOnMobileData = container.uiPreferences.subStreamOnMobileData.value,
                        onMobileData = container.mobileData.onMobileData(),
                    ),
                )
            }
        }
    }
}

/** Live view starts on the main stream, or the sub stream on mobile data when that setting is on. */
internal fun startingQuality(subStreamOnMobileData: Boolean, onMobileData: Boolean): StreamQuality =
    if (subStreamOnMobileData && onMobileData) StreamQuality.Sub else StreamQuality.Main
