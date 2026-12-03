package uk.co.aaronburt.rtsp.recording

import android.net.Uri
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Recording(
    val id: String,
    val title: String,
    val modifiedMs: Long,
    val sizeBytes: Long,
)

/** A recording that is still being written. It only shows up in [RecordingStore.list] once committed. */
interface PendingRecording {
    /** Opens the file for writing. MP4 needs to seek back to fill in its header, so this must be seekable. */
    @Throws(IOException::class)
    fun open(): FileOutputStream
}

interface RecordingStore {
    fun list(): List<Recording>

    /** A content URI another app can be given read access to, or null if the recording is gone. */
    fun uri(id: String): Uri?

    fun delete(id: String): Boolean

    /** Creates a file to write into. Call [commit] once it is complete so it shows up in [list]. */
    @Throws(IOException::class)
    fun create(title: String, startedAtMs: Long): PendingRecording

    @Throws(IOException::class)
    fun commit(pending: PendingRecording)

    fun discard(pending: PendingRecording)
}

object NoRecordingStore : RecordingStore {
    override fun list(): List<Recording> = emptyList()

    override fun uri(id: String): Uri? = null

    override fun delete(id: String): Boolean = false

    override fun create(title: String, startedAtMs: Long): PendingRecording =
        throw UnsupportedOperationException("Recording is not available")

    override fun commit(pending: PendingRecording) = Unit

    override fun discard(pending: PendingRecording) = Unit
}

internal const val RECORDING_EXTENSION = ".mp4"
private val unsafeChars = Regex("[^A-Za-z0-9 _-]+")
private val namePattern = Regex("^(.*)_\\d{8}_\\d{6}(?:-\\d+)?$")

/** "Front door" started at 14:03:07 on 2 Dec 2026 becomes "Front door_20261202_140307". */
internal fun recordingBaseName(title: String, startedAtMs: Long): String {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startedAtMs))
    val safe = title.replace(unsafeChars, "_").trim('_', ' ').ifEmpty { "camera" }
    return "${safe}_$stamp"
}

/** True for file names this app gives its recordings, so a shared folder's other videos are left alone. */
internal fun isRecordingName(name: String): Boolean =
    name.endsWith(RECORDING_EXTENSION) && namePattern.matches(name.removeSuffix(RECORDING_EXTENSION))

internal fun recordingTitle(name: String): String {
    val base = name.removeSuffix(RECORDING_EXTENSION)
    return (namePattern.matchEntire(base)?.groupValues?.get(1) ?: base).replace('_', ' ')
}
