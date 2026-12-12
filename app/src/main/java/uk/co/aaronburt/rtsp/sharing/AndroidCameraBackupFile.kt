package uk.co.aaronburt.rtsp.sharing

import android.content.Context
import android.net.Uri
import java.io.IOException
internal object AndroidCameraBackupFile {
    @Throws(IOException::class)
    fun write(context: Context, uri: Uri, pages: List<String>) {
        val bytes = CameraBackupFile.encode(pages).toByteArray(Charsets.US_ASCII)
        // "wt" truncates, so overwriting an older, longer backup doesn't leave its tail behind.
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the file")
        output.use { it.write(bytes) }
    }

    @Throws(IOException::class)
    fun read(context: Context, uri: Uri): List<String> {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the file")
        val bytes = input.use { stream ->
            val buffer = ByteArray(CameraBackupFile.MAX_FILE_BYTES + 1)
            var total = 0
            while (total < buffer.size) {
                val read = stream.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            require(total <= CameraBackupFile.MAX_FILE_BYTES) { "File is too large to be a camera backup" }
            buffer.copyOf(total)
        }
        return CameraBackupFile.parse(bytes.toString(Charsets.US_ASCII))
    }
}
