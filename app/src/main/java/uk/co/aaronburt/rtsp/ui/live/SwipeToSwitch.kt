package uk.co.aaronburt.rtsp.ui.live

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

enum class SwipeDirection { Previous, Next }

/**
 * Decides whether a finished one-finger drag was a sideways swipe. A swipe left (negative [dx]) means the
 * next camera, as in a photo gallery. It must be mostly sideways so a slow vertical drag does not count.
 */
internal fun swipeDirection(dx: Float, dy: Float, minDistance: Float): SwipeDirection? = when {
    abs(dx) < minDistance || abs(dx) < abs(dy) * 2f -> null
    dx < 0f -> SwipeDirection.Next
    else -> SwipeDirection.Previous
}

/**
 * Calls [onSwipe] after a sideways one-finger swipe across the video. The gesture is only watched, never
 * consumed, so pinch-to-zoom and taps keep working; a swipe while zoomed in or with two fingers is ignored.
 */
internal fun Modifier.swipeToSwitch(
    enabled: Boolean,
    isZoomed: () -> Boolean,
    onSwipe: (SwipeDirection) -> Unit,
): Modifier = if (!enabled) this else composed {
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val currentIsZoomed by rememberUpdatedState(isZoomed)
    pointerInput(Unit) {
        val minDistance = 72.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (currentIsZoomed()) return@awaitEachGesture
            var multiTouch = false
            var last = down.position
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1) multiTouch = true
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                last = change.position
                if (!change.pressed) break
            }
            if (multiTouch || currentIsZoomed()) return@awaitEachGesture
            swipeDirection(last.x - down.position.x, last.y - down.position.y, minDistance)?.let(currentOnSwipe)
        }
    }
}
