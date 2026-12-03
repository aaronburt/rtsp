package uk.co.aaronburt.rtsp.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.recording.DocumentTreeRecordingStore
import uk.co.aaronburt.rtsp.recording.RecordingFolder
import uk.co.aaronburt.rtsp.recording.RecordingFolderSettings

/** Shows where recordings are saved and lets the person pick a folder through the system file picker. */
@Composable
fun RecordingFolderRow(folders: RecordingFolderSettings, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folder by folders.folder.collectAsStateWithLifecycle()
    val pickFailed = stringResource(R.string.recording_folder_pick_failed)

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        scope.launch(Dispatchers.IO) { folders.refreshFolder() }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val previous = (folders.folder.value as? RecordingFolder.Picked)?.uri
                    context.contentResolver.takePersistableUriPermission(tree, DocumentTreeRecordingStore.PERMISSION_FLAGS)
                    folders.useFolder(tree)
                    if (previous != null && previous != tree) releaseAccess(context, previous)
                    true
                } catch (_: SecurityException) {
                    false
                }
            }
            if (!ok) Toast.makeText(context, pickFailed, Toast.LENGTH_LONG).show()
        }
    }
    val openPicker = {
        try {
            pick.launch((folder as? RecordingFolder.Picked)?.uri)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, pickFailed, Toast.LENGTH_LONG).show()
        }
    }

    Column(
        modifier = modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text = stringResource(R.string.recording_folder_title), style = MaterialTheme.typography.bodyLarge)
        val current = folder
        val (summary, problem) = when (current) {
            RecordingFolder.AppStorage -> stringResource(R.string.recording_folder_app_storage) to false
            is RecordingFolder.Picked -> {
                val name = current.name ?: stringResource(R.string.recording_folder_unknown)
                if (current.accessible) {
                    stringResource(R.string.recording_folder_picked, name) to false
                } else {
                    stringResource(R.string.recording_folder_lost, name) to true
                }
            }
        }
        Text(
            text = summary,
            style = MaterialTheme.typography.bodySmall,
            color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = openPicker) {
                Text(
                    stringResource(
                        if (current is RecordingFolder.Picked && !current.accessible) {
                            R.string.recording_folder_choose_again
                        } else {
                            R.string.recording_folder_choose
                        },
                    ),
                )
            }
            if (current is RecordingFolder.Picked) {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        folders.useAppStorage()
                        releaseAccess(context, current.uri)
                    }
                }) { Text(stringResource(R.string.recording_folder_use_app_storage)) }
            }
        }
    }
}

private fun releaseAccess(context: Context, tree: Uri) {
    try {
        context.contentResolver.releasePersistableUriPermission(tree, DocumentTreeRecordingStore.PERMISSION_FLAGS)
    } catch (_: SecurityException) {
        // Access was already gone.
    }
}
