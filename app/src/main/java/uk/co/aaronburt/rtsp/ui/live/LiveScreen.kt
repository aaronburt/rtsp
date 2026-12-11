package uk.co.aaronburt.rtsp.ui.live

import android.content.res.Configuration
import android.graphics.Rect
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.recording.NoRecordingStore
import uk.co.aaronburt.rtsp.recording.RecordingStore
import uk.co.aaronburt.rtsp.recording.ReplayBuffer
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ui.theme.DarkVideoArea
import uk.co.aaronburt.rtsp.cast.CastState
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.displayUrl
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.player.StreamStatus
import uk.co.aaronburt.rtsp.player.StreamDetails
import uk.co.aaronburt.rtsp.player.RtspTransport
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.ui.components.ImmersiveEffect
import uk.co.aaronburt.rtsp.ui.components.LandscapeLockEffect
import uk.co.aaronburt.rtsp.ui.components.SegmentedToggle
import uk.co.aaronburt.rtsp.ui.components.StatusDot
import uk.co.aaronburt.rtsp.ui.components.formatElapsed
import uk.co.aaronburt.rtsp.ui.components.rememberClock
import uk.co.aaronburt.rtsp.ui.theme.Danger
import uk.co.aaronburt.rtsp.ui.theme.MonoSmall
import uk.co.aaronburt.rtsp.ui.theme.OnDangerContainer
import uk.co.aaronburt.rtsp.ui.theme.RecordingContainer
import uk.co.aaronburt.rtsp.ui.theme.RecordingText
import uk.co.aaronburt.rtsp.ui.theme.Scrim

@Composable
fun LiveScreen(
    viewModel: LiveViewModel,
    playerSlot: PlayerSlot,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    showClock: Boolean,
    allowRecording: Boolean,
    pinchToZoom: Boolean,
    modifier: Modifier = Modifier,
    onPlayback: ((String) -> Unit)? = null,
    /** Opens another camera in place of this one, after a sideways swipe on the video. */
    onSwitchCamera: ((String) -> Unit)? = null,
    /** Draws the camera name and time on saved snapshots. */
    stampSnapshots: Boolean = false,
    zoomPresets: ZoomPresetStore = NoZoomPresets,
    autoPictureInPicture: Boolean = false,
    replayStore: RecordingStore = NoRecordingStore,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val camera = state.camera
    if (camera == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.camera_missing),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BackHandler(onBack = onBack)
        return
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val pictureInPicture = LocalPictureInPicture.current
    val pipState by pictureInPicture.state.collectAsStateWithLifecycle()
    val videoOnly by rememberUpdatedState(pipState.videoOnly)
    var fullscreenOverride by rememberSaveable(camera.id) { mutableStateOf<Boolean?>(null) }
    val fullscreen = pipState.videoOnly || (fullscreenOverride ?: landscape)
    if (fullscreenOverride == true) LandscapeLockEffect()
    ImmersiveEffect(enabled = fullscreen && !pipState.videoOnly)
    BackHandler(enabled = fullscreenOverride == true && !pipState.videoOnly) { fullscreenOverride = false }
    val clock = rememberClock(enabled = showClock)
    // Status and snapshot source change rarely and the whole screen depends on them. Stream details change
    // every second, so they live in their own state that only the open details panel and PiP read.
    val playerInfo = remember(camera.id) { mutableStateOf(PlayerInfo()) }
    val playerDetails = remember(camera.id) { mutableStateOf(StreamDetails()) }
    val status = playerInfo.value.status
    val snapshot = rememberSnapshotAction(
        camera.id,
        playerInfo.value.snapshotSource,
        stampName = camera.name.takeIf { stampSnapshots },
    )
    val scope = rememberCoroutineScope()
    val replay = remember(camera.id, allowRecording, replayStore) {
        if (allowRecording && replayStore !== NoRecordingStore) ReplayBuffer() else null
    }
    val replayReady = replay?.ready?.collectAsStateWithLifecycle()?.value == true
    var savingReplay by remember(camera.id) { mutableStateOf(false) }
    val replaySaved = stringResource(R.string.replay_saved)
    val replayFailed = stringResource(R.string.replay_failed)
    val saveReplay: () -> Unit = save@{
        if (savingReplay || status != StreamStatus.Live) return@save
        val clip = replay?.snapshot() ?: return@save
        val endMs = System.currentTimeMillis()
        savingReplay = true
        scope.launch {
            val message = try {
                withContext(Dispatchers.IO) { clip.save(replayStore, camera.name, endMs) }
                replaySaved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                replayFailed
            } finally {
                savingReplay = false
            }
            snapshot.messages.showSnackbar(message)
        }
    }
    val canSaveReplay = replayReady && !savingReplay && status == StreamStatus.Live
    var videoBounds by remember(camera.id) { mutableStateOf<Rect?>(null) }
    val trackBounds = Modifier.onGloballyPositioned {
        val bounds = it.boundsInWindow()
        videoBounds = Rect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt())
    }
    val pipFailure = stringResource(R.string.pip_unavailable)
    val pipEnabled = pictureInPicture.supported && playerInfo.value.snapshotSource != null
    val enterPip = {
        if (!pictureInPicture.enter(playerDetails.value.frameSize?.aspectRatio ?: (16f / 9f), videoBounds)) {
            scope.launch { snapshot.messages.showSnackbar(pipFailure) }
        }
        Unit
    }
    // The zoom state lives inside ZoomableVideo; the swipe handler only needs to peek at it when a swipe ends.
    val zoomRef = remember(camera.id) { arrayOfNulls<VideoZoomState>(1) }
    val swipe = Modifier.swipeToSwitch(
        enabled = onSwitchCamera != null && !pipState.videoOnly && state.nextCameraId != null,
        isZoomed = { (zoomRef[0]?.transform?.scale ?: 1f) > 1f },
        onSwipe = { direction ->
            val target = if (direction == SwipeDirection.Next) state.nextCameraId else state.previousCameraId
            if (target != null && target != camera.id) onSwitchCamera?.invoke(target)
        },
    )
    var presets by remember(camera.id) { mutableStateOf(zoomPresets.presets(camera.id)) }
    val savePresets = remember(camera.id) {
        { updated: List<ZoomPreset> ->
            presets = updated
            zoomPresets.setPresets(camera.id, updated)
        }
    }
    val frameAspect by remember(camera.id) { derivedStateOf { playerDetails.value.frameSize?.aspectRatio } }
    val autoEnter = if (autoPictureInPicture && pipEnabled) AutoEnterRequest(frameAspect ?: (16f / 9f), videoBounds) else null
    LaunchedEffect(pictureInPicture, autoEnter) { pictureInPicture.setAutoEnter(autoEnter) }
    DisposableEffect(pictureInPicture) { onDispose { pictureInPicture.setAutoEnter(null) } }
    val player = remember(camera.id, replay) {
        movableContentOf { current: Camera, quality: StreamQuality, muted: Boolean, zoomEnabled: Boolean ->
            ZoomableVideo(
                enabled = zoomEnabled,
                controlsVisible = !videoOnly,
                presets = presets,
                onPresetsChange = savePresets,
            ) {
                val zoom = LocalVideoZoom.current
                SideEffect { zoomRef[0] = zoom }
                CompositionLocalProvider(LocalReplayBuffer provides replay) {
                    playerSlot(current, quality, muted, Modifier.fillMaxSize()) {
                        if (it.status != playerInfo.value.status) viewModel.reportConnection(it.status)
                        playerInfo.value = it.copy(details = StreamDetails())
                        playerDetails.value = it.details
                    }
                }
            }
        }
    }

    if (fullscreen) {
        DarkVideoArea {
            Box(modifier = modifier.fillMaxSize().background(Color.Black).then(trackBounds).then(swipe)) {
                player(camera, state.quality, state.muted, pinchToZoom)
                if (!pipState.videoOnly) {
                    VideoOverlays(
                        clock = clock,
                        showClock = showClock,
                        status = status,
                        fullscreen = true,
                        onFullscreen = { fullscreenOverride = false },
                        onBack = onBack,
                        onSnapshot = snapshot.capture,
                        snapshotEnabled = snapshot.enabled,
                        showReplay = replay != null,
                        replayEnabled = canSaveReplay,
                        onSaveReplay = saveReplay,
                        onPictureInPicture = enterPip,
                        showPictureInPicture = pictureInPicture.supported,
                        pictureInPictureEnabled = pipEnabled,
                        modifier = Modifier.fillMaxSize(),
                    )
                    SnackbarHost(snapshot.messages, Modifier.align(Alignment.BottomCenter).padding(bottom = 60.dp))
                }
            }
        }
        return
    }

    val castState by viewModel.casting.state.collectAsStateWithLifecycle()
    val castingHere = (castState as? CastState.Active)?.cameraId == camera.id
    var castPicker by remember { mutableStateOf(false) }
    if (castPicker) {
        CastDeviceDialog(
            controller = viewModel.casting,
            onPick = { device ->
                castPicker = false
                viewModel.casting.start(camera.id, camera.name, state.quality, device)
            },
            onDismiss = { castPicker = false },
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            LiveHeader(
                camera = camera,
                onBack = onBack,
                onToggleFavourite = viewModel::toggleFavourite,
                onEdit = { onEdit(camera.id) },
                castingHere = castingHere,
                onCast = { if (castingHere) viewModel.casting.stop() else castPicker = true },
            )
            DarkVideoArea {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black).then(trackBounds).then(swipe)) {
                    player(camera, state.quality, state.muted, pinchToZoom)
                    VideoOverlays(
                        clock = clock,
                        showClock = showClock,
                        status = status,
                        fullscreen = false,
                        onFullscreen = { fullscreenOverride = true },
                        onBack = onBack,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            StatsRow(state = state, status = status, readDetails = { playerDetails.value }, onToggleDetails = viewModel::toggleDetails)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!camera.remoteUrl.isNullOrBlank()) {
                    SegmentedToggle(
                        options = listOf(false, true),
                        selected = camera.isRemote,
                        label = { stringResource(if (it) R.string.stream_remote else R.string.stream_home) },
                        onSelect = viewModel::selectRemote,
                    )
                }
                if (allowRecording || state.recording) {
                    val toggleRecording = rememberRecordingToggle(recording = state.recording, toggle = viewModel::toggleRecording)
                    RecordButton(
                        recording = state.recording,
                        seconds = state.recordingSeconds,
                        onClick = toggleRecording,
                    )
                }
                if (replay != null) {
                    ActionButton(
                        icon = R.drawable.ic_history,
                        label = stringResource(R.string.save_replay),
                        enabled = canSaveReplay,
                        onClick = saveReplay,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                CastStatusCard(
                    state = castState,
                    cameraId = camera.id,
                    onStop = viewModel.casting::stop,
                    onDismissError = viewModel.casting::dismissError,
                )
                state.recordingError?.let { message ->
                    Text(
                        text = stringResource(R.string.recording_failed, message),
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton(
                        icon = R.drawable.ic_photo_camera,
                        label = stringResource(R.string.action_snapshot),
                        enabled = snapshot.enabled,
                        onClick = snapshot.capture,
                        modifier = Modifier.weight(1f),
                    )
                    ActionButton(
                        icon = if (state.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up,
                        label = stringResource(if (state.muted) R.string.action_unmute else R.string.action_mute),
                        enabled = true,
                        onClick = viewModel::toggleMuted,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (onPlayback != null && camera.recorderType != RecorderType.Off) {
                    ActionButton(
                        icon = R.drawable.ic_history,
                        label = stringResource(R.string.action_playback),
                        enabled = true,
                        onClick = { onPlayback(camera.id) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.ptzAvailable) {
                    PtzPanel(
                        presets = state.ptzPresets,
                        error = state.ptzError,
                        onMove = viewModel::ptzMove,
                        onStop = viewModel::ptzStop,
                        onPreset = viewModel::ptzGotoPreset,
                    )
                }
                if (pictureInPicture.supported) {
                    ActionButton(
                        icon = R.drawable.ic_picture_in_picture,
                        label = stringResource(R.string.action_picture_in_picture),
                        enabled = pipEnabled,
                        onClick = enterPip,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SegmentedToggle(
                    options = StreamQuality.entries,
                    selected = state.quality,
                    label = {
                        stringResource(
                            if (it == StreamQuality.Main) R.string.stream_main else R.string.stream_sub,
                        )
                    },
                    onSelect = viewModel::setQuality,
                )
            }
        }
        SnackbarHost(snapshot.messages, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun LiveHeader(
    camera: Camera,
    onBack: () -> Unit,
    onToggleFavourite: () -> Unit,
    onEdit: () -> Unit,
    castingHere: Boolean,
    onCast: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_back),
                contentDescription = stringResource(R.string.back),
            )
        }
        Text(
            text = camera.name,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onToggleFavourite, modifier = Modifier.size(44.dp)) {
            Icon(
                painter = painterResource(
                    if (camera.favourite) R.drawable.ic_star_filled else R.drawable.ic_star,
                ),
                contentDescription = stringResource(
                    if (camera.favourite) R.string.unfavourite else R.string.favourite,
                ),
                tint = if (camera.favourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
        CastHeaderButton(castingHere = castingHere, onClick = onCast)
        IconButton(onClick = onEdit, modifier = Modifier.size(44.dp)) {
            Icon(
                painter = painterResource(R.drawable.ic_edit),
                contentDescription = stringResource(R.string.edit_camera),
            )
        }
    }
}

@Composable
private fun VideoOverlays(
    clock: State<String>,
    showClock: Boolean,
    status: StreamStatus,
    fullscreen: Boolean,
    onFullscreen: () -> Unit,
    onBack: () -> Unit,
    onSnapshot: () -> Unit = {},
    snapshotEnabled: Boolean = false,
    showReplay: Boolean = false,
    replayEnabled: Boolean = false,
    onSaveReplay: () -> Unit = {},
    onPictureInPicture: () -> Unit = {},
    showPictureInPicture: Boolean = false,
    pictureInPictureEnabled: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        if (fullscreen) {
            OverlayButton(
                icon = R.drawable.ic_arrow_back,
                description = stringResource(R.string.back),
                onClick = onBack,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            )
        }
        if (fullscreen || showClock) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Scrim)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (fullscreen) StatusDot(status = status)
                if (showClock) {
                    Text(text = clock.value, style = MonoSmall, color = Color.White)
                }
            }
        }
        OverlayButton(
            icon = if (fullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen,
            description = stringResource(if (fullscreen) R.string.exit_fullscreen else R.string.fullscreen),
            onClick = onFullscreen,
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
        )
        if (fullscreen) {
            Row(modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OverlayButton(R.drawable.ic_photo_camera, stringResource(R.string.action_snapshot),
                    onSnapshot, enabled = snapshotEnabled)
                if (showReplay) {
                    OverlayButton(R.drawable.ic_history, stringResource(R.string.save_replay),
                        onSaveReplay, enabled = replayEnabled)
                }
                if (showPictureInPicture) {
                    OverlayButton(R.drawable.ic_picture_in_picture, stringResource(R.string.action_picture_in_picture),
                        onPictureInPicture, enabled = pictureInPictureEnabled)
                }
            }
        }
    }
}

@Composable
private fun OverlayButton(
    icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(44.dp).clip(CircleShape).background(Scrim),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = description,
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.38f),
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun StatsRow(state: LiveState, status: StreamStatus, readDetails: () -> StreamDetails, onToggleDetails: () -> Unit) {
    val camera = state.camera ?: return
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().height(44.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(status = status)
            Spacer(modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = onToggleDetails,
                modifier = Modifier
                    .height(36.dp)
                    .semantics { selected = state.detailsOpen },
                border = BorderStroke(0.dp, Color.Transparent),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.stream_details),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
                Icon(
                    painter = painterResource(R.drawable.ic_expand_more),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (state.detailsOpen) {
            // Read here, so a closed panel does not recompose when the bitrate changes.
            val details = readDetails()
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                DetailLine(stringResource(R.string.detail_url), displayUrl(camera))
                DetailLine(
                    stringResource(R.string.detail_transport),
                    when (details.transport) {
                        RtspTransport.TCP -> stringResource(R.string.transport_tcp)
                        RtspTransport.UDP -> stringResource(R.string.transport_udp)
                        null -> stringResource(R.string.detail_unknown)
                    },
                )
                DetailLine(
                    stringResource(R.string.detail_resolution),
                    details.frameSize?.let { "${it.width} × ${it.height}" } ?: stringResource(R.string.detail_unknown),
                )
                DetailLine(
                    stringResource(R.string.detail_frame_rate),
                    details.frameRate?.let { String.format(Locale.getDefault(), "%.1f fps", it) }
                        ?: stringResource(R.string.detail_unknown),
                )
                DetailLine(stringResource(R.string.detail_codec), details.codec ?: stringResource(R.string.detail_unknown))
                DetailLine(
                    stringResource(R.string.detail_video_bitrate),
                    details.videoBitrate?.let { stringResource(R.string.detail_kbps, it / 1000) }
                        ?: stringResource(R.string.detail_unknown),
                )
                DetailLine(
                    stringResource(R.string.detail_reconnect),
                    stringResource(if (camera.autoReconnect) R.string.on else R.string.off),
                )
            }
        }
        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 4.dp),
        )
        Text(text = value, style = MonoSmall)
    }
}

/**
 * Recording carries on in the background with a notification to stop it. On Android 13 and later that
 * notification needs permission, so starting a recording asks for it once. Recording starts either way.
 */
@Composable
private fun rememberRecordingToggle(recording: Boolean, toggle: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentToggle by rememberUpdatedState(toggle)
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { currentToggle() }
    return {
        val needsPermission = !recording && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) askPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else currentToggle()
    }
}

@Composable
private fun RecordButton(recording: Boolean, seconds: Int, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (recording) RecordingContainer else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.5.dp, if (recording) Danger else MaterialTheme.colorScheme.outline),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(if (recording) RoundedCornerShape(3.dp) else CircleShape)
                    .background(Danger),
            )
            Text(
                text = stringResource(if (recording) R.string.stop_recording else R.string.record),
                color = if (recording) OnDangerContainer else MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (recording) {
                Text(text = formatElapsed(seconds), style = MonoSmall.copy(fontSize = 14.sp), color = RecordingText)
            }
        }
    }
}

@Composable
private fun ActionButton(
    icon: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { role = Role.Button },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(painter = painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp))
            Text(text = label, style = MaterialTheme.typography.labelMedium)
        }
    }
}
