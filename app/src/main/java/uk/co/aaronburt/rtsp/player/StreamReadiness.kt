package uk.co.aaronburt.rtsp.player

import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** Suspends until the stream is playing with a rendered frame (true) or has failed (false). */
suspend fun LiveStreamController.awaitFirstFrame(): Boolean =
    combine(state, videoFrameAvailable) { state, frame ->
        when {
            state is StreamState.Failed -> false
            state == StreamState.Playing && frame -> true
            else -> null
        }
    }.filterNotNull().first()
