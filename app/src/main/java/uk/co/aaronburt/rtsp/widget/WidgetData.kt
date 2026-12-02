package uk.co.aaronburt.rtsp.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraRepository

private const val LOAD_TIMEOUT_MS = 3_000L
private const val MAPPING_GRACE_MS = 250L

/**
 * The saved cameras load asynchronously, so a freshly started process may still report none. Wait
 * briefly for them, so a widget is not drawn as empty just because the process has only just begun.
 */
suspend fun awaitLoadedCameras(repository: CameraRepository): List<Camera> {
    if (!repository.loaded.value) withTimeoutOrNull(LOAD_TIMEOUT_MS) { repository.loaded.first { it } }
    if (repository.cameras.value.isEmpty()) {
        withTimeoutOrNull(MAPPING_GRACE_MS) { repository.cameras.first { it.isNotEmpty() } }
    }
    return repository.cameras.value
}

/** Decodes a stored snapshot no larger than [limit] pixels on its longest side. */
fun decodeForWidget(file: File, limit: Int = WIDGET_BITMAP_LIMIT): Bitmap? {
    val path = file.path
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, limit) }
    val decoded = BitmapFactory.decodeFile(path, options) ?: return null
    val longest = maxOf(decoded.width, decoded.height)
    if (longest <= limit) return decoded
    val scale = limit.toFloat() / longest
    val scaled = Bitmap.createScaledBitmap(
        decoded,
        (decoded.width * scale).toInt().coerceAtLeast(1),
        (decoded.height * scale).toInt().coerceAtLeast(1),
        true,
    )
    if (scaled !== decoded) decoded.recycle()
    return scaled
}
