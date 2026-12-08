package uk.co.aaronburt.rtsp.widget

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.snapshot.Snapshot

/**
 * Redraws the widgets when what they show changes: a new snapshot, a status change, a renamed or
 * re-ordered camera. Pushes are throttled, because the camera list stores a new preview every 15 seconds.
 */
class WidgetUpdateObserver(
    private val signatures: Flow<WidgetSignature>,
    private val throttle: UpdateThrottle = UpdateThrottle(MIN_PUSH_INTERVAL_MS),
    private val clock: () -> Long = System::currentTimeMillis,
    private val push: suspend () -> Unit,
) {
    fun start(scope: CoroutineScope): Job = scope.launch {
        // The first value is the state the widget was drawn from.
        signatures.distinctUntilChanged().drop(1).collectLatest {
            // A newer change replaces the wait, so a burst becomes one push at the end of the interval.
            delay(throttle.waitMs(clock()))
            throttle.markPushed(clock())
            withContext(NonCancellable) { push() }
        }
    }

    companion object {
        const val MIN_PUSH_INTERVAL_MS = 60_000L
    }
}

/**
 * [hideImages] is true while the app lock is on: the widget then shows names and status but no camera
 * images, since anyone holding the unlocked phone can see the home screen.
 */
fun widgetSignatures(
    cameras: Flow<List<Camera>>,
    snapshots: Flow<Map<String, Snapshot>>,
    hideImages: Flow<Boolean> = flowOf(false),
): Flow<WidgetSignature> = combine(cameras, snapshots, hideImages, ::signatureOf)
