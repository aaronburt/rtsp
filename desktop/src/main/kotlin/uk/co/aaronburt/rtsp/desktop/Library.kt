package uk.co.aaronburt.rtsp.desktop

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.Transport
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.sharing.CameraBackupFile
import uk.co.aaronburt.rtsp.sharing.EncryptedCameraBackup

internal data class Preferences(
    val recordingEnabled: Boolean,
    val folder: Path,
    val retentionDays: Int,
    val dark: Boolean,
)

internal data class Clip(val path: Path, val camera: String, val started: Instant)

internal class Library(root: Path) : Closeable {
    private val windows = Platform.isWindows()
    private val connection = DriverManager.getConnection(
        if (windows) "jdbc:sqlite:${root.resolve("library.db")}" else "jdbc:sqlite::memory:",
    )
    private val cameraState = MutableStateFlow<List<Camera>>(emptyList())
    private val clipsState = MutableStateFlow<List<Clip>>(emptyList())
    private val defaultFolder = root.resolve("Recordings")
    private val preferencesState = MutableStateFlow(Preferences(false, defaultFolder, 0, true))
    val cameras = cameraState.asStateFlow()
    val clips = clipsState.asStateFlow()
    val preferences = preferencesState.asStateFlow()
    val snapshots = root.resolve("Snapshots")

    init {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE IF NOT EXISTS camera (id TEXT PRIMARY KEY, position INTEGER NOT NULL, payload BLOB NOT NULL)")
            statement.execute("CREATE TABLE IF NOT EXISTS clip (path TEXT PRIMARY KEY, camera TEXT NOT NULL, started INTEGER NOT NULL)")
            statement.execute("CREATE TABLE IF NOT EXISTS preference (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
            statement.executeQuery("SELECT id, payload FROM camera ORDER BY position").use { rows ->
                cameraState.value = buildList {
                    while (rows.next()) {
                        val data = rows.getBytes(2)
                        val clear = if (windows) Crypt32Util.cryptUnprotectData(data) else data
                        try {
                            add(decodeCamera(rows.getString(1), JSONObject(clear.toString(Charsets.UTF_8))))
                        } finally {
                            clear.fill(0)
                        }
                    }
                }
            }
            statement.executeQuery("SELECT name, value FROM preference").use { rows ->
                val values = buildMap { while (rows.next()) put(rows.getString(1), rows.getString(2)) }
                preferencesState.value = Preferences(
                    values["recording"].toBoolean(), values["folder"]?.let(Path::of) ?: defaultFolder,
                    values["retention"]?.toIntOrNull() ?: 0, values["dark"]?.toBoolean() ?: true,
                )
            }
        }
        refreshClips()
    }

    @Synchronized
    fun save(camera: Camera) {
        val current = cameras.value
        val updated = if (current.none { it.id == camera.id }) current + camera
        else current.map { if (it.id == camera.id) camera else it }
        replaceCameras(updated)
    }

    @Synchronized
    fun deleteCamera(id: String) = replaceCameras(cameras.value.filterNot { it.id == id })

    @Synchronized
    fun moveCamera(id: String, offset: Int) {
        val ordered = cameras.value.toMutableList()
        val from = ordered.indexOfFirst { it.id == id }
        if (from >= 0 && from + offset in ordered.indices) {
            ordered.add(from + offset, ordered.removeAt(from))
            replaceCameras(ordered)
        }
    }

    @Synchronized
    fun importCameras(imported: List<Camera>) =
        replaceCameras(cameras.value + imported.map { it.copy(id = UUID.randomUUID().toString()) })

    private fun replaceCameras(updated: List<Camera>) {
        connection.autoCommit = false
        try {
            connection.createStatement().use { it.executeUpdate("DELETE FROM camera") }
            connection.prepareStatement("INSERT INTO camera VALUES (?, ?, ?)").use { insert ->
                updated.forEachIndexed { position, camera ->
                    val clear = encodeCamera(camera).toString().toByteArray(Charsets.UTF_8)
                    try {
                        insert.setString(1, camera.id)
                        insert.setInt(2, position)
                        insert.setBytes(3, if (windows) Crypt32Util.cryptProtectData(clear) else clear.copyOf())
                        insert.addBatch()
                    } finally {
                        clear.fill(0)
                    }
                }
                insert.executeBatch()
            }
            connection.commit()
        } catch (failure: Exception) {
            connection.rollback()
            throw failure
        } finally {
            connection.autoCommit = true
        }
        cameraState.value = updated
    }

    @Synchronized
    fun updatePreferences(value: Preferences) {
        val settings = mapOf(
            "recording" to value.recordingEnabled.toString(), "folder" to value.folder.toString(),
            "retention" to value.retentionDays.toString(), "dark" to value.dark.toString(),
        )
        connection.prepareStatement("INSERT OR REPLACE INTO preference VALUES (?, ?)").use { insert ->
            settings.forEach { (key, setting) ->
                insert.setString(1, key)
                insert.setString(2, setting)
                insert.addBatch()
            }
            insert.executeBatch()
        }
        preferencesState.value = value
        prune()
    }

    @Synchronized
    fun addClip(clip: Clip) {
        connection.prepareStatement("INSERT INTO clip VALUES (?, ?, ?)").use {
            it.setString(1, clip.path.toString())
            it.setString(2, clip.camera)
            it.setLong(3, clip.started.toEpochMilli())
            it.executeUpdate()
        }
        refreshClips()
        prune()
    }

    @Synchronized
    fun deleteClip(clip: Clip) {
        Files.deleteIfExists(clip.path)
        connection.prepareStatement("DELETE FROM clip WHERE path = ?").use {
            it.setString(1, clip.path.toString())
            it.executeUpdate()
        }
        refreshClips()
    }

    private fun refreshClips() {
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT path, camera, started FROM clip ORDER BY started DESC").use { rows ->
                clipsState.value = buildList {
                    while (rows.next()) {
                        val file = Path.of(rows.getString(1))
                        if (Files.isRegularFile(file)) add(Clip(file, rows.getString(2), Instant.ofEpochMilli(rows.getLong(3))))
                    }
                }
            }
        }
    }

    private fun prune() {
        val days = preferences.value.retentionDays
        if (days == 0) return
        val threshold = Instant.now().minusSeconds(days * 86_400L)
        clips.value.filter { it.started < threshold }.forEach { runCatching { deleteClip(it) } }
    }

    @Synchronized
    override fun close() = connection.close()
}

private fun encodeCamera(camera: Camera) = JSONObject().apply {
    put("name", camera.name)
    put("url", camera.url)
    put("sub", camera.subUrl)
    put("remote", camera.remoteUrl)
    put("remoteSub", camera.remoteSubUrl)
    put("away", camera.useRemote)
    put("user", camera.username)
    put("password", camera.password)
    put("transport", camera.transport.name)
    put("latency", camera.latencyMs)
    put("reconnect", camera.autoReconnect)
    put("muted", camera.startMuted)
    put("favourite", camera.favourite)
    put("recorder", camera.recorderType.name)
    put("channel", camera.recorderChannel)
    put("port", camera.recorderPort)
}

private fun decodeCamera(id: String, data: JSONObject) = Camera(
    id = id, name = data.getString("name"), url = data.getString("url"),
    subUrl = data.optString("sub").ifBlank { null },
    remoteUrl = data.optString("remote").ifBlank { null },
    remoteSubUrl = data.optString("remoteSub").ifBlank { null },
    useRemote = data.optBoolean("away"),
    username = data.getString("user"), password = data.getString("password"),
    transport = Transport.valueOf(data.getString("transport")), latencyMs = data.getInt("latency"),
    autoReconnect = data.getBoolean("reconnect"), startMuted = data.getBoolean("muted"),
    favourite = data.getBoolean("favourite"), recorderType = RecorderType.fromName(data.optString("recorder")),
    recorderChannel = data.optInt("channel").takeIf { it > 0 },
    recorderPort = data.optInt("port").takeIf { it > 0 },
)

internal fun readBackup(file: Path, password: CharArray): List<Camera> = Files.newInputStream(file).use {
    val data = it.readNBytes(CameraBackupFile.MAX_FILE_BYTES + 1)
    require(data.size <= CameraBackupFile.MAX_FILE_BYTES) { "Backup is too large" }
    EncryptedCameraBackup.decode(CameraBackupFile.parse(data.toString(Charsets.US_ASCII)), password)
}

internal fun writeBackup(file: Path, cameras: List<Camera>, password: CharArray) {
    Files.writeString(file, CameraBackupFile.encode(EncryptedCameraBackup.encode(cameras, password)), Charsets.US_ASCII)
}

internal fun safeName(name: String): String =
    name.replace(Regex("[^a-zA-Z0-9 _-]+"), "_").trim(' ', '_').take(60).ifBlank { "Camera" }

internal val fileDate: DateTimeFormatter =
    DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss").withZone(ZoneId.systemDefault())
