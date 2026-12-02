package uk.co.aaronburt.rtsp.snapshot

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.player.FrameSize

/** Longest side of a stored preview, in pixels. */
const val PREVIEW_MAX_DIMENSION = 640

private const val PREVIEW_JPEG_QUALITY = 70

/** The pixel size to capture a frame at: the source size, shrunk to fit `maxDimension`. */
fun captureSize(
    sourceSize: FrameSize?,
    fallbackWidth: Int,
    fallbackHeight: Int,
    maxDimension: Int,
): Pair<Int, Int> {
    val sourceWidth = sourceSize?.takeIf { it.width > 0 && it.height > 0 }
        ?.let { it.width * it.pixelRatio.toDouble() }?.takeIf { it.isFinite() && it > 0 }
        ?: fallbackWidth.toDouble()
    val sourceHeight = sourceSize?.height?.takeIf { it > 0 }?.toDouble() ?: fallbackHeight.toDouble()
    val limit = maxDimension.coerceIn(1, 1920)
    val scale = minOf(1.0, limit / sourceWidth, limit / sourceHeight)
    return (sourceWidth * scale).roundToInt().coerceAtLeast(1) to
        (sourceHeight * scale).roundToInt().coerceAtLeast(1)
}

/** Encodes a frame the way every stored preview is encoded. Returns null if the encoder refuses. */
suspend fun Bitmap.encodePreviewJpeg(): ByteArray? = withContext(Dispatchers.Default) {
    ByteArrayOutputStream().use { output ->
        if (compress(Bitmap.CompressFormat.JPEG, PREVIEW_JPEG_QUALITY, output)) output.toByteArray() else null
    }
}
