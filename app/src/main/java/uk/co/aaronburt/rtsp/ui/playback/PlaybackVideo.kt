package uk.co.aaronburt.rtsp.ui.playback

import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import kotlinx.coroutines.delay
import uk.co.aaronburt.rtsp.playback.PlaybackSource
import uk.co.aaronburt.rtsp.playback.xmeye.DvripDataSource
import uk.co.aaronburt.rtsp.playback.xmeye.XmFrameExtractor
import uk.co.aaronburt.rtsp.player.TappingRenderersFactory
import uk.co.aaronburt.rtsp.player.VideoSampleTap
import uk.co.aaronburt.rtsp.player.describePlaybackError

/** Events from the video player back to the playback screen. */
interface PlaybackVideoEvents {
    fun onProgress(elapsedMs: Long)
    fun onEnded()
    fun onError(reason: String)
}

/**
 * Draws [source] (null shows nothing), keyed on [generation] so a new request always restarts it. The
 * compressed video it decodes is passed to [tap], if there is one, so it can be saved as a recording.
 */
typealias PlaybackVideoSlot = @Composable (
    source: PlaybackSource?,
    generation: Int,
    paused: Boolean,
    events: PlaybackVideoEvents,
    tap: VideoSampleTap?,
    modifier: Modifier,
) -> Unit

val PlaceholderPlaybackVideo: PlaybackVideoSlot = { _, _, _, _, _, modifier ->
    Box(modifier = modifier.background(Color.Black))
}

val Media3PlaybackVideo: PlaybackVideoSlot = { source, generation, paused, events, tap, modifier ->
    Media3PlaybackVideoImpl(source, generation, paused, events, tap, modifier)
}

private const val PROGRESS_INTERVAL_MS = 500L

@OptIn(UnstableApi::class)
@Composable
private fun Media3PlaybackVideoImpl(
    source: PlaybackSource?,
    generation: Int,
    paused: Boolean,
    events: PlaybackVideoEvents,
    tap: VideoSampleTap?,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val currentTap by rememberUpdatedState(tap)
    val player = remember {
        val appContext = context.applicationContext
        // The tap sees every sample the player decodes, which is how what is playing gets recorded.
        ExoPlayer.Builder(appContext, TappingRenderersFactory(appContext, tap)).build()
    }
    val currentEvents by rememberUpdatedState(events)
    var buffering by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_ENDED) {
                    currentTap?.onStopped()
                    currentEvents.onEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                buffering = false
                currentEvents.onError(describePlaybackError(error))
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            currentTap?.onStopped()
        }
    }
    LaunchedEffect(player, source, generation) {
        player.stop()
        player.clearMediaItems()
        // The recording of the stream that was playing ends here; the next stream starts a new file.
        currentTap?.onStopped()
        if (source == null) return@LaunchedEffect
        player.setMediaSource(mediaSource(source))
        player.prepare()
        player.playWhenReady = true
        while (true) {
            delay(PROGRESS_INTERVAL_MS)
            if (player.playbackState == Player.STATE_READY) currentEvents.onProgress(player.currentPosition)
        }
    }
    LaunchedEffect(player, paused) { player.playWhenReady = !paused }

    Box(modifier = modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { SurfaceView(it).also(player::setVideoSurfaceView) },
            modifier = Modifier.matchParentSize(),
        )
        if (buffering && source != null) CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}

@OptIn(UnstableApi::class)
internal fun mediaSource(source: PlaybackSource): MediaSource = when (source) {
    is PlaybackSource.Rtsp -> RtspMediaSource.Factory()
        .setForceUseRtpTcp(true)
        .setTimeoutMs(8_000)
        .createMediaSource(MediaItem.fromUri(source.url))
    is PlaybackSource.Xmeye -> ProgressiveMediaSource.Factory(
        DvripDataSource.Factory(source.playback),
        ExtractorsFactory { arrayOf<Extractor>(XmFrameExtractor()) },
    ).createMediaSource(MediaItem.fromUri(source.playback.uri))
}
