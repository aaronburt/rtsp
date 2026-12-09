package uk.co.aaronburt.rtsp.snapshot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.max

private val StampTime: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

/** The text drawn on a saved snapshot: the camera name and the local time it was taken. */
fun snapshotStampText(cameraName: String, takenAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val time = StampTime.format(Instant.ofEpochMilli(takenAtMs).atZone(zone))
    val name = cameraName.trim()
    return if (name.isEmpty()) time else "$name  $time"
}

/**
 * Draws [text] in the bottom-left corner of [bitmap] on a dark band, so it stays readable over any picture.
 * Returns the stamped bitmap, which is [bitmap] itself when it could be drawn on; otherwise a copy, and
 * [bitmap] is recycled. Either way the caller recycles only the result.
 */
fun stampSnapshot(bitmap: Bitmap, text: String): Bitmap {
    val target = if (bitmap.isMutable) {
        bitmap
    } else {
        bitmap.copy(Bitmap.Config.ARGB_8888, true).also { bitmap.recycle() }
    }
    val canvas = Canvas(target)
    val textSize = max(14f, target.height * 0.032f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        this.textSize = textSize
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    val bounds = Rect()
    paint.getTextBounds(text, 0, text.length, bounds)
    val padding = textSize * 0.45f
    val margin = textSize * 0.5f
    val textWidth = paint.measureText(text)
    val band = RectF(
        margin,
        target.height - margin - textSize - padding * 2,
        margin + textWidth + padding * 2,
        target.height - margin,
    )
    val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
    canvas.drawRoundRect(band, padding, padding, background)
    val baseline = band.centerY() - (paint.descent() + paint.ascent()) / 2f
    canvas.drawText(text, band.left + padding, baseline, paint)
    return target
}
