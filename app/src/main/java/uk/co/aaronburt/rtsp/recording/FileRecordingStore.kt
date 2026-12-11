package uk.co.aaronburt.rtsp.recording

import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val PARTIAL_SUFFIX = ".part"

/** Recordings kept in the app's own storage, the default when no folder has been chosen. */
class FileRecordingStore(
    private val directory: File,
    private val toUri: (File) -> Uri = Uri::fromFile,
) : RecordingStore {

    override fun list(): List<Recording> {
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(RECORDING_EXTENSION) }
            ?: return emptyList()
        return files
            .map { file ->
                Recording(
                    id = file.name,
                    title = recordingTitle(file.name),
                    modifiedMs = file.lastModified(),
                    sizeBytes = file.length(),
                )
            }
            .sortedByDescending { it.modifiedMs }
    }

    fun file(id: String): File? {
        if (id != File(id).name || !id.endsWith(RECORDING_EXTENSION)) return null
        return File(directory, id).takeIf { it.isFile }
    }

    override fun uri(id: String): Uri? = file(id)?.let(toUri)

    override fun delete(id: String): Boolean = file(id)?.delete() ?: false

    override fun create(title: String, startedAtMs: Long): PendingRecording {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("Could not create the recordings folder")
        val base = recordingBaseName(title, startedAtMs)
        var suffix = 0
        while (true) {
            val name = if (suffix == 0) base else "$base-$suffix"
            val target = File(directory, "$name$RECORDING_EXTENSION")
            val candidate = File(directory, "${target.name}$PARTIAL_SUFFIX")
            // Reserve the name before a live recording or replay can choose the same file.
            if (!target.exists() && candidate.createNewFile()) {
                if (!target.exists()) return PartialFile(candidate)
                candidate.delete()
            }
            suffix++
        }
    }

    override fun commit(pending: PendingRecording) {
        val partial = (pending as PartialFile).file
        val target = File(partial.parentFile, partial.name.removeSuffix(PARTIAL_SUFFIX))
        if (!partial.renameTo(target)) {
            partial.delete()
            throw IOException("Could not save recording")
        }
    }

    override fun discard(pending: PendingRecording) {
        (pending as PartialFile).file.delete()
    }

    private class PartialFile(val file: File) : PendingRecording {
        override fun open(): FileOutputStream = FileOutputStream(file)
    }
}
