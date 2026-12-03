package uk.co.aaronburt.rtsp.ui.form

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.playback.RecorderType
import uk.co.aaronburt.rtsp.ui.theme.MonoBody

@Composable
fun recorderTypeLabel(type: RecorderType): String = stringResource(
    when (type) {
        RecorderType.Auto -> R.string.recorder_type_auto
        RecorderType.Xmeye -> R.string.recorder_type_xmeye
        RecorderType.Hikvision -> R.string.recorder_type_hikvision
        RecorderType.Dahua -> R.string.recorder_type_dahua
        RecorderType.Off -> R.string.recorder_type_off
    },
)

/** Per-camera DVR/NVR playback settings: the recorder type (compatibility mode), channel and port. */
@Composable
internal fun RecorderSection(
    state: FormState,
    onType: (RecorderType) -> Unit,
    onChannel: (String) -> Unit,
    onPort: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.recorder_section_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.recorder_section_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RecorderTypePicker(selected = state.recorderType, onSelect = onType)
        if (state.recorderType != RecorderType.Off) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(
                    value = state.recorderChannel,
                    onValueChange = onChannel,
                    label = stringResource(R.string.recorder_channel),
                    supporting = if (state.showErrors && state.errors.recorderChannelInvalid) {
                        stringResource(R.string.recorder_channel_invalid)
                    } else {
                        stringResource(R.string.recorder_channel_hint)
                    },
                    isError = state.showErrors && state.errors.recorderChannelInvalid,
                    modifier = Modifier.weight(1f),
                )
                NumberField(
                    value = state.recorderPort,
                    onValueChange = onPort,
                    label = stringResource(R.string.recorder_port),
                    supporting = if (state.showErrors && state.errors.recorderPortInvalid) {
                        stringResource(R.string.recorder_port_invalid)
                    } else {
                        stringResource(R.string.recorder_port_hint)
                    },
                    isError = state.showErrors && state.errors.recorderPortInvalid,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RecorderTypePicker(selected: RecorderType, onSelect: (RecorderType) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { open = true },
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.recorder_type),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = recorderTypeLabel(selected),
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    )
                }
                Icon(painter = painterResource(R.drawable.ic_expand_more), contentDescription = null)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            RecorderType.entries.forEach { type ->
                DropdownMenuItem(
                    text = { Text(recorderTypeLabel(type)) },
                    onClick = {
                        open = false
                        onSelect(type)
                    },
                )
            }
        }
    }
}

@Composable
private fun NumberField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    supporting: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        supportingText = { Text(supporting) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
        textStyle = MonoBody,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            errorContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
        ),
    )
}
