package uk.co.aaronburt.rtsp.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.alerts.OfflineAlerts
import uk.co.aaronburt.rtsp.ui.components.SettingsSection
import uk.co.aaronburt.rtsp.ui.components.SwitchRow

/** Turns offline alerts on. On Android 13 and later that asks for notification permission first. */
@Composable
fun OfflineAlertsSection(alerts: OfflineAlerts, modifier: Modifier = Modifier) {
    val enabled by alerts.enabled.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Alerts stay on even if permission is refused, so they start working once it is granted in system settings.
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        alerts.setEnabled(true)
    }
    SettingsSection(title = stringResource(R.string.settings_alerts_title), modifier = modifier) {
        SwitchRow(
            title = stringResource(R.string.settings_offline_alerts_title),
            subtitle = stringResource(R.string.settings_offline_alerts_subtitle),
            checked = enabled,
            onCheckedChange = { turnOn ->
                val needsPermission = turnOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                if (needsPermission) askPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else alerts.setEnabled(turnOn)
            },
        )
    }
}
