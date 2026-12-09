package uk.co.aaronburt.rtsp.recording

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/**
 * An [Intent.ACTION_SEND] for a saved recording, to hand to the system share sheet. The URI is the
 * recording's own (FileProvider for app storage, or the picked folder's document), so no copy is made;
 * the read grant goes with both the stream extra and the clip data, which the share sheet's preview needs.
 */
fun recordingShareIntent(uri: Uri, title: String): Intent = Intent(Intent.ACTION_SEND).apply {
    type = "video/mp4"
    putExtra(Intent.EXTRA_STREAM, uri)
    putExtra(Intent.EXTRA_TITLE, title)
    clipData = ClipData.newRawUri(title, uri)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
