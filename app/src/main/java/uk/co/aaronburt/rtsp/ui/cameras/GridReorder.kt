package uk.co.aaronburt.rtsp.ui.cameras

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * Long press and drag to reorder the items of a [LazyGridState]. While a drag is in progress, and until the
 * saved order comes back from the repository, [arrange] shows the dragged order.
 */
@Stable
class GridReorderState internal constructor(
    private val grid: LazyGridState,
    private val haptics: HapticFeedback,
    private val edgePx: Float,
    private val maxScrollPx: Float,
) {
    /** The key of the item under the finger, or null when nothing is being dragged. */
    var draggingKey by mutableStateOf<String?>(null)
        private set

    private var order by mutableStateOf<List<String>?>(null)
    private var pointer by mutableStateOf(Offset.Zero)
    private var grab by mutableStateOf(Offset.Zero)
    internal var onDrop: (List<String>) -> Unit = {}
    internal var shown: List<String> = emptyList()

    /** [items] in the order being dragged, or as they are when nothing is pending. */
    fun <T> arrange(items: List<T>, key: (T) -> String): List<T> {
        val ids = order ?: return items
        val byKey = items.associateBy(key)
        return ids.mapNotNull(byKey::get) + items.filterNot { key(it) in ids }
    }

    /** Called with each new list from the repository, so a pending order is dropped once it is saved. */
    fun settle(ids: List<String>) {
        val pending = order ?: return
        if (draggingKey == null && (ids == pending || ids.toSet() != pending.toSet())) order = null
    }

    /** Where to draw the dragged item, relative to its slot in the grid. */
    fun offsetOf(key: String): IntOffset {
        if (key != draggingKey) return IntOffset.Zero
        val slot = itemInfo(key)?.offset ?: return IntOffset.Zero
        val at = pointer - grab
        return IntOffset((at.x - slot.x).toInt(), (at.y - slot.y).toInt())
    }

    internal fun start(at: Offset) {
        val item = itemAt(at) ?: return
        val key = item.key as? String ?: return
        val current = arrange(shown) { it }
        if (key !in current) return
        order = current
        draggingKey = key
        pointer = at
        grab = at - Offset(item.offset.x.toFloat(), item.offset.y.toFloat())
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    internal fun drag(amount: Offset) {
        if (draggingKey == null) return
        pointer += amount
        swapUnderPointer()
    }

    internal fun end() {
        val dropped = order
        draggingKey = null
        if (dropped != null) onDrop(dropped)
    }

    internal fun cancel() {
        draggingKey = null
        order = null
    }

    /** Scrolls the grid while the finger is held near its top or bottom edge. */
    internal suspend fun autoScroll() {
        while (draggingKey != null) {
            val height = grid.layoutInfo.viewportSize.height
            val speed = when {
                pointer.y < edgePx -> -maxScrollPx * (1f - pointer.y.coerceAtLeast(0f) / edgePx)
                pointer.y > height - edgePx -> maxScrollPx * (1f - (height - pointer.y).coerceAtLeast(0f) / edgePx)
                else -> 0f
            }
            if (speed != 0f && grid.scrollBy(speed) != 0f) swapUnderPointer()
            withFrameNanos { }
        }
    }

    private fun swapUnderPointer() {
        val key = draggingKey ?: return
        val current = order ?: return
        val target = itemAt(pointer)?.key as? String ?: return
        if (target == key || target !in current) return
        // Wait until the grid has laid out the previous move, or a stale layout would swap it straight back.
        if (itemInfo(key)?.index != current.indexOf(key)) return
        val moved = current.toMutableList()
        moved.remove(key)
        moved.add(current.indexOf(target), key)
        order = moved
    }

    private fun itemAt(at: Offset): LazyGridItemInfo? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        at.x >= it.offset.x && at.x < it.offset.x + it.size.width &&
            at.y >= it.offset.y && at.y < it.offset.y + it.size.height
    }

    private fun itemInfo(key: String): LazyGridItemInfo? =
        grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
}

@Composable
fun rememberGridReorderState(
    grid: LazyGridState,
    shown: List<String>,
    onDrop: (List<String>) -> Unit,
): GridReorderState {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val state = remember(grid, haptics, density) {
        with(density) { GridReorderState(grid, haptics, edgePx = 64.dp.toPx(), maxScrollPx = 18.dp.toPx()) }
    }
    state.onDrop = onDrop
    state.shown = shown
    LaunchedEffect(state, state.draggingKey != null) { state.autoScroll() }
    return state
}

/** Lets the grid's items be dragged after a long press. */
fun Modifier.reorderable(state: GridReorderState, enabled: Boolean): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(state) {
            detectDragGesturesAfterLongPress(
                onDragStart = state::start,
                onDrag = { change, amount ->
                    change.consume()
                    state.drag(amount)
                },
                onDragEnd = state::end,
                onDragCancel = state::cancel,
            )
        }
    }

/**
 * The full camera order after the cameras in [visible] were rearranged among themselves. Cameras hidden by
 * a filter or search keep their places, and the visible ones fill the places the visible ones had.
 */
fun mergeVisibleOrder(all: List<String>, visible: List<String>): List<String> {
    val shown = visible.toSet()
    val next = visible.filter { it in all }.iterator()
    return all.map { if (it in shown && next.hasNext()) next.next() else it }
}
