package uk.co.aaronburt.rtsp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Slider
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ui.components.SettingsSection
import uk.co.aaronburt.rtsp.ui.components.SwitchRow
import uk.co.aaronburt.rtsp.ui.components.SegmentedToggle
import uk.co.aaronburt.rtsp.data.Transport
import uk.co.aaronburt.rtsp.data.CameraRepository
import uk.co.aaronburt.rtsp.recording.RecordingFolderSettings
import uk.co.aaronburt.rtsp.recording.RecordingRetention
import uk.co.aaronburt.rtsp.alerts.OfflineAlerts
import kotlin.math.roundToInt
import uk.co.aaronburt.rtsp.update.UpdateSettingsSection
import uk.co.aaronburt.rtsp.sharing.CameraBackupSection
import uk.co.aaronburt.rtsp.security.AppLock
import uk.co.aaronburt.rtsp.security.AppLockSection
import uk.co.aaronburt.rtsp.ui.live.LocalPictureInPicture
import uk.co.aaronburt.rtsp.widget.WidgetPreferences
import uk.co.aaronburt.rtsp.widget.WidgetScheduler

@Composable
fun SettingsScreen(
    preferences: DisplayPreferences,
    uiPreferences: UiPreferences,
    streamDefaults: StreamDefaultsPreferences,
    cameraRepository: CameraRepository,
    appLock: AppLock,
    modifier: Modifier = Modifier,
    recordingFolders: RecordingFolderSettings? = null,
    recordingRetention: RecordingRetention? = null,
    offlineAlerts: OfflineAlerts? = null,
) {
    val showClock by preferences.showClock.collectAsStateWithLifecycle()
    val allowRecording by preferences.allowRecording.collectAsStateWithLifecycle()
    val pinchToZoom by preferences.pinchToZoom.collectAsStateWithLifecycle()
    val multiviewMainStream by preferences.multiviewMainStream.collectAsStateWithLifecycle()
    val defaults by streamDefaults.defaults.collectAsStateWithLifecycle()
    val refreshPreviews by preferences.refreshPreviews.collectAsStateWithLifecycle()
    val subStreamOnMobileData by uiPreferences.subStreamOnMobileData.collectAsStateWithLifecycle()
    val stampSnapshots by uiPreferences.stampSnapshots.collectAsStateWithLifecycle()
    val autoPictureInPicture by preferences.autoPictureInPicture.collectAsStateWithLifecycle()
    val pictureInPictureSupported = LocalPictureInPicture.current.supported
    val latencyLabel = stringResource(R.string.field_latency)
    val context = LocalContext.current.applicationContext
    val widgetPreferences = remember { WidgetPreferences.create(context) }
    var widgetUnmeteredOnly by remember { mutableStateOf(widgetPreferences.unmeteredOnly) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(text = stringResource(R.string.nav_settings), style = MaterialTheme.typography.headlineMedium)
        AppearanceSection(preferences = uiPreferences)
        AppLockSection(appLock = appLock)
        AppIconSection()
        CameraBackupSection(repository = cameraRepository)
        SettingsSection(title = stringResource(R.string.settings_previews_title)) {
            SwitchRow(
                title = stringResource(R.string.settings_refresh_previews_title),
                subtitle = stringResource(R.string.settings_refresh_previews_subtitle),
                checked = refreshPreviews,
                onCheckedChange = preferences::setRefreshPreviews,
            )
        }
        if (offlineAlerts != null) OfflineAlertsSection(alerts = offlineAlerts)
        SettingsSection(title = stringResource(R.string.settings_widget_title)) {
            SwitchRow(
                title = stringResource(R.string.settings_widget_unmetered_title),
                subtitle = stringResource(R.string.settings_widget_unmetered_subtitle),
                checked = widgetUnmeteredOnly,
                onCheckedChange = {
                    widgetUnmeteredOnly = it
                    widgetPreferences.unmeteredOnly = it
                    WidgetScheduler.onNetworkSettingChanged(context)
                },
            )
        }
        SettingsSection(title = stringResource(R.string.settings_stream_defaults)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.stream_defaults_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.field_transport), style = MaterialTheme.typography.labelMedium)
                SegmentedToggle(
                    options = Transport.entries,
                    selected = defaults.transport,
                    label = { stringResource(when (it) {
                        Transport.Auto -> R.string.transport_auto
                        Transport.Tcp -> R.string.transport_tcp
                        Transport.Udp -> R.string.transport_udp
                    }) },
                    onSelect = streamDefaults::setTransport,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.field_latency), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.latency_ms, defaults.latencyMs))
                }
                Slider(
                    modifier = Modifier.semantics { contentDescription = latencyLabel },
                    value = defaults.latencyMs.toFloat(),
                    onValueChange = { streamDefaults.setLatency((it / 50).roundToInt() * 50) },
                    valueRange = 0f..2000f,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SwitchRow(
                title = stringResource(R.string.field_muted),
                subtitle = stringResource(R.string.stream_default_muted_hint),
                checked = defaults.startMuted,
                onCheckedChange = streamDefaults::setStartMuted,
            )
        }
        SettingsSection(title = stringResource(R.string.settings_recording_title)) {
            SwitchRow(
                title = stringResource(R.string.settings_allow_recording_title),
                subtitle = stringResource(R.string.settings_allow_recording_subtitle),
                checked = allowRecording,
                onCheckedChange = preferences::setAllowRecording,
            )
            if (allowRecording && recordingFolders != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                RecordingFolderRow(folders = recordingFolders)
            }
            if (allowRecording && recordingRetention != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                RecordingRetentionRow(retention = recordingRetention)
            }
        }
        SettingsSection(title = stringResource(R.string.settings_live_title)) {
            SwitchRow(
                title = stringResource(R.string.settings_multiview_main_stream_title),
                subtitle = stringResource(R.string.settings_multiview_main_stream_subtitle),
                checked = multiviewMainStream,
                onCheckedChange = preferences::setMultiviewMainStream,
            )
            SwitchRow(
                title = stringResource(R.string.settings_pinch_to_zoom_title),
                subtitle = stringResource(R.string.settings_pinch_to_zoom_subtitle),
                checked = pinchToZoom,
                onCheckedChange = preferences::setPinchToZoom,
            )
            if (pictureInPictureSupported) {
                SwitchRow(
                    title = stringResource(R.string.settings_auto_pip_title),
                    subtitle = stringResource(R.string.settings_auto_pip_subtitle),
                    checked = autoPictureInPicture,
                    onCheckedChange = preferences::setAutoPictureInPicture,
                )
            }
            SwitchRow(
                title = stringResource(R.string.settings_show_clock_title),
                subtitle = stringResource(R.string.settings_show_clock_subtitle),
                checked = showClock,
                onCheckedChange = preferences::setShowClock,
            )
            SwitchRow(
                title = stringResource(R.string.settings_sub_on_mobile_title),
                subtitle = stringResource(R.string.settings_sub_on_mobile_subtitle),
                checked = subStreamOnMobileData,
                onCheckedChange = uiPreferences::setSubStreamOnMobileData,
            )
            SwitchRow(
                title = stringResource(R.string.settings_stamp_snapshots_title),
                subtitle = stringResource(R.string.settings_stamp_snapshots_subtitle),
                checked = stampSnapshots,
                onCheckedChange = uiPreferences::setStampSnapshots,
            )
        }
        DiagnosticsSection()
        UpdateSettingsSection()
    }
}
