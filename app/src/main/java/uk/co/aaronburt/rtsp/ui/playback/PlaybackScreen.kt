package uk.co.aaronburt.rtsp.ui.playback

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ui.theme.DarkVideoArea
import uk.co.aaronburt.rtsp.playback.DownloadStatus
import uk.co.aaronburt.rtsp.playback.RecordingSpan
import uk.co.aaronburt.rtsp.ui.components.formatElapsed
import uk.co.aaronburt.rtsp.ui.form.recorderTypeLabel
import uk.co.aaronburt.rtsp.ui.theme.Amber
import uk.co.aaronburt.rtsp.ui.theme.Danger
import uk.co.aaronburt.rtsp.ui.theme.MonoBody
import uk.co.aaronburt.rtsp.ui.theme.MonoSmall
import uk.co.aaronburt.rtsp.ui.theme.OnDangerContainer
import uk.co.aaronburt.rtsp.ui.theme.RecordingContainer
import uk.co.aaronburt.rtsp.ui.theme.RecordingText
import uk.co.aaronburt.rtsp.ui.theme.Scrim

private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")
private val SHORT_TIME = DateTimeFormatter.ofPattern("HH:mm")
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy")

@Composable
fun PlaybackScreen(
    viewModel: PlaybackViewModel,
    video: PlaybackVideoSlot,
    onBack: () -> Unit,
    onEditCamera: (String) -> Unit,
    allowRecording: Boolean,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    val camera = state.camera
    if (camera == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.camera_missing), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val events = remember(viewModel) {
        object : PlaybackVideoEvents {
            override fun onProgress(elapsedMs: Long) = viewModel.onProgress(elapsedMs)
            override fun onEnded() = viewModel.onEnded()
            override fun onError(reason: String) = viewModel.onPlayerError(reason)
        }
    }
    // The hour shown in the detailed timeline: the playing hour, or the one the person picked.
    var focusHour by remember(state.day) { mutableStateOf<Int?>(null) }
    val hour = focusHour ?: state.position?.hour ?: state.segments.lastOrNull()?.end?.hour ?: 12

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(camera.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(
                    text = stringResource(R.string.playback_title) + (state.type?.let { " · " + recorderTypeLabel(it) } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            IconButton(onClick = { onEditCamera(camera.id) }, modifier = Modifier.size(44.dp)) {
                Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.playback_settings))
            }
        }

        DarkVideoArea {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                video(state.source, state.sourceGeneration, state.paused, events, viewModel.sampleTap, Modifier.matchParentSize())
                state.position?.let { position ->
                    Text(
                        text = position.format(TIME),
                        style = MonoSmall,
                        color = Color.White,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                            .background(Scrim, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                val overlay = when {
                    state.playerError != null -> state.playerError
                    state.ended -> stringResource(R.string.playback_ended)
                    state.source == null && !state.loading && state.error == null -> stringResource(R.string.playback_pick_time)
                    else -> null
                }
                if (overlay != null) {
                    Text(
                        text = overlay,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.playerError != null) Danger else Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val active = state.position != null
            IconButton(onClick = { viewModel.skip(-30) }, enabled = active) {
                Icon(painterResource(R.drawable.ic_fast_rewind), contentDescription = stringResource(R.string.playback_back_30))
            }
            Spacer(Modifier.width(16.dp))
            FilledIconButton(onClick = viewModel::togglePause, enabled = state.source != null, modifier = Modifier.size(52.dp)) {
                Icon(
                    painterResource(if (state.paused) R.drawable.ic_play else R.drawable.ic_pause),
                    contentDescription = stringResource(if (state.paused) R.string.playback_play else R.string.playback_pause),
                )
            }
            Spacer(Modifier.width(16.dp))
            IconButton(onClick = { viewModel.skip(30) }, enabled = active) {
                Icon(painterResource(R.drawable.ic_fast_forward), contentDescription = stringResource(R.string.playback_forward_30))
            }
        }

        if (allowRecording) {
            RecordRow(
                recording = state.recording,
                seconds = state.recordingSeconds,
                enabled = state.source != null || state.recording,
                error = state.recordingError,
                onClick = viewModel::toggleRecording,
            )
        }

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DayPicker(
                day = state.day,
                canGoForward = state.day.isBefore(state.today),
                onPrevious = viewModel::previousDay,
                onNext = viewModel::nextDay,
            )
            Text(
                text = stringResource(R.string.playback_timeline_day),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Timeline(
                start = state.day.atStartOfDay(),
                length = Duration.ofDays(1),
                segments = state.segments,
                position = state.position,
                labels = (0..24 step 6).map { "%02d".format(it) },
                onPick = { time ->
                    focusHour = time.hour
                    viewModel.playAt(time)
                },
            )
            Text(
                text = stringResource(R.string.playback_timeline_hour, "%02d:00".format(hour)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Timeline(
                start = state.day.atTime(hour, 0),
                length = Duration.ofHours(1),
                segments = state.segments,
                position = state.position,
                labels = (0..60 step 15).map { "%02d:%02d".format(if (it == 60) (hour + 1) % 24 else hour, it % 60) },
                onPick = viewModel::playAt,
            )

            if (allowRecording && state.canDownload) {
                DownloadSection(
                    state = state,
                    onSetStart = viewModel::markClipStart,
                    onSetEnd = viewModel::markClipEnd,
                    onClear = viewModel::clearClip,
                    onDownload = viewModel::downloadClip,
                    onCancel = viewModel::cancelDownload,
                    onDismiss = viewModel::dismissDownload,
                )
            }

            when {
                state.loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.playback_loading), style = MaterialTheme.typography.bodyMedium)
                }
                state.error != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.error.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = Danger)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::retry) { Text(stringResource(R.string.playback_retry)) }
                        Button(onClick = { onEditCamera(camera.id) }) { Text(stringResource(R.string.playback_settings)) }
                    }
                }
                !state.canSearch -> Hint(stringResource(R.string.playback_no_search))
                state.recordings.isEmpty() -> Hint(stringResource(R.string.playback_none))
                else -> {
                    Text(
                        text = pluralStringResource(R.plurals.playback_count, state.recordings.size, state.recordings.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    state.segments.asReversed().forEach { segment ->
                        SegmentRow(
                            segment = segment,
                            playing = state.position?.let { it in segment } == true,
                            onClick = {
                                focusHour = segment.start.hour
                                viewModel.playAt(segment.start)
                            },
                            onDownload = if (allowRecording && state.canDownload && state.download !is DownloadStatus.Running) {
                                { viewModel.downloadSegment(segment) }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DayPicker(day: LocalDate, canGoForward: Boolean, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = stringResource(R.string.playback_previous_day))
        }
        Text(
            text = day.format(DAY),
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onNext, enabled = canGoForward) {
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = stringResource(R.string.playback_next_day))
        }
    }
}

@Composable
private fun SegmentRow(segment: RecordingSpan, playing: Boolean, onClick: () -> Unit, onDownload: (() -> Unit)?) {
    val minutes = Duration.between(segment.start, segment.end).toMinutes()
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (playing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = if (onDownload == null) 14.dp else 4.dp)
                .defaultMinSize(minHeight = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                text = "${segment.start.format(SHORT_TIME)} – ${segment.end.format(SHORT_TIME)}",
                style = MonoBody,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (minutes < 1) "<1 min" else "$minutes min",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onDownload != null) {
                IconButton(onClick = onDownload, modifier = Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.ic_download), contentDescription = stringResource(R.string.playback_download_segment))
                }
            }
        }
    }
}

/** Saves what is playing to Recordings. The video keeps playing, and each stream goes to its own file. */
@Composable
private fun RecordRow(recording: Boolean, seconds: Int, enabled: Boolean, error: String?, onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(14.dp),
            color = if (recording) RecordingContainer else MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.5.dp, if (recording) Danger else MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth().height(44.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(if (recording) RoundedCornerShape(3.dp) else CircleShape)
                        .background(if (enabled) Danger else Danger.copy(alpha = 0.38f)),
                )
                Text(
                    text = stringResource(if (recording) R.string.playback_stop_recording else R.string.playback_record),
                    color = if (recording) OnDangerContainer else MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (recording) {
                    Text(text = formatElapsed(seconds), style = MonoSmall, color = RecordingText)
                }
            }
        }
        if (error != null) {
            Text(
                text = stringResource(R.string.recording_failed, error),
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )
        }
    }
}

/** Marks the start and end of a clip at the playing time and copies it from the recorder. */
@Composable
private fun DownloadSection(
    state: PlaybackState,
    onSetStart: () -> Unit,
    onSetEnd: () -> Unit,
    onClear: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val running = state.download is DownloadStatus.Running
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.playback_download_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.playback_download_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ClipPoint(R.string.playback_clip_start, state.clipStart, enabled = state.position != null && !running, onSet = onSetStart)
        ClipPoint(R.string.playback_clip_end, state.clipEnd, enabled = state.position != null && !running, onSet = onSetEnd)
        state.clipError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Danger) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onDownload, enabled = state.clip != null && !running) {
                Icon(painterResource(R.drawable.ic_download), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.playback_clip_download))
            }
            TextButton(onClick = onClear, enabled = (state.clipStart != null || state.clipEnd != null) && !running) {
                Text(stringResource(R.string.playback_clip_clear))
            }
        }
        when (val download = state.download) {
            DownloadStatus.Idle -> Unit
            is DownloadStatus.Running -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (download.totalSeconds > 0) {
                    LinearProgressIndicator(progress = { download.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(
                            R.string.playback_downloading,
                            formatElapsed(download.copiedSeconds.toInt()),
                            formatElapsed(download.totalSeconds.toInt()),
                        ),
                        style = MonoSmall,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.playback_download_starting), style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.playback_download_cancel)) }
            }
            is DownloadStatus.Done -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (download.clips > 1) {
                        stringResource(R.string.playback_download_done_many, download.clips)
                    } else {
                        stringResource(R.string.playback_download_done)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.playback_download_dismiss)) }
            }
            is DownloadStatus.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.playback_download_failed, download.message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Danger,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.playback_download_dismiss)) }
            }
        }
    }
}

@Composable
private fun ClipPoint(label: Int, time: LocalDateTime?, enabled: Boolean, onSet: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(48.dp))
        Text(
            text = time?.format(TIME) ?: stringResource(R.string.playback_clip_not_set),
            style = MonoBody,
            color = if (time == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = onSet, enabled = enabled) { Text(stringResource(R.string.playback_clip_set_here)) }
    }
}

/**
 * A bar from [start] for [length] showing recorded [segments] and the playing [position]. Tapping or
 * dragging along it picks a time.
 */
@Composable
private fun Timeline(
    start: LocalDateTime,
    length: Duration,
    segments: List<RecordingSpan>,
    position: LocalDateTime?,
    labels: List<String>,
    onPick: (LocalDateTime) -> Unit,
) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val recorded = MaterialTheme.colorScheme.primary
    val totalMs = length.toMillis().toFloat()
    fun fractionOf(time: LocalDateTime) = (Duration.between(start, time).toMillis() / totalMs).coerceIn(0f, 1f)
    fun timeAt(fraction: Float): LocalDateTime =
        start.plus(Duration.ofMillis((fraction.coerceIn(0f, 0.9999f) * totalMs).toLong())).withNano(0)
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val end = start.plus(length)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .pointerInput(start, length) {
                    detectTapGestures { offset -> onPick(timeAt(offset.x / size.width)) }
                }
                .pointerInput(start, length) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragFraction = it.x / size.width },
                        onDragEnd = {
                            dragFraction?.let { onPick(timeAt(it)) }
                            dragFraction = null
                        },
                        onDragCancel = { dragFraction = null },
                        onHorizontalDrag = { change, _ -> dragFraction = (change.position.x / size.width).coerceIn(0f, 1f) },
                    )
                },
        ) {
            val radius = CornerRadius(6.dp.toPx())
            drawRoundRect(track, cornerRadius = radius)
            segments.filter { it.end.isAfter(start) && it.start.isBefore(end) }.forEach { segment ->
                val left = fractionOf(segment.start) * size.width
                val right = fractionOf(segment.end) * size.width
                drawRect(recorded, topLeft = Offset(left, 0f), size = Size((right - left).coerceAtLeast(1.5f), size.height))
            }
            val cursor = dragFraction ?: position?.takeIf { !it.isBefore(start) && it.isBefore(end) }?.let(::fractionOf)
            if (cursor != null) {
                val x = cursor * size.width
                drawRect(Amber, topLeft = Offset(x - 1.5.dp.toPx(), -2f), size = Size(3.dp.toPx(), size.height + 4f))
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            labels.forEach { Text(it, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
