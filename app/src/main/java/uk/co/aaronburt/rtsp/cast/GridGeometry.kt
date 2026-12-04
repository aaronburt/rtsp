package uk.co.aaronburt.rtsp.cast

import kotlin.math.roundToInt

/** A rectangle in pixels, measured from the top left of the picture. */
data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int)

/** Where each camera goes in the multiview picture sent to the TV. */
object GridGeometry {
    /** The cell for tile [index] in a [columns] × [rows] grid filling [width] × [height], with [gap] between cells. */
    fun cell(index: Int, columns: Int, rows: Int, width: Int, height: Int, gap: Int): PixelRect {
        val column = index % columns
        val row = index / columns
        val cellWidth = (width - gap * (columns - 1)) / columns
        val cellHeight = (height - gap * (rows - 1)) / rows
        return PixelRect(column * (cellWidth + gap), row * (cellHeight + gap), cellWidth, cellHeight)
    }

    /**
     * The largest rectangle with the video's shape that fits in [cell], centred, so that no camera is
     * stretched. The whole cell when the video's size is not known yet.
     */
    fun fit(cell: PixelRect, videoWidth: Int, videoHeight: Int, pixelRatio: Float = 1f): PixelRect {
        if (videoWidth <= 0 || videoHeight <= 0 || pixelRatio <= 0f) return cell
        val videoAspect = videoWidth * pixelRatio / videoHeight
        val cellAspect = cell.width.toFloat() / cell.height
        return if (videoAspect > cellAspect) {
            val height = (cell.width / videoAspect).roundToInt().coerceIn(1, cell.height)
            PixelRect(cell.x, cell.y + (cell.height - height) / 2, cell.width, height)
        } else {
            val width = (cell.height * videoAspect).roundToInt().coerceIn(1, cell.width)
            PixelRect(cell.x + (cell.width - width) / 2, cell.y, width, cell.height)
        }
    }
}
