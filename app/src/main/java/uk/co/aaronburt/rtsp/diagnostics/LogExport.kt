package uk.co.aaronburt.rtsp.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import uk.co.aaronburt.rtsp.BuildConfig

/** Turns the log into a text file the person can send, and starts the share sheet for it. */
object LogExport {
    /** What the log header says about this install, so a shared log is useful without further questions. */
    fun header(): String = buildString {
        appendLine("RTSP app log")
        appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Camera passwords, tokens and credentials in URLs are removed, but local IP addresses and camera names are not.")
        appendLine()
    }

    fun file(context: Context, log: LogBuffer = AppLog.buffer): File {
        val directory = File(context.filesDir, SHARE_DIRECTORY).apply { mkdirs() }
        directory.listFiles()?.forEach { it.delete() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return File(directory, "rtsp-log-$stamp.txt").apply { writeText(header() + log.text() + "\n") }
    }

    fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.recordings", file)

    fun shareIntent(context: Context, title: String): Intent {
        val uri = uri(context, file(context))
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "RTSP app log")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            title,
        )
    }

    private const val SHARE_DIRECTORY = "shared-logs"
}
