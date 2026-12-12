package uk.co.aaronburt.rtsp.ui.multiview

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.cast.CastController
import uk.co.aaronburt.rtsp.cast.CastDevice
import uk.co.aaronburt.rtsp.cast.CastGrid
import uk.co.aaronburt.rtsp.cast.CastState
import uk.co.aaronburt.rtsp.cast.MULTIVIEW_CAST_ID
import uk.co.aaronburt.rtsp.cast.NoCasting
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.player.StreamStatus
import uk.co.aaronburt.rtsp.ui.cameras.CamerasViewModel
import uk.co.aaronburt.rtsp.ui.components.ImmersiveEffect
import uk.co.aaronburt.rtsp.ui.components.KeepScreenOnEffect
import uk.co.aaronburt.rtsp.ui.components.LandscapeLockEffect
import uk.co.aaronburt.rtsp.ui.components.SnapshotImage
import uk.co.aaronburt.rtsp.ui.components.StatusDot
import uk.co.aaronburt.rtsp.ui.components.rememberClock
import uk.co.aaronburt.rtsp.ui.components.rememberSnapshot
import uk.co.aaronburt.rtsp.ui.live.CastDeviceDialog
import uk.co.aaronburt.rtsp.ui.live.CastHeaderButton
import uk.co.aaronburt.rtsp.ui.live.CastStatusCard
import uk.co.aaronburt.rtsp.ui.live.PlayerSlot
import uk.co.aaronburt.rtsp.ui.theme.Danger
import uk.co.aaronburt.rtsp.ui.theme.DangerContainer
import uk.co.aaronburt.rtsp.ui.theme.DangerText
import uk.co.aaronburt.rtsp.ui.theme.MonoTiny
import uk.co.aaronburt.rtsp.ui.theme.OfflineVideo
import uk.co.aaronburt.rtsp.ui.theme.OnDangerContainer
import uk.co.aaronburt.rtsp.ui.theme.Scrim

enum class GridLayout(val columns: Int, val rows: Int, val label: String) {
    Single(1, 1, "1"),
    Quad(2, 2, "2×2"),
    Six(3, 2, "2×3"),
    Nine(3, 3, "3×3"),
    ;

    /** Nine full-resolution decoders exceed what most phones can run at once, so 3×3 always uses sub streams. */
    val allowsMainStream: Boolean get() = this != Nine
}

@Composable
fun MultiviewScreen(
    viewModel: CamerasViewModel,
    playerSlot: PlayerSlot,
    onOpenCamera: (String) -> Unit,
    onExit: () -> Unit,
    showClock: Boolean,
    useMainStream: Boolean,
    modifier: Modifier = Modifier,
    casting: CastController = NoCasting,
    chosenCameraIds: List<String> = emptyList(),
    onChooseCameras: (List<String>) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var layoutIndex by rememberSaveable { mutableIntStateOf(GridLayout.Quad.ordinal) }
    val layout = GridLayout.entries[layoutIndex]
    var page by rememberSaveable { mutableIntStateOf(0) }
    var wallDisplay by rememberSaveable { mutableStateOf(false) }
    val shown = multiviewCameras(state.all, chosenCameraIds)
    val pages = pageCount(shown.size, layout)
    val currentPage = page.coerceIn(0, pages - 1)
    val onPage = camerasOnPage(shown, layout, currentPage)
    var choosing by remember { mutableStateOf(false) }
    if (choosing) {
        MultiviewCameraPicker(
            cameras = state.all,
            chosen = chosenCameraIds.toSet(),
            onDone = { picked ->
                choosing = false
                // Every camera picked is the same as no choice, which also keeps new cameras showing.
                onChooseCameras(if (picked.size == state.all.size) emptyList() else picked)
                page = 0
            },
            onDismiss = { choosing = false },
        )
    }
    val quality = if (useMainStream && layout.allowsMainStream) StreamQuality.Main else StreamQuality.Sub
    val clock = rememberClock(enabled = showClock)
    LandscapeLockEffect()
    ImmersiveEffect(enabled = true)

    val castState by casting.state.collectAsStateWithLifecycle()
    val castingGrid = (castState as? CastState.Active)?.takeIf { it.cameraId == MULTIVIEW_CAST_ID }
    val showingWallDisplay = wallDisplay && castingGrid == null
    val exitWallDisplay = { wallDisplay = false }
    BackHandler(enabled = showingWallDisplay, onBack = exitWallDisplay)

    val gridTitle = stringResource(R.string.multiview_cast_title)
    val gridFor = { forLayout: GridLayout ->
        val firstOnPage = shown.indexOfFirst { it.id == onPage.firstOrNull()?.id }.coerceAtLeast(0)
        val grid = camerasOnPage(shown, forLayout, firstOnPage / (forLayout.columns * forLayout.rows))
        CastGrid(grid.map { it.id }, forLayout.columns, forLayout.rows)
    }
    val qualityFor = { forLayout: GridLayout ->
        if (useMainStream && forLayout.allowsMainStream) StreamQuality.Main else StreamQuality.Sub
    }
    var castWarning by remember { mutableStateOf(false) }
    var castPicker by remember { mutableStateOf(false) }
    if (castWarning) {
        MultiviewCastWarning(
            cameras = onPage.size,
            onContinue = {
                castWarning = false
                castPicker = true
            },
            onDismiss = { castWarning = false },
        )
    }
    if (castPicker) {
        CastDeviceDialog(
            controller = casting,
            onPick = { device: CastDevice ->
                castPicker = false
                val single = onPage.firstOrNull()
                if (layout == GridLayout.Single && single != null) {
                    // One camera needs no grid: send its video on as it is, which costs far less.
                    casting.start(single.id, single.name, quality, device)
                } else {
                    casting.startGrid(gridFor(layout), gridTitle, quality, device)
                }
            },
            onDismiss = { castPicker = false },
        )
    }

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (castingGrid != null) {
                MultiviewCastingPanel(
                    deviceName = castingGrid.device.name,
                    connected = castingGrid.connected,
                    cameras = onPage.size,
                    onStop = casting::stop,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            } else Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (castState is CastState.Failed && !showingWallDisplay) {
                    Box(modifier = Modifier.background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp)) {
                        CastStatusCard(
                            state = castState,
                            cameraId = MULTIVIEW_CAST_ID,
                            onStop = casting::stop,
                            onDismissError = casting::dismissError,
                        )
                    }
                }
                repeat(layout.rows) { row ->
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        repeat(layout.columns) { column ->
                            val camera = onPage.getOrNull(row * layout.columns + column)
                            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                if (camera != null) {
                                    key(camera.id) {
                                        MultiviewTile(
                                            camera = camera,
                                            quality = quality,
                                            playerSlot = playerSlot,
                                            openOnTap = !showingWallDisplay,
                                            onOpen = { onOpenCamera(camera.id) },
                                            onRetry = { viewModel.retry(camera.id) },
                                            onStatus = { viewModel.reportConnection(camera.id, it) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!showingWallDisplay) {
                ControlRail(
                    clock = clock,
                    showClock = showClock,
                    layout = layout,
                    onLayout = { picked ->
                        page = pageAfterLayoutChange(currentPage, layout, picked)
                        layoutIndex = picked.ordinal
                        // Recast the new grid to the same TV. A single tile keeps the grid already on the TV.
                        if (castingGrid != null && picked != GridLayout.Single) {
                            casting.startGrid(gridFor(picked), gridTitle, qualityFor(picked), castingGrid.device)
                        }
                    },
                    onExit = onExit,
                    onEnterWallDisplay = { wallDisplay = true }.takeIf { castingGrid == null && onPage.isNotEmpty() },
                    page = currentPage,
                    pages = pages,
                    onNextPage = {
                        page = (currentPage + 1) % pages
                        // A grid on the TV follows the page shown here.
                        if (castingGrid != null && layout != GridLayout.Single) {
                            val next = camerasOnPage(shown, layout, page)
                            casting.startGrid(CastGrid(next.map { it.id }, layout.columns, layout.rows), gridTitle, quality, castingGrid.device)
                        }
                    },
                    onChooseCameras = { choosing = true },
                    castingGrid = castingGrid != null,
                    onCast = {
                        when {
                            castingGrid != null -> casting.stop()
                            layout == GridLayout.Single -> castPicker = true
                            else -> castWarning = true
                        }
                    },
                )
            }
        }
        if (showingWallDisplay) {
            WallDisplayControls(clock = clock, showClock = showClock, onExit = exitWallDisplay)
        }
    }
}

@Composable
private fun BoxScope.WallDisplayControls(clock: State<String>, showClock: Boolean, onExit: () -> Unit) {
    KeepScreenOnEffect()
    if (showClock) {
        Text(
            text = clock.value,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .background(Scrim, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            style = MonoTiny,
            color = Color.White,
        )
    }
    IconButton(
        onClick = onExit,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(8.dp)
            .size(48.dp)
            .background(Scrim, RoundedCornerShape(12.dp)),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_fullscreen_exit),
            contentDescription = stringResource(R.string.multiview_exit_wall_display),
            tint = Color.White,
        )
    }
}

@Composable
private fun MultiviewTile(
    camera: Camera,
    quality: StreamQuality,
    playerSlot: PlayerSlot,
    openOnTap: Boolean,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    onStatus: (StreamStatus) -> Unit,
) {
    val openLabel = stringResource(R.string.multiview_open, camera.name)
    val snapshot = rememberSnapshot(camera.id)
    var playerStatus by remember(camera.id) { mutableStateOf(StreamStatus.Pending) }
    val status = if (camera.online) playerStatus else StreamStatus.Error
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (camera.online && openOnTap) {
                    Modifier.clickable(onClickLabel = openLabel, onClick = onOpen)
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) { contentDescription = camera.name },
    ) {
        if (camera.online) {
            playerSlot(camera, quality, true, Modifier.fillMaxSize()) {
                // Called again every second with new stream details, which a tile does not show.
                if (it.status != playerStatus) {
                    playerStatus = it.status
                    onStatus(it.status)
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(OfflineVideo)
                    .border(1.5.dp, Danger),
                contentAlignment = Alignment.Center,
            ) {
                if (snapshot != null) {
                    SnapshotImage(snapshot, Modifier.matchParentSize(), alpha = 0.35f)
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_videocam_off),
                        contentDescription = null,
                        tint = DangerText,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(R.string.camera_offline_since, camera.offlineSince.orEmpty()),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DangerText,
                    )
                    Surface(
                        onClick = onRetry,
                        modifier = Modifier.height(32.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = DangerContainer,
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.retry),
                                color = OnDangerContainer,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(Scrim)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusDot(status = status, size = 8.dp)
            Text(
                text = camera.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun ControlRail(
    clock: State<String>,
    showClock: Boolean,
    layout: GridLayout,
    onLayout: (GridLayout) -> Unit,
    onExit: () -> Unit,
    onEnterWallDisplay: (() -> Unit)?,
    page: Int,
    pages: Int,
    onNextPage: () -> Unit,
    onChooseCameras: () -> Unit,
    castingGrid: Boolean,
    onCast: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier.width(76.dp).fillMaxHeight().background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = onExit, modifier = Modifier.size(44.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = stringResource(R.string.multiview_exit),
                    )
                }
                if (onEnterWallDisplay != null) {
                    TextButton(
                        onClick = onEnterWallDisplay,
                        modifier = Modifier.heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.multiview_wall_display),
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (showClock) {
                    Text(text = clock.value, style = MonoTiny.copy(fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Column(
                    modifier = Modifier.padding(4.dp).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    GridLayout.entries.forEach { option ->
                        val selected = option == layout
                        Box(
                            modifier = Modifier
                                .size(width = 52.dp, height = 36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = { onLayout(option) }),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = option.label,
                                style = MonoTiny.copy(fontSize = 13.sp),
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (pages > 1) {
                    val pageLabel = stringResource(R.string.multiview_next_page, page + 1, pages)
                    TextButton(
                        onClick = onNextPage,
                        modifier = Modifier.height(36.dp).semantics { contentDescription = pageLabel },
                    ) {
                        Text(text = "${page + 1}/$pages", style = MonoTiny.copy(fontSize = 13.sp))
                    }
                }
                IconButton(onClick = onChooseCameras, modifier = Modifier.size(40.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_edit),
                        contentDescription = stringResource(R.string.multiview_choose_cameras),
                    )
                }
                CastHeaderButton(castingHere = castingGrid, onClick = onCast)
            }
        }
    }
}

/** A checklist of every camera. Nothing ticked is not allowed, since an empty grid shows nothing. */
@Composable
private fun MultiviewCameraPicker(
    cameras: List<Camera>,
    chosen: Set<String>,
    onDone: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var ticked by remember {
        mutableStateOf(if (chosen.isEmpty()) cameras.map { it.id }.toSet() else chosen.intersect(cameras.map { it.id }.toSet()))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.multiview_choose_cameras)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                cameras.forEach { camera ->
                    val checked = camera.id in ticked
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = {
                                ticked = if (it) ticked + camera.id else ticked - camera.id
                            })
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(text = camera.name, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ticked.isNotEmpty(),
                onClick = { onDone(cameras.map { it.id }.filter { it in ticked }) },
            ) { Text(stringResource(R.string.multiview_choose_done)) }
        },
        dismissButton = {
            TextButton(onClick = { ticked = cameras.map { it.id }.toSet() }) {
                Text(stringResource(R.string.multiview_choose_all))
            }
        },
    )
}

/** Says what casting the grid costs before it starts: the phone has to re-encode it, unlike a single camera. */
@Composable
private fun MultiviewCastWarning(cameras: Int, onContinue: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.multiview_cast_warning_title)) },
        text = { Text(stringResource(R.string.multiview_cast_warning_body, cameras)) },
        confirmButton = { TextButton(onClick = onContinue) { Text(stringResource(R.string.multiview_cast_warning_continue)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Stands in for the grid while it is on the TV. The phone already decodes every camera for the TV, so
 * playing them here as well would double the work and the camera connections.
 */
@Composable
private fun MultiviewCastingPanel(
    deviceName: String,
    connected: Boolean,
    cameras: Int,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.background(MaterialTheme.colorScheme.background).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (connected) {
                Icon(
                    painter = painterResource(R.drawable.ic_cast),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
            }
            Text(
                text = stringResource(
                    if (connected) R.string.multiview_casting_title else R.string.cast_status_connecting,
                    deviceName,
                ),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.multiview_casting_body, cameras),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(360.dp),
            )
            TextButton(onClick = onStop) { Text(stringResource(R.string.cast_stop)) }
        }
    }
}
