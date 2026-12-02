package uk.co.aaronburt.rtsp.widget

import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraConnectionStatus
import uk.co.aaronburt.rtsp.snapshot.Snapshot

private const val MIN_TILE_WIDTH_DP = 120
private const val MIN_TILE_HEIGHT_DP = 90
internal const val MAX_COLUMNS = 3
internal const val MAX_ROWS = 3
private const val AGE_MIN_TILE_WIDTH_DP = 120
private const val AGE_MIN_TILE_HEIGHT_DP = 70
private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

/** How many tiles fit a widget of a given size, and how much each tile can show. */
data class WidgetLayout(val columns: Int, val rows: Int, val showAge: Boolean) {
    val capacity: Int get() = columns * rows
}

fun layoutFor(widthDp: Int, heightDp: Int): WidgetLayout {
    val columns = (widthDp / MIN_TILE_WIDTH_DP).coerceIn(1, MAX_COLUMNS)
    val rows = (heightDp / MIN_TILE_HEIGHT_DP).coerceIn(1, MAX_ROWS)
    val tileWidth = widthDp / columns
    val tileHeight = heightDp / rows
    return WidgetLayout(
        columns = columns,
        rows = rows,
        // The smallest tiles cannot fit a name, a status dot and an age, so the age goes first.
        showAge = tileWidth >= AGE_MIN_TILE_WIDTH_DP && tileHeight >= AGE_MIN_TILE_HEIGHT_DP,
    )
}

/** Favourites first, then the rest. Each group keeps the order of the camera list. */
fun orderForWidget(cameras: List<Camera>): List<Camera> =
    cameras.filter { it.favourite } + cameras.filterNot { it.favourite }

/** The items a widget of this layout displays, split into rows of at most `columns` tiles. */
fun <T> tileRows(ordered: List<T>, layout: WidgetLayout): List<List<T>> =
    ordered.take(layout.capacity).chunked(layout.columns)

/**
 * Every widget shows the same ordered list, so the cameras shown on any widget are the first
 * `capacity` of the largest one. Nothing else needs a background refresh.
 */
fun camerasToRefresh(ordered: List<Camera>, layouts: List<WidgetLayout>): List<Camera> {
    val capacity = layouts.maxOfOrNull { it.capacity } ?: return emptyList()
    return ordered.take(capacity)
}

enum class WidgetStatus { Online, Offline, Unknown }

fun statusOf(camera: Camera): WidgetStatus = when {
    !camera.online || camera.connectionStatus == CameraConnectionStatus.Offline -> WidgetStatus.Offline
    camera.connectionStatus == CameraConnectionStatus.Online -> WidgetStatus.Online
    else -> WidgetStatus.Unknown
}

/** Short age for a tile: "now", "5m", "3h" or "2d". Null when there is no snapshot yet. */
fun formatAge(nowMs: Long, capturedAtMs: Long?): String? {
    if (capturedAtMs == null) return null
    val age = (nowMs - capturedAtMs).coerceAtLeast(0)
    return when {
        age < MINUTE_MS -> "now"
        age < HOUR_MS -> "${age / MINUTE_MS}m"
        age < DAY_MS -> "${age / HOUR_MS}h"
        else -> "${age / DAY_MS}d"
    }
}

/** Longest side, in pixels, of the bitmap a tile receives. RemoteViews cap the total bitmap memory. */
const val WIDGET_BITMAP_LIMIT = 320

/** The largest number of tiles any widget shows. */
const val MAX_WIDGET_TILES = MAX_COLUMNS * MAX_ROWS

fun sampleSizeFor(width: Int, height: Int, limit: Int): Int {
    var sample = 1
    while (maxOf(width, height) / (sample * 2) >= limit) sample *= 2
    return sample
}

/** The state that decides whether a widget needs redrawing; anything outside it changes nothing visible. */
data class WidgetSignature(val tiles: List<TileSignature>)

data class TileSignature(
    val id: String,
    val name: String,
    val favourite: Boolean,
    val status: WidgetStatus,
    val snapshotAt: Long?,
)

fun signatureOf(cameras: List<Camera>, snapshots: Map<String, Snapshot>): WidgetSignature =
    WidgetSignature(
        orderForWidget(cameras).take(MAX_WIDGET_TILES).map {
            TileSignature(it.id, it.name, it.favourite, statusOf(it), snapshots[it.id]?.capturedAt)
        },
    )

/** Allows at most one widget push per interval; later requests wait for the rest of the interval. */
class UpdateThrottle(private val minIntervalMs: Long) {
    private var lastPushAt: Long? = null

    fun waitMs(now: Long): Long {
        val last = lastPushAt ?: return 0
        return (last + minIntervalMs - now).coerceIn(0, minIntervalMs)
    }

    fun markPushed(now: Long) {
        lastPushAt = now
    }
}
