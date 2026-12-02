package uk.co.aaronburt.rtsp.snapshot

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val JPEG_QUALITY = 70

fun interface SnapshotRecorder {
    fun record(cameraId: String, capture: SurfaceCapture)
}

object NoSnapshotRecorder : SnapshotRecorder {
    override fun record(cameraId: String, capture: SurfaceCapture) = Unit
}

class StoreSnapshotRecorder(
    private val store: SnapshotStore,
    private val scope: CoroutineScope,
) : SnapshotRecorder {
    override fun record(cameraId: String, capture: SurfaceCapture) {
        capture.request { bitmap ->
            if (bitmap == null) return@request
            scope.launch {
                try {
                    if (!isBlankBitmap(bitmap)) store.save(cameraId, encode(bitmap))
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
        return output.toByteArray()
    }
}
