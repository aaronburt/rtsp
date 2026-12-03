package uk.co.aaronburt.rtsp.recording

import android.app.Application
import java.io.File
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FileRecordingStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val startedAt = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 2, 14, 3, 7) }.timeInMillis

    @Test
    fun aRecordingIsOnlyListedOnceCommitted() {
        val store = FileRecordingStore(File(folder.root, "recordings"))
        val pending = store.create("Front door", startedAt)
        pending.open().use { it.write(byteArrayOf(1, 2, 3)) }
        assertTrue(store.list().isEmpty())

        store.commit(pending)
        val recording = store.list().single()
        assertEquals("Front door_20261202_140307.mp4", recording.id)
        assertEquals("Front door", recording.title)
        assertEquals(3L, recording.sizeBytes)
        assertNotNull(store.uri(recording.id))
    }

    @Test
    fun aDiscardedRecordingLeavesNothingBehind() {
        val directory = File(folder.root, "recordings")
        val store = FileRecordingStore(directory)
        val pending = store.create("Garage", startedAt)
        pending.open().use { it.write(1) }
        store.discard(pending)
        assertTrue(directory.listFiles().isNullOrEmpty())
    }

    @Test
    fun recordingsStartedInTheSameSecondGetDistinctNames() {
        val store = FileRecordingStore(File(folder.root, "recordings"))
        repeat(2) { store.commit(store.create("Drive", startedAt).also { p -> p.open().close() }) }
        assertEquals(
            setOf("Drive_20261202_140307.mp4", "Drive_20261202_140307-1.mp4"),
            store.list().map { it.id }.toSet(),
        )
        assertEquals(setOf("Drive"), store.list().map { it.title }.toSet())
    }

    @Test
    fun onlyTheAppsOwnFileNamesCountAsRecordings() {
        assertTrue(isRecordingName("Front door_20261202_140307.mp4"))
        assertTrue(isRecordingName("Front door_20261202_140307-2.mp4"))
        assertFalse(isRecordingName("holiday.mp4"))
        assertFalse(isRecordingName("Front door_20261202_140307.mp4.part"))
    }
}
