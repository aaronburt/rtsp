package uk.co.aaronburt.rtsp.ui.form

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.discovery.DiscoveredCamera
import uk.co.aaronburt.rtsp.ui.theme.MonoBody

/** "Find cameras on this network": a Scan button and the cameras it found. Tapping one fills in the form. */
@Composable
fun CameraDiscoverySection(
    state: DiscoveryState,
    onScan: () -> Unit,
    onSelect: (DiscoveredCamera) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.discovery_title),
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    )
                    Text(
                        text = stringResource(R.string.discovery_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onScan,
                    enabled = !state.scanning,
                    modifier = Modifier.testTag("discovery_scan"),
                ) {
                    if (state.scanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = stringResource(
                            when {
                                state.scanning -> R.string.discovery_scanning
                                state.scanned -> R.string.discovery_scan_again
                                else -> R.string.discovery_scan
                            },
                        ),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }

            if (state.cameras.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = stringResource(R.string.discovery_found, state.cameras.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
                )
                state.cameras.forEach { camera ->
                    DiscoveredCameraRow(
                        camera = camera,
                        resolving = state.resolvingHost == camera.host,
                        selected = state.selectedHost == camera.host,
                        enabled = state.resolvingHost == null,
                        onClick = { onSelect(camera) },
                    )
                }
            }

            state.message?.let { message ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp).testTag("discovery_message"),
                )
            }
        }
    }
}

@Composable
private fun DiscoveredCameraRow(
    camera: DiscoveredCamera,
    resolving: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val protocol = stringResource(if (camera.supportsOnvif) R.string.discovery_onvif else R.string.discovery_rtsp)
    val address = camera.rtspPort?.takeIf { it != 554 }?.let { "${camera.host}:$it" } ?: camera.host
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("discovered_${camera.host}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_videocam),
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = camera.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "$address · $protocol",
                style = MonoBody,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            resolving -> CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            selected -> Text(
                text = stringResource(R.string.discovery_filled),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
