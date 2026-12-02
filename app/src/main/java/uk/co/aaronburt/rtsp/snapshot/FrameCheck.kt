package uk.co.aaronburt.rtsp.snapshot

import android.graphics.Bitmap

private const val BLANK_LUMA_THRESHOLD = 12

fun isBlankFrame(pixels: IntArray): Boolean {
    if (pixels.isEmpty()) return true
    return pixels.none { argb ->
        val red = (argb shr 16) and 0xFF
        val green = (argb shr 8) and 0xFF
        val blue = argb and 0xFF
        (red * 299 + green * 587 + blue * 114) / 1000 > BLANK_LUMA_THRESHOLD
    }
}

private const val SAMPLE_WIDTH = 16
private const val SAMPLE_HEIGHT = 9

/** True when a downscaled copy of the frame is effectively black. The bitmap is left untouched. */
fun isBlankBitmap(bitmap: Bitmap): Boolean {
    val sample = Bitmap.createScaledBitmap(bitmap, SAMPLE_WIDTH, SAMPLE_HEIGHT, false)
    val pixels = IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT)
    sample.getPixels(pixels, 0, SAMPLE_WIDTH, 0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
    if (sample !== bitmap) sample.recycle()
    return isBlankFrame(pixels)
}
