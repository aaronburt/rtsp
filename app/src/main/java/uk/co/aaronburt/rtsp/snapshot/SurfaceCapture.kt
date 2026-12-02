package uk.co.aaronburt.rtsp.snapshot

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import java.lang.ref.WeakReference
import kotlinx.coroutines.suspendCancellableCoroutine
import uk.co.aaronburt.rtsp.player.FrameSize

private const val MAX_CAPTURE_WIDTH = 640

class SurfaceCapture {
    private var view: WeakReference<SurfaceView>? = null

    fun attach(surfaceView: SurfaceView) {
        view = WeakReference(surfaceView)
    }

    fun request(maxDimension: Int = MAX_CAPTURE_WIDTH, sourceSize: FrameSize? = null, onResult: (Bitmap?) -> Unit) {
        val surfaceView = view?.get()
        if (surfaceView == null || surfaceView.width <= 0 || surfaceView.height <= 0 || !surfaceView.holder.surface.isValid) {
            onResult(null)
            return
        }
        val (width, height) = captureSize(sourceSize, surfaceView.width, surfaceView.height, maxDimension)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surfaceView, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    onResult(bitmap)
                } else {
                    bitmap.recycle()
                    onResult(null)
                }
            }, Handler(Looper.getMainLooper()))
        } catch (error: IllegalArgumentException) {
            bitmap.recycle()
            onResult(null)
        }
    }

    suspend fun captureFrame(size: FrameSize?, maxDimension: Int = 1920): Bitmap? = suspendCancellableCoroutine { continuation ->
        request(maxDimension = maxDimension, sourceSize = size) { bitmap ->
            continuation.resume(bitmap) { _, value, _ -> value?.recycle() }
        }
    }
}
