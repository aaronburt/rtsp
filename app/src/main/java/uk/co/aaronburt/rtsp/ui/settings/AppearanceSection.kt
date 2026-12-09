package uk.co.aaronburt.rtsp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ui.components.SegmentedToggle
import uk.co.aaronburt.rtsp.ui.components.SettingsSection
import uk.co.aaronburt.rtsp.ui.components.SwitchRow

/** Theme and which screen the app opens on. */
@Composable
fun AppearanceSection(preferences: UiPreferences, modifier: Modifier = Modifier) {
    val themeMode by preferences.themeMode.collectAsStateWithLifecycle()
    val resumeLastView by preferences.resumeLastView.collectAsStateWithLifecycle()
    SettingsSection(title = stringResource(R.string.settings_appearance_title), modifier = modifier) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.settings_theme_title), style = MaterialTheme.typography.bodyLarge)
            SegmentedToggle(
                options = ThemeMode.entries,
                selected = themeMode,
                label = {
                    stringResource(
                        when (it) {
                            ThemeMode.System -> R.string.theme_system
                            ThemeMode.Light -> R.string.theme_light
                            ThemeMode.Dark -> R.string.theme_dark
                        },
                    )
                },
                onSelect = preferences::setThemeMode,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SwitchRow(
            title = stringResource(R.string.settings_resume_title),
            subtitle = stringResource(R.string.settings_resume_subtitle),
            checked = resumeLastView,
            onCheckedChange = preferences::setResumeLastView,
        )
    }
}
