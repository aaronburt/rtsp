package uk.co.aaronburt.rtsp.widget

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraConnectionStatus
import uk.co.aaronburt.rtsp.snapshot.Snapshot

private const val MIN_TILE_WIDTH_DP = 120
private const val MIN_TILE_HEIGHT_DP = 90
internal const val MAX_COLUMNS = 3
internal const val MAX_ROWS = 3
private const val TIME_MIN_TILE_WIDTH_DP = 120
private const val TIME_MIN_TILE_HEIGHT_DP = 70

/** How many tiles fit a widget of a given size, and how much each tile can show. */
data class WidgetLayout(val columns: Int, val rows: Int, val showTime: Boolean) {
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
        // The smallest tiles cannot fit a name, a status dot and a time, so the time goes first.
        showTime = tileWidth >= TIME_MIN_TILE_WIDTH_DP && tileHeight >= TIME_MIN_TILE_HEIGHT_DP,
    )
}

/** The order of the camera list, which people set by dragging, so the first cameras there fill the widget. */
fun orderForWidget(cameras: List<Camera>): List<Camera> = cameras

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

/**
 * When the tile's snapshot was taken: "13:05" for today, "2 Dec" before that. A clock time stays
 * correct between redraws, where a relative age like "5m" would go stale. Null without a snapshot.
 */
fun formatSnapshotTime(
    nowMs: Long,
    capturedAtMs: Long?,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String? {
    if (capturedAtMs == null) return null
    val captured = Instant.ofEpochMilli(capturedAtMs).atZone(zone)
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val pattern = if (captured.toLocalDate() == today) "HH:mm" else "d MMM"
    return DateTimeFormatter.ofPattern(pattern, locale).format(captured)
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
data class WidgetSignature(val tiles: List<TileSignature>, val hideImages: Boolean = false)

data class TileSignature(
    val id: String,
    val name: String,
    val favourite: Boolean,
    val status: WidgetStatus,
    val snapshotAt: Long?,
)

fun signatureOf(
    cameras: List<Camera>,
    snapshots: Map<String, Snapshot>,
    hideImages: Boolean = false,
): WidgetSignature =
    WidgetSignature(
        orderForWidget(cameras).take(MAX_WIDGET_TILES).map {
            // Hidden images never change what is drawn, so a new snapshot alone needs no redraw.
            TileSignature(it.id, it.name, it.favourite, statusOf(it), if (hideImages) null else snapshots[it.id]?.capturedAt)
        },
        hideImages,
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
