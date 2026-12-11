package uk.co.aaronburt.rtsp.ui.recordings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.ui.res.pluralStringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.recording.Recording
import uk.co.aaronburt.rtsp.recording.RecordingFolder
import uk.co.aaronburt.rtsp.recording.recordingShareIntent

@Composable
fun RecordingsScreen(viewModel: RecordingsViewModel, modifier: Modifier = Modifier) {
    val recordings by viewModel.recordings.collectAsStateWithLifecycle()
    val visible by viewModel.visible.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val folder by viewModel.folder.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<Recording?>(null) }
    val shareLabel = stringResource(R.string.action_share)

    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.refresh() }

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = stringResource(R.string.nav_recordings), style = MaterialTheme.typography.headlineMedium)
        (folder as? RecordingFolder.Picked)?.takeIf { !it.accessible }?.let { lost ->
            Text(
                text = stringResource(
                    R.string.recording_folder_lost_list,
                    lost.name ?: stringResource(R.string.recording_folder_unknown),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (recordings.isEmpty()) {
            Text(
                text = stringResource(R.string.recordings_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            RecordingFilterBar(
                filter = filter,
                onQueryChange = viewModel::setQuery,
                onDateChange = viewModel::setDateFilter,
            )
            if (visible.isEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.recordings_no_matches),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = viewModel::clearFilter) { Text(stringResource(R.string.recordings_clear_filters)) }
                }
            } else if (filter.active) {
                Text(
                    text = pluralStringResource(R.plurals.recordings_match_count, visible.size, visible.size, recordings.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { it.id }) { recording ->
                    RecordingRow(
                        recording = recording,
                        onPlay = {
                            val uri = viewModel.uriFor(recording) ?: return@RecordingRow
                            val intent = Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, "video/mp4")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try {
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, R.string.recording_no_player, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onShare = {
                            val uri = viewModel.uriFor(recording) ?: return@RecordingRow
                            try {
                                context.startActivity(Intent.createChooser(recordingShareIntent(uri, recording.title), shareLabel))
                            } catch (_: RuntimeException) {
                                Toast.makeText(context, R.string.recording_share_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDelete = { pendingDelete = recording },
                    )
                }
            }
        }
    }

    pendingDelete?.let { recording ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.recording_delete_title)) },
            text = { Text(stringResource(R.string.recording_delete_message, recording.title)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(recording)
                    pendingDelete = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun RecordingRow(recording: Recording, onPlay: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    Surface(
        onClick = onPlay,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = recording.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = stringResource(
                        R.string.recordings_size_date,
                        DateUtils.formatDateTime(
                            context,
                            recording.modifiedMs,
                            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
                        ),
                        Formatter.formatShortFileSize(context, recording.sizeBytes),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onShare) {
                Icon(
                    painter = painterResource(R.drawable.ic_share),
                    contentDescription = stringResource(R.string.recording_share),
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.recording_delete),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingFilterBar(
    filter: RecordingFilter,
    onQueryChange: (String) -> Unit,
    onDateChange: (RecordingDateFilter) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = filter.query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(stringResource(R.string.recordings_search_hint)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null, modifier = Modifier.size(20.dp)) },
        trailingIcon = if (filter.query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.recordings_clear_search),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        } else {
            null
        },
        shape = RoundedCornerShape(12.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            RecordingDateFilter.Any to R.string.recordings_date_any,
            RecordingDateFilter.Today to R.string.recordings_date_today,
            RecordingDateFilter.Last7Days to R.string.recordings_date_7_days,
            RecordingDateFilter.Last30Days to R.string.recordings_date_30_days,
        ).forEach { (option, label) ->
            FilterChip(
                selected = filter.date == option,
                onClick = { onDateChange(option) },
                label = { Text(stringResource(label)) },
            )
        }
        val day = filter.date as? RecordingDateFilter.Day
        FilterChip(
            selected = day != null,
            onClick = { picking = true },
            label = {
                Text(
                    day?.date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                        ?: stringResource(R.string.recordings_date_pick),
                )
            },
        )
    }
    if (picking) {
        val initial = (filter.date as? RecordingDateFilter.Day)?.date
            ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        val todayUtcEnd = LocalDate.now().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initial,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis < todayUtcEnd
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    enabled = state.selectedDateMillis != null,
                    onClick = {
                        state.selectedDateMillis?.let { millis ->
                            // The picker gives midnight UTC for the chosen day.
                            onDateChange(RecordingDateFilter.Day(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()))
                        }
                        picking = false
                    },
                ) { Text(stringResource(R.string.recordings_date_pick_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) }
            },
        ) {
            DatePicker(state = state)
        }
    }
}
