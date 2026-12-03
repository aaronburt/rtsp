package uk.co.aaronburt.rtsp.recording

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections

private const val MP4_MIME = "video/mp4"

/** Thrown when the folder the person picked can no longer be written to. */
class FolderAccessLostException : IOException("Can't write to the recording folder. Choose it again in Settings.")

/**
 * Recordings in a folder the person picked through the Storage Access Framework. Only files named the way
 * this app names recordings are listed or deleted, so other videos in a shared folder are left alone.
 */
class DocumentTreeRecordingStore(
    private val resolver: ContentResolver,
    val tree: Uri,
) : FolderRecordingStore {
    private val treeDocumentId: String = DocumentsContract.getTreeDocumentId(tree)
    private val folder: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, treeDocumentId)

    // Files still being written already have their final name, so they are hidden until committed.
    private val writing = Collections.synchronizedSet(mutableSetOf<String>())

    /** Whether the app still holds write access to the folder and the folder still exists. */
    override fun isAccessible(): Boolean {
        val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        if (!granted) return false
        return try {
            resolver.query(folder, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /** The folder's display name, or null if it can't be read. */
    override fun displayName(): String? = try {
        resolver.query(folder, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    override fun list(): List<Recording> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocumentId)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_SIZE,
            Document.COLUMN_MIME_TYPE,
        )
        val cursor = try {
            resolver.query(children, columns, null, null, null)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val found = mutableListOf<Recording>()
        try {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                if (cursor.getString(4) == Document.MIME_TYPE_DIR || !isRecordingName(name) || id in writing) continue
                found += Recording(
                    id = id,
                    title = recordingTitle(name),
                    modifiedMs = if (cursor.isNull(2)) 0L else cursor.getLong(2),
                    sizeBytes = if (cursor.isNull(3)) 0L else cursor.getLong(3),
                )
            }
        } finally {
            cursor.close()
        }
        return found.sortedByDescending { it.modifiedMs }
    }

    override fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    override fun delete(id: String): Boolean = try {
        DocumentsContract.deleteDocument(resolver, uri(id))
    } catch (_: Exception) {
        false
    }

    override fun create(title: String, startedAtMs: Long): PendingRecording {
        if (!isAccessible()) throw FolderAccessLostException()
        // Providers add their own " (1)" suffix if the name is taken.
        val name = recordingBaseName(title, startedAtMs) + RECORDING_EXTENSION
        val created = try {
            DocumentsContract.createDocument(resolver, folder, MP4_MIME, name)
        } catch (e: Exception) {
            throw if (e is SecurityException || e is FileNotFoundException) FolderAccessLostException() else IOException(e)
        } ?: throw IOException("Could not create a file in the recording folder")
        val id = DocumentsContract.getDocumentId(created)
        writing += id
        return PendingDocument(id, created)
    }

    override fun commit(pending: PendingRecording) {
        writing -= (pending as PendingDocument).id
    }

    override fun discard(pending: PendingRecording) {
        val document = pending as PendingDocument
        try {
            DocumentsContract.deleteDocument(resolver, document.uri)
        } catch (_: Exception) {
            // The folder may be gone already, which is why the recording is being discarded.
        }
        writing -= document.id
    }

    private inner class PendingDocument(val id: String, val uri: Uri) : PendingRecording {
        override fun open(): FileOutputStream {
            // "rw" gives a seekable descriptor on local storage; some providers only offer "w".
            val descriptor = try {
                resolver.openFileDescriptor(uri, "rw")
            } catch (_: Exception) {
                null
            } ?: try {
                resolver.openFileDescriptor(uri, "w")
            } catch (_: SecurityException) {
                throw FolderAccessLostException()
            } ?: throw IOException("Could not open the recording file")
            return ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
        }
    }

    companion object {
        const val PERMISSION_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
