package uk.co.aaronburt.rtsp.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.win32.StdCallLibrary
import java.awt.Frame
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.player.toStreamConfig

private enum class Screen { Cameras, Multiview, Recordings, Settings }
private val accent = Color(0xff79dac5)
private val previewBackground = Color(0xff101718)

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--check-install"))) {
        val usable = runCatching {
            MediaRuntime.initialise()
            listOf("rtspsrc", "appsink", "rtph264depay", "rtph265depay", "h264parse", "h265parse",
                "h264timestamper", "h265timestamper", "mp4mux", "videoconvertscale").all {
                org.freedesktop.gstreamer.ElementFactory.find(it) != null
            }
        }.getOrDefault(false)
        kotlin.system.exitProcess(if (usable) 0 else 1)
    }
    val mediaError = runCatching { MediaRuntime.initialise() }.exceptionOrNull()
    val root = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "RTSP")
    val opened = runCatching {
        Files.createDirectories(root)
        Library(root)
    }
    application(exitProcessOnExit = false) {
        val windowState = rememberWindowState(width = 1180.dp, height = 760.dp)
        Window(onCloseRequest = ::exitApplication, title = "RTSP", state = windowState) {
            val library = opened.getOrNull()
            if (library == null || mediaError != null) {
                MaterialTheme {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("RTSP could not start", style = MaterialTheme.typography.headlineSmall)
                        Text(if (mediaError != null) "The GStreamer playback runtime could not be loaded."
                        else "The local camera library could not be opened.")
                        Button(onClick = ::exitApplication) { Text("Close") }
                    }
                }
            } else {
                DesktopApp(library, windowState, window)
            }
        }
    }
    runBlocking {
        withTimeoutOrNull(20_000) { MediaRuntime.saveScope.coroutineContext.job.children.toList().joinAll() }
    }
    opened.getOrNull()?.close()
    kotlin.system.exitProcess(0)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DesktopApp(library: Library, window: WindowState, owner: Frame) {
    val cameras by library.cameras.collectAsState()
    val preferences by library.preferences.collectAsState()
    var screen by remember { mutableStateOf(Screen.Cameras) }
    var cameraId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Camera?>(null) }
    var deleting by remember { mutableStateOf<Camera?>(null) }
    var activeClip by remember { mutableStateOf<Clip?>(null) }
    var wall by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var layout by remember { mutableIntStateOf(4) }
    var chosen by remember { mutableStateOf<Set<String>>(emptySet()) }
    var picker by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val camera = cameras.firstOrNull { it.id == cameraId }
    val immersive = fullscreen || wall
    var normalPlacement by remember { mutableStateOf(window.placement) }
    LaunchedEffect(immersive) {
        if (immersive) {
            normalPlacement = window.placement
            window.placement = WindowPlacement.Fullscreen
        } else if (window.placement == WindowPlacement.Fullscreen) {
            window.placement = normalPlacement
        }
    }
    if (wall && !window.isMinimized) KeepAwakeEffect()

    val leaveFullscreen = {
        fullscreen = false
        wall = false
    }
    fun openCamera(id: String) {
        wall = false
        cameraId = id
    }
    fun perform(work: () -> Unit) {
        runCatching(work).onFailure { notice = "The change could not be saved." }
    }

    val colors = if (preferences.dark) darkColorScheme(
        primary = accent, onPrimary = Color(0xff00382e), background = Color(0xff11191b),
        surface = Color(0xff182325), surfaceContainer = Color(0xff243235),
    ) else lightColorScheme(primary = Color(0xff006b58))

    MaterialTheme(colorScheme = colors) {
        Row(
            Modifier.fillMaxSize().background(colors.background).onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                    when {
                        immersive -> leaveFullscreen()
                        camera != null -> cameraId = null
                        activeClip != null -> activeClip = null
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                } else false
            },
        ) {
            if (!immersive) {
                Column(
                    Modifier.width(172.dp).fillMaxHeight().background(colors.surface).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("RTSP", Modifier.padding(12.dp), style = MaterialTheme.typography.headlineMedium, color = colors.primary)
                    Screen.entries.forEach { item ->
                        if (item == screen) FilledTonalButton(
                            onClick = { cameraId = null; activeClip = null }, modifier = Modifier.fillMaxWidth(),
                        ) { Text(item.name) }
                        else TextButton(
                            onClick = { screen = item; cameraId = null; activeClip = null },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(item.name) }
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(if (immersive) 4.dp else 20.dp)) {
                if (notice != null) {
                    Snackbar(action = { TextButton(onClick = { notice = null }) { Text("Dismiss") } }) { Text(notice.orEmpty()) }
                }
                when {
                    camera != null -> key(camera.id) {
                        LiveScreen(
                            camera, library, preferences, fullscreen,
                            onBack = { cameraId = null },
                            onFullscreen = { fullscreen = !fullscreen },
                            onEdit = { editing = camera },
                            onSelectRemote = { remote -> perform { library.save(camera.copy(useRemote = remote)) } },
                            onNotice = { notice = it },
                        )
                    }
                    activeClip != null -> RecordingPlayback(activeClip!!, onBack = { activeClip = null })
                    screen == Screen.Cameras -> CameraList(
                        cameras, library.snapshots, onOpen = ::openCamera,
                        onAdd = { editing = Camera(UUID.randomUUID().toString(), "", "") },
                        onEdit = { editing = it },
                        onFavourite = { perform { library.save(it.copy(favourite = !it.favourite)) } },
                        onDelete = { deleting = it },
                        onMove = { id, offset -> perform { library.moveCamera(id, offset) } },
                    )
                    screen == Screen.Multiview -> {
                        val selected = cameras.filter { chosen.isEmpty() || it.id in chosen }.ifEmpty { cameras }
                        val pages = selected.chunked(layout)
                        val current = page.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                        if (!wall) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Multiview", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                                listOf(1 to "1", 4 to "2×2", 6 to "2×3", 9 to "3×3").forEach { (size, label) ->
                                    FilterChip(layout == size, onClick = {
                                        page = current * layout / size
                                        layout = size
                                    }, label = { Text(label) })
                                }
                                OutlinedButton(onClick = { picker = true }, enabled = cameras.isNotEmpty()) { Text("Choose cameras") }
                                Button(onClick = { wall = true }, enabled = selected.isNotEmpty()) { Text("Wall display") }
                            }
                            if (pages.size > 1) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(enabled = current > 0, onClick = { page = current - 1 }) { Text("Previous") }
                                    Text("${current + 1} / ${pages.size}")
                                    TextButton(enabled = current + 1 < pages.size, onClick = { page = current + 1 }) { Text("Next") }
                                }
                            }
                        }
                        Box(Modifier.fillMaxSize()) {
                            CameraGrid(pages.getOrElse(current) { emptyList() }, layout, wall, ::openCamera)
                            if (wall) {
                                FilledTonalButton(
                                    onClick = leaveFullscreen,
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                                ) { Text("Exit wall display") }
                            }
                        }
                    }
                    screen == Screen.Recordings -> RecordingsScreen(
                        library, onPlay = { activeClip = it },
                        onDelete = { clip ->
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { library.deleteClip(clip) } }
                                    .onFailure { notice = "The recording could not be deleted." }
                            }
                        },
                    )
                    else -> SettingsScreen(library, owner, onNotice = { notice = it })
                }
            }
        }

        editing?.let { existing ->
            CameraEditor(existing, onClose = { editing = null }, onSave = {
                perform { library.save(it); editing = null }
            })
        }
        deleting?.let { existing ->
            AlertDialog(
                onDismissRequest = { deleting = null }, title = { Text("Delete ${existing.name}?") },
                confirmButton = { Button(onClick = { perform { library.deleteCamera(existing.id); deleting = null } }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            )
        }
        if (picker) {
            var picked by remember { mutableStateOf(if (chosen.isEmpty()) cameras.map { it.id }.toSet() else chosen) }
            AlertDialog(
                onDismissRequest = { picker = false }, title = { Text("Choose cameras") },
                text = {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        cameras.forEach { item ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(item.id in picked, onCheckedChange = { include ->
                                    picked = if (include) picked + item.id else picked - item.id
                                })
                                Text(item.name)
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(enabled = picked.isNotEmpty(), onClick = { chosen = picked; page = 0; picker = false }) { Text("Done") }
                },
                dismissButton = { TextButton(onClick = { picker = false }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun CameraList(
    cameras: List<Camera>, snapshots: Path,
    onOpen: (String) -> Unit, onAdd: () -> Unit, onEdit: (Camera) -> Unit, onFavourite: (Camera) -> Unit,
    onDelete: (Camera) -> Unit, onMove: (String, Int) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var favourites by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Cameras", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        Button(onClick = onAdd) { Text("Add camera") }
    }
    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.weight(1f), label = { Text("Search cameras") }, singleLine = true)
        FilterChip(favourites, { favourites = !favourites }, { Text("Favourites") })
    }
    if (cameras.isEmpty()) Text("Add an RTSP camera to start watching.")
    LazyVerticalGrid(
        columns = GridCells.Adaptive(240.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(cameras.filter { (!favourites || it.favourite) && it.name.contains(query, ignoreCase = true) }, key = { it.id }) { item ->
            val snapshot = snapshots.resolve("${item.id}.png")
            Card(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(previewBackground).clickable { onOpen(item.id) }) {
                    var bitmap by remember(item.id) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
                    LaunchedEffect(snapshot) {
                        bitmap = withContext(Dispatchers.IO) {
                            runCatching {
                                if (Files.isRegularFile(snapshot)) Image.makeFromEncoded(Files.readAllBytes(snapshot)).toComposeImageBitmap()
                                else null
                            }.getOrNull()
                        }
                    }
                    bitmap?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize()) }
                    Text(item.name, Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .72f)).padding(8.dp), color = Color.White)
                }
                Column(Modifier.padding(8.dp)) {
                    Row {
                        TextButton(onClick = { onOpen(item.id) }) { Text("Watch") }
                        TextButton(onClick = { onFavourite(item) }) { Text(if (item.favourite) "Unfavourite" else "Favourite") }
                        TextButton(onClick = { onEdit(item) }) { Text("Edit") }
                    }
                    Row {
                        TextButton(onClick = { onMove(item.id, -1) }) { Text("Move up") }
                        TextButton(onClick = { onMove(item.id, 1) }) { Text("Move down") }
                        TextButton(onClick = { onDelete(item) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraGrid(cameras: List<Camera>, layout: Int, wall: Boolean, onOpen: (String) -> Unit) {
    val columns = when (layout) { 1 -> 1; 4 -> 2; else -> 3 }
    if (cameras.isEmpty()) { Text("Add cameras to view them together."); return }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(layout / columns) { row ->
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(columns) { column ->
                    val camera = cameras.getOrNull(row * columns + column)
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
                        if (camera != null) key(camera.id) {
                            val mute = remember { MutableStateFlow(true) }
                            val session = rememberSession(camera, StreamQuality.Sub, mute, replay = false, tiled = true)
                            StreamPicture(session, Modifier.fillMaxSize().then(
                                if (wall) Modifier else Modifier.clickable { onOpen(camera.id) },
                            ))
                            Text(
                                camera.name, Modifier.align(Alignment.TopStart).background(Color.Black.copy(alpha = .7f)).padding(7.dp),
                                color = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.LiveScreen(
    camera: Camera, library: Library, preferences: Preferences, fullscreen: Boolean,
    onBack: () -> Unit, onFullscreen: () -> Unit, onEdit: () -> Unit,
    onSelectRemote: (Boolean) -> Unit, onNotice: (String) -> Unit,
) {
    var quality by remember { mutableStateOf(StreamQuality.Main) }
    var muted by remember { mutableStateOf(camera.startMuted) }
    var retry by remember { mutableIntStateOf(0) }
    val mute = remember { MutableStateFlow(muted) }
    SideEffect { mute.value = muted }
    val session = key(retry) { rememberSession(camera, quality, mute, preferences.recordingEnabled, tiled = false) }
    val details by session.details.collectAsState()
    val status by session.status.collectAsState()
    val ready by session.canReplay.collectAsState()
    val viewScope = rememberCoroutineScope()
    var recording by remember(session) { mutableStateOf<Job?>(null) }
    var savingReplay by remember(session) { mutableStateOf(false) }

    LaunchedEffect(session) {
        var last: VideoFrame? = null
        while (true) {
            kotlinx.coroutines.delay(if (last == null) 2_000 else 60_000)
            session.frames.value?.let { frame ->
                if (frame !== last) {
                    runCatching { storeSnapshot(library.snapshots.resolve("${camera.id}.png"), frame) }
                    last = frame
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!fullscreen) TextButton(onClick = onBack) { Text("Back") }
        Text(camera.name, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        if (!fullscreen) TextButton(onClick = onEdit) { Text("Edit") }
        OutlinedButton(onClick = onFullscreen) { Text(if (fullscreen) "Exit fullscreen" else "Fullscreen") }
    }
    StreamPicture(session, Modifier.fillMaxWidth().weight(1f).padding(vertical = 10.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            camera.remoteUrl?.let {
                FilterChip(!camera.isRemote, { onSelectRemote(false) }, { Text("Home") })
                FilterChip(camera.isRemote, { onSelectRemote(true) }, { Text("Remote") })
            }
            if (camera.toStreamConfig().hasSub) {
                FilterChip(quality == StreamQuality.Main, { quality = StreamQuality.Main }, { Text("Main") })
                FilterChip(quality == StreamQuality.Sub, { quality = StreamQuality.Sub }, { Text("Sub") })
            }
            TextButton(onClick = { muted = !muted }) { Text(if (muted) "Unmute" else "Mute") }
            TextButton(onClick = { retry++ }) { Text("Retry") }
            TextButton(enabled = status == "Live", onClick = {
                session.frames.value?.let { frame ->
                    viewScope.launch {
                        val file = preferences.folder.resolve("${safeName(camera.name)}_${fileDate.format(Instant.now())}.png")
                        runCatching { storeSnapshot(file, frame) }
                            .onSuccess { onNotice("Snapshot saved to ${file.fileName}") }
                            .onFailure { onNotice("Could not save snapshot.") }
                    }
                }
            }) { Text("Snapshot") }
        }
        if (preferences.recordingEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = status == "Live" || recording != null,
                    onClick = {
                        if (recording != null) {
                            session.endRecording()
                            recording = null
                        } else session.beginRecording()?.let { samples ->
                            recording = launchSave(viewScope, library, onNotice) {
                                saveRecording(preferences.folder, camera.name, samples)
                            }.also { job ->
                                job.invokeOnCompletion {
                                    session.endRecording(samples)
                                    viewScope.launch { if (recording === job) recording = null }
                                }
                            }
                        }
                    },
                ) { Text(if (recording == null) "Record" else "Stop recording") }
                Button(enabled = ready && !savingReplay, onClick = {
                    val samples = session.bufferedVideo()
                    savingReplay = true
                    launchSave(viewScope, library, onNotice) { saveReplay(preferences.folder, camera.name, samples) }
                        .invokeOnCompletion { viewScope.launch { savingReplay = false } }
                }) { Text("Save last 30 seconds") }
            }
        }
        details?.let {
            Text("${it.width}×${it.height} · ${it.codec} · ${it.transport} · ${it.decoder}",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun launchSave(
    screen: kotlinx.coroutines.CoroutineScope, library: Library, notice: (String) -> Unit, save: suspend () -> Clip?,
): Job = MediaRuntime.saveScope.launch {
    val result = runCatching {
        save()?.also { clip ->
            try {
                library.addClip(clip)
            } catch (failure: Exception) {
                runCatching { Files.deleteIfExists(clip.path) }
                throw failure
            }
        }
    }
    screen.launch {
        notice(if (result.isFailure) "Could not save video." else if (result.getOrNull() == null) "No video to save." else "Video saved to Recordings.")
    }
}

@Composable
private fun rememberSession(
    camera: Camera, quality: StreamQuality, mute: MutableStateFlow<Boolean>, replay: Boolean, tiled: Boolean,
): RtspSession {
    val config = camera.toStreamConfig()
    val session = remember(config, camera.transport, camera.autoReconnect, quality, replay, tiled) {
        RtspSession(camera, quality, mute, replay, tiled)
    }
    DisposableEffect(session) { onDispose(session::close) }
    return session
}

@Composable
private fun StreamPicture(session: RtspSession, modifier: Modifier) {
    val frame by session.frames.collectAsState()
    val status by session.status.collectAsState()
    VideoPicture(frame, status, modifier)
}

@Composable
internal fun VideoPicture(frame: VideoFrame?, status: String, modifier: Modifier) {
    val bitmap = remember(frame) {
        frame?.let {
            Image.makeRaster(ImageInfo(it.width, it.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), it.bytes, it.stride)
                .toComposeImageBitmap()
        }
    }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (bitmap == null) Text(status, color = Color.White)
        else Canvas(Modifier.fillMaxSize()) {
            val scale = minOf(size.width / bitmap.width, size.height / bitmap.height)
            val w = (bitmap.width * scale).toInt()
            val h = (bitmap.height * scale).toInt()
            if (w > 0 && h > 0) drawImage(
                bitmap, dstSize = IntSize(w, h),
                dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
            )
        }
    }
}

private suspend fun storeSnapshot(file: Path, frame: VideoFrame) = withContext(Dispatchers.IO) {
    Files.createDirectories(file.parent)
    val image = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_RGB)
    val pixels = ByteBuffer.wrap(frame.bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
    val row = IntArray(frame.width)
    for (y in 0 until frame.height) {
        pixels.position(y * frame.stride / 4)
        pixels.get(row)
        image.setRGB(0, y, frame.width, 1, row, 0, frame.width)
    }
    check(ImageIO.write(image, "png", file.toFile()))
}

@Composable
private fun KeepAwakeEffect() {
    DisposableEffect(Unit) {
        val power = if (Platform.isWindows()) Native.load("kernel32", WindowsPower::class.java) else null
        power?.SetThreadExecutionState(0x80000002.toInt())
        onDispose { power?.SetThreadExecutionState(0x80000000.toInt()) }
    }
}

private interface WindowsPower : StdCallLibrary {
    fun SetThreadExecutionState(flags: Int): Int
}
