package uk.co.aaronburt.rtsp.ui.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.cast.CastController
import uk.co.aaronburt.rtsp.cast.CastDevice
import uk.co.aaronburt.rtsp.cast.CastState
import uk.co.aaronburt.rtsp.ui.theme.Danger

/** The header's cast button, highlighted while this camera is on a TV. */
@Composable
internal fun CastHeaderButton(castingHere: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) {
        Icon(
            painter = painterResource(R.drawable.ic_cast),
            contentDescription = stringResource(if (castingHere) R.string.cast_stop else R.string.cast_to_tv),
            tint = if (castingHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Lists the TVs on the network as they answer. Picking one starts casting. */
@Composable
internal fun CastDeviceDialog(controller: CastController, onPick: (CastDevice) -> Unit, onDismiss: () -> Unit) {
    val devicesFlow = remember(controller) { controller.devices() }
    val devices by devicesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cast_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.cast_searching),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(devices, key = { it.id }) { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(device) }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(painter = painterResource(R.drawable.ic_cast), contentDescription = null, modifier = Modifier.size(20.dp))
                            Column {
                                Text(text = device.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = stringResource(
                                        when (device) {
                                            is CastDevice.Chromecast -> R.string.cast_kind_chromecast
                                            is CastDevice.Dlna -> R.string.cast_kind_dlna
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.cast_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Shows what is being cast, with a button to stop, or why casting stopped. */
@Composable
internal fun CastStatusCard(state: CastState, cameraId: String, onStop: () -> Unit, onDismissError: () -> Unit) {
    when (state) {
        is CastState.Active -> {
            if (state.cameraId != cameraId) return
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.connected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cast),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                    Text(
                        text = stringResource(
                            if (state.connected) R.string.cast_status_casting else R.string.cast_status_connecting,
                            state.device.name,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onStop) { Text(stringResource(R.string.cast_stop)) }
                }
            }
        }
        is CastState.Failed -> {
            if (state.cameraId != cameraId) return
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.cast_failed, state.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = Danger,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismissError) { Text(stringResource(R.string.cast_dismiss)) }
            }
        }
        CastState.Idle -> Unit
    }
}
