package uk.co.aaronburt.rtsp.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.net.URI
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneId
import javax.swing.JFileChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.Transport
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.sharing.CameraBackupFile

@Composable
internal fun CameraEditor(original: Camera, onClose: () -> Unit, onSave: (Camera) -> Unit) {
    var edited by remember { mutableStateOf(original) }
    var latency by remember { mutableStateOf(original.latencyMs.toString()) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun valid(value: String): Boolean = runCatching {
        val uri = URI(value.trim())
        uri.scheme == "rtsp" && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
    val valid = edited.name.isNotBlank() && valid(edited.url) &&
        listOfNotNull(edited.subUrl, edited.remoteUrl, edited.remoteSubUrl).all(::valid) &&
        (edited.remoteSubUrl == null || edited.remoteUrl != null) && latency.toIntOrNull() in 0..60_000

    fun camera() = edited.copy(
        name = edited.name.trim(), url = edited.url.trim(), subUrl = edited.subUrl?.trim(),
        remoteUrl = edited.remoteUrl?.trim(), remoteSubUrl = edited.remoteSubUrl?.trim(),
        useRemote = edited.useRemote && edited.remoteUrl != null, latencyMs = latency.toIntOrNull() ?: 200,
    )

    fun test(remote: Boolean) {
        testing = true
        result = "Testing ${if (remote) "Remote" else "Home"}…"
        scope.launch {
            val session = RtspSession(
                camera().copy(useRemote = remote, autoReconnect = false), StreamQuality.Main,
                MutableStateFlow(true), useReplay = false, tiled = true,
            )
            try {
                result = withTimeoutOrNull(23_000) {
                    session.status.first { it != "Connecting…" }
                }?.let { if (it == "Live") "Connection successful" else it } ?: "The camera did not respond."
            } finally {
                session.close()
                testing = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (original.url.isEmpty()) "Add camera" else "Edit camera") },
        text = {
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(edited.name, "Camera name") { edited = edited.copy(name = it) }
                Field(edited.url, "Home RTSP URL") { edited = edited.copy(url = it) }
                Field(edited.subUrl.orEmpty(), "Home substream URL") { edited = edited.copy(subUrl = it.ifBlank { null }) }
                Field(edited.remoteUrl.orEmpty(), "Remote RTSP URL") { edited = edited.copy(remoteUrl = it.ifBlank { null }) }
                Field(edited.remoteSubUrl.orEmpty(), "Remote substream URL") { edited = edited.copy(remoteSubUrl = it.ifBlank { null }) }
                Field(edited.username, "Username") { edited = edited.copy(username = it) }
                OutlinedTextField(
                    edited.password, { edited = edited.copy(password = it) }, Modifier.fillMaxWidth(),
                    label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Transport.entries.forEach { transport ->
                        FilterChip(edited.transport == transport, { edited = edited.copy(transport = transport) }, { Text(transport.name) })
                    }
                }
                Field(latency, "Latency (ms)") { latency = it }
                Toggle("Auto reconnect", edited.autoReconnect) { edited = edited.copy(autoReconnect = it) }
                Toggle("Start muted", edited.startMuted) { edited = edited.copy(startMuted = it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { test(false) }, enabled = valid && !testing) { Text("Test Home") }
                    if (edited.remoteUrl != null) {
                        TextButton(onClick = { test(true) }, enabled = valid && !testing) { Text("Test Remote") }
                    }
                }
                result?.let { Text(it) }
            }
        },
        confirmButton = { Button(onClick = { onSave(camera()) }, enabled = valid && !testing) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun Field(value: String, label: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Switch(checked, onCheckedChange = onChange)
        Text(label)
    }
}

private enum class DateFilter(val label: String, val days: Long?) {
    Any("All", null), Today("Today", 0), Week("Last 7 days", 6), Month("Last 30 days", 29)
}

@Composable
internal fun RecordingsScreen(library: Library, onPlay: (Clip) -> Unit, onDelete: (Clip) -> Unit) {
    val clips by library.clips.collectAsState()
    var filter by remember { mutableStateOf(DateFilter.Any) }
    var search by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Clip?>(null) }
    val from = filter.days?.let { LocalDate.now().minusDays(it).atStartOfDay(ZoneId.systemDefault()).toInstant() }
    val visible = clips.filter { it.camera.contains(search, ignoreCase = true) && (from == null || it.started >= from) }
    Text("Recordings", style = MaterialTheme.typography.headlineSmall)
    Field(search, "Search by camera") { search = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DateFilter.entries.forEach { item ->
            FilterChip(item == filter, { filter = item }, { Text(item.label) })
        }
    }
    if (visible.isEmpty()) Text("No recordings to show.", Modifier.padding(top = 12.dp))
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(visible, key = { it.path.toString() }) { clip ->
            Card {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(clip.camera, style = MaterialTheme.typography.titleMedium)
                        Text(clip.started.atZone(ZoneId.systemDefault()).toLocalDateTime().toString().replace('T', ' ').take(19))
                    }
                    TextButton(onClick = { onPlay(clip) }) { Text("Play") }
                    TextButton(onClick = { runCatching { Desktop.getDesktop().open(clip.path.parent.toFile()) } }) { Text("Open folder") }
                    TextButton(onClick = { deleting = clip }) { Text("Delete") }
                }
            }
        }
    }
    deleting?.let { clip ->
        AlertDialog(
            onDismissRequest = { deleting = null }, title = { Text("Delete this recording?") },
            confirmButton = { Button(onClick = { deleting = null; onDelete(clip) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun RecordingPlayback(clip: Clip, onBack: () -> Unit) {
    val player = remember(clip) { ClipPlayer(clip.path) }
    DisposableEffect(player) { onDispose(player::close) }
    val frame by player.frame.collectAsState()
    val status by player.status.collectAsState()
    var playing by remember(player) { mutableStateOf(true) }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text(clip.camera, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = { playing = !playing; player.setPlaying(playing) }) { Text(if (playing) "Pause" else "Play") }
        }
        VideoPicture(frame, status, Modifier.fillMaxWidth().weight(1f))
    }
}

private data class BackupRequest(val path: Path, val exporting: Boolean)

@Composable
internal fun SettingsScreen(library: Library, owner: Frame, onNotice: (String) -> Unit) {
    val preferences by library.preferences.collectAsState()
    val cameras by library.cameras.collectAsState()
    val scope = rememberCoroutineScope()
    var backup by remember { mutableStateOf<BackupRequest?>(null) }
    var incoming by remember { mutableStateOf<List<Camera>?>(null) }
    fun update(value: Preferences) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { library.updatePreferences(value) } }
                .onFailure { onNotice("Settings could not be saved.") }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Toggle("Dark theme", preferences.dark) { update(preferences.copy(dark = it)) }
        Toggle("Enable recording and replay", preferences.recordingEnabled) { update(preferences.copy(recordingEnabled = it)) }
        Text("Recording folder", style = MaterialTheme.typography.titleMedium)
        Text(preferences.folder.toString())
        OutlinedButton(onClick = {
            val chooser = JFileChooser(preferences.folder.toFile()).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
            if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) update(preferences.copy(folder = chooser.selectedFile.toPath()))
        }) { Text("Choose folder") }
        Text("Retention", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Keep all", 7 to "7 days", 30 to "30 days", 90 to "90 days").forEach { (days, name) ->
                FilterChip(days == preferences.retentionDays, { update(preferences.copy(retentionDays = days)) }, { Text(name) })
            }
        }
        Text("Encrypted camera backup", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                selectBackup(owner, false)?.let { backup = BackupRequest(it, false) }
            }) { Text("Import backup") }
            OutlinedButton(enabled = cameras.isNotEmpty(), onClick = {
                selectBackup(owner, true)?.let { backup = BackupRequest(it, true) }
            }) { Text("Export backup") }
        }
    }

    backup?.let { request ->
        var password by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) backup = null },
            title = { Text(if (request.exporting) "Encrypt camera backup" else "Unlock camera backup") },
            text = {
                OutlinedTextField(
                    password, { if (it.length <= 1024) password = it }, label = { Text("Backup password") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy,
                )
            },
            confirmButton = {
                Button(enabled = !busy && password.isNotEmpty(), onClick = {
                    busy = true
                    val secret = password.toCharArray()
                    password = ""
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                if (request.exporting) {
                                    writeBackup(request.path, cameras, secret)
                                    null
                                } else readBackup(request.path, secret)
                            }?.let { incoming = it }
                            if (request.exporting) onNotice("Camera backup saved.")
                            backup = null
                        } catch (_: Exception) {
                            onNotice("The backup could not be processed. Check the file and password.")
                        } finally {
                            secret.fill('\u0000')
                            busy = false
                        }
                    }
                }) { Text(if (request.exporting) "Export" else "Open") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { backup = null }) { Text("Cancel") } },
        )
    }

    incoming?.let { entries ->
        AlertDialog(
            onDismissRequest = { incoming = null }, title = { Text("Import ${entries.size} cameras?") },
            text = {
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    entries.forEach { Text(it.name) }
                }
            },
            confirmButton = {
                Button(onClick = {
                    incoming = null
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { library.importCameras(entries) } }
                            .onSuccess { onNotice("Imported ${entries.size} cameras.") }
                            .onFailure { onNotice("Could not import cameras.") }
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { incoming = null }) { Text("Cancel") } },
        )
    }
}

private fun selectBackup(owner: Frame, exporting: Boolean): Path? =
    FileDialog(owner, if (exporting) "Export camera backup" else "Import camera backup", if (exporting) FileDialog.SAVE else FileDialog.LOAD)
        .let { dialog ->
            try {
                if (exporting) dialog.file = CameraBackupFile.fileName(System.currentTimeMillis())
                dialog.isVisible = true
                val file = dialog.file ?: return null
                Path.of(dialog.directory, if (exporting && !file.endsWith(".rtspbackup", true)) "$file.rtspbackup" else file)
            } finally {
                dialog.dispose()
            }
        }
