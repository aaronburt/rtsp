package uk.co.aaronburt.rtsp.ui.settings

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.diagnostics.AppLog
import uk.co.aaronburt.rtsp.diagnostics.LogExport
import uk.co.aaronburt.rtsp.ui.components.SettingsSection

/** View, share and clear the app's own log, for working out what went wrong from the app's point of view. */
@Composable
fun DiagnosticsSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var viewing by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    val shareFailed = stringResource(R.string.diagnostics_share_failed)
    val cleared = stringResource(R.string.diagnostics_cleared)
    val shareTitle = stringResource(R.string.diagnostics_share)

    SettingsSection(title = stringResource(R.string.settings_diagnostics_title), modifier = modifier) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.diagnostics_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    lines = AppLog.buffer.snapshot()
                    viewing = true
                }) { Text(stringResource(R.string.diagnostics_view)) }
                OutlinedButton(onClick = {
                    try {
                        AppLog.buffer.flush()
                        context.startActivity(LogExport.shareIntent(context, shareTitle))
                    } catch (e: Exception) {
                        if (e !is ActivityNotFoundException) AppLog.w("Diagnostics", "Sharing the log failed", e)
                        Toast.makeText(context, shareFailed, Toast.LENGTH_LONG).show()
                    }
                }) { Text(stringResource(R.string.diagnostics_share)) }
                TextButton(onClick = {
                    AppLog.buffer.clear()
                    Toast.makeText(context, cleared, Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.diagnostics_clear)) }
            }
        }
    }

    if (viewing) {
        AlertDialog(
            onDismissRequest = { viewing = false },
            confirmButton = { TextButton(onClick = { viewing = false }) { Text(stringResource(R.string.diagnostics_close)) } },
            title = { Text(stringResource(R.string.diagnostics_view_title, lines.size)) },
            text = {
                // Newest at the top, since the latest events are what someone is chasing.
                Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        text = if (lines.isEmpty()) stringResource(R.string.diagnostics_empty) else lines.asReversed().joinToString("\n"),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                    )
                }
            },
        )
    }
}
