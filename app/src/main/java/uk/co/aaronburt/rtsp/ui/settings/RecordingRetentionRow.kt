package uk.co.aaronburt.rtsp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.recording.RecordingAgeLimit
import uk.co.aaronburt.rtsp.recording.RecordingRetention
import uk.co.aaronburt.rtsp.recording.RecordingSizeLimit
import uk.co.aaronburt.rtsp.ui.components.SegmentedToggle

/** Lets the person cap how much space and how long recordings are kept for. */
@Composable
fun RecordingRetentionRow(retention: RecordingRetention, modifier: Modifier = Modifier) {
    val policy by retention.policy.collectAsStateWithLifecycle()
    Column(
        modifier = modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.retention_title), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(R.string.retention_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(stringResource(R.string.retention_size_label), style = MaterialTheme.typography.labelMedium)
        SegmentedToggle(
            options = RecordingSizeLimit.entries,
            selected = policy.size,
            label = {
                when (it) {
                    RecordingSizeLimit.NoLimit -> stringResource(R.string.retention_no_limit)
                    else -> stringResource(R.string.retention_gb, (it.bytes!! / (1024L * 1024L * 1024L)).toInt())
                }
            },
            onSelect = retention::setSizeLimit,
        )
        Text(stringResource(R.string.retention_age_label), style = MaterialTheme.typography.labelMedium)
        SegmentedToggle(
            options = RecordingAgeLimit.entries,
            selected = policy.age,
            label = {
                when (it) {
                    RecordingAgeLimit.Never -> stringResource(R.string.retention_never)
                    else -> stringResource(R.string.retention_days, it.days!!.toInt())
                }
            },
            onSelect = retention::setAgeLimit,
        )
    }
}
