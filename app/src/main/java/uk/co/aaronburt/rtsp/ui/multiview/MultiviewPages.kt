package uk.co.aaronburt.rtsp.ui.multiview

import uk.co.aaronburt.rtsp.data.Camera

/**
 * The cameras multiview shows, in camera list order. With no choice saved (or none of the chosen cameras
 * left) every camera is shown, as before the picker existed.
 */
fun multiviewCameras(all: List<Camera>, chosenIds: List<String>): List<Camera> {
    if (chosenIds.isEmpty()) return all
    val chosen = chosenIds.toSet()
    return all.filter { it.id in chosen }.ifEmpty { all }
}

fun pageCount(cameras: Int, layout: GridLayout): Int {
    val capacity = layout.columns * layout.rows
    return maxOf(1, (cameras + capacity - 1) / capacity)
}

/** The cameras on [page], which is clamped to the pages that exist. */
fun camerasOnPage(cameras: List<Camera>, layout: GridLayout, page: Int): List<Camera> {
    val capacity = layout.columns * layout.rows
    val clamped = page.coerceIn(0, pageCount(cameras.size, layout) - 1)
    return cameras.drop(clamped * capacity).take(capacity)
}

/** After switching layout, the page that still shows the first camera of the page that was showing. */
fun pageAfterLayoutChange(page: Int, from: GridLayout, to: GridLayout): Int =
    page * (from.columns * from.rows) / (to.columns * to.rows)
