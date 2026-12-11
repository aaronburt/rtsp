package uk.co.aaronburt.rtsp.sharing

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The same encrypted backup as the QR images, saved as one text file instead. Each line after the header is
 * one QR page's text, so the encryption, the format and the checks on restore are shared with
 * [EncryptedCameraBackup]. Nothing in the file is readable without the PIN or password.
 */
object CameraBackupFile {
    const val MIME_TYPE = "application/octet-stream"
    private const val HEADER = "# RTSP camera backup. Encrypted: restore it in the app under Settings, Encrypted camera backup."

    /** Large enough for the biggest backup [EncryptedCameraBackup] makes, with room for line endings. */
    internal const val MAX_FILE_BYTES = 320_000

    fun fileName(nowMs: Long): String =
        "rtsp-cameras-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMs)) + ".rtspbackup"

    fun encode(pages: List<String>): String {
        require(pages.isNotEmpty())
        return buildString {
            append(HEADER).append('\n')
            pages.forEach { append(it).append('\n') }
        }
    }

    /** The QR page texts in the file. [EncryptedCameraBackup.decode] checks them in full. */
    fun parse(text: String): List<String> {
        require(text.length <= MAX_FILE_BYTES)
        val pages = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        require(pages.isNotEmpty()) { "No backup in this file" }
        return pages
    }

    @Throws(IOException::class)
    fun write(context: Context, uri: Uri, pages: List<String>) {
        val bytes = encode(pages).toByteArray(Charsets.US_ASCII)
        // "wt" truncates, so overwriting an older, longer backup doesn't leave its tail behind.
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the file")
        output.use { it.write(bytes) }
    }

    @Throws(IOException::class)
    fun read(context: Context, uri: Uri): List<String> {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the file")
        val bytes = input.use { stream ->
            val buffer = ByteArray(MAX_FILE_BYTES + 1)
            var total = 0
            while (total < buffer.size) {
                val read = stream.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            require(total <= MAX_FILE_BYTES) { "File is too large to be a camera backup" }
            buffer.copyOf(total)
        }
        return parse(bytes.toString(Charsets.US_ASCII))
    }
}
