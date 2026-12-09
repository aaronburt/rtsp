package uk.co.aaronburt.rtsp.recording

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class RecordingShareTest {
    private val uri = Uri.parse("content://uk.co.aaronburt.rtsp.recordings/recordings/Front%20door.mp4")

    @Test
    fun sharesTheRecordingAsAnMp4WithAReadGrant() {
        val intent = recordingShareIntent(uri, "Front door")

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("video/mp4", intent.type)
        assertEquals(uri, IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("Front door", intent.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }
}
