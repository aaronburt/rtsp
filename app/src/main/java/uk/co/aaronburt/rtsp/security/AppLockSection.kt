package uk.co.aaronburt.rtsp.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ui.components.SegmentedToggle
import uk.co.aaronburt.rtsp.ui.components.SettingsSection
import uk.co.aaronburt.rtsp.ui.components.SwitchRow

@Composable
fun AppLockSection(appLock: AppLock, modifier: Modifier = Modifier) {
    val enabled by appLock.enabled.collectAsStateWithLifecycle()
    val timeout by appLock.timeout.collectAsStateWithLifecycle()
    val authenticator = LocalDeviceAuthenticator.current
    var needsScreenLock by rememberSaveable { mutableStateOf(false) }
    val turnOnTitle = stringResource(R.string.app_lock_confirm_on)
    val turnOffTitle = stringResource(R.string.app_lock_confirm_off)

    SettingsSection(title = stringResource(R.string.settings_privacy_title), modifier = modifier) {
        SwitchRow(
            title = stringResource(R.string.settings_app_lock_title),
            subtitle = stringResource(R.string.settings_app_lock_subtitle),
            checked = enabled,
            onCheckedChange = { turnOn ->
                if (!authenticator.isAvailable()) {
                    // With no screen lock there is nothing to check, so the lock cannot be turned on.
                    needsScreenLock = turnOn
                    if (!turnOn) appLock.setEnabled(false)
                } else {
                    needsScreenLock = false
                    // Turning it off asks too, so someone handed the unlocked app cannot remove the lock.
                    authenticator.authenticate(if (turnOn) turnOnTitle else turnOffTitle) {
                        appLock.setEnabled(turnOn)
                    }
                }
            },
        )
        if (needsScreenLock) {
            Text(
                text = stringResource(R.string.app_lock_needs_screen_lock),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
        if (enabled) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.app_lock_timeout_title), style = MaterialTheme.typography.labelMedium)
                SegmentedToggle(
                    options = AppLockTimeout.entries,
                    selected = timeout,
                    label = {
                        stringResource(
                            when (it) {
                                AppLockTimeout.Immediately -> R.string.app_lock_timeout_immediately
                                AppLockTimeout.OneMinute -> R.string.app_lock_timeout_one_minute
                                AppLockTimeout.FiveMinutes -> R.string.app_lock_timeout_five_minutes
                            },
                        )
                    },
                    onSelect = appLock::setTimeout,
                )
            }
        }
    }
}
