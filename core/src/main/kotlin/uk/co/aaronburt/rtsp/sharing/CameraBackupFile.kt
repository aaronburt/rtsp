package uk.co.aaronburt.rtsp.sharing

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
    const val MAX_FILE_BYTES = 320_000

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
}
