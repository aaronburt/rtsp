package uk.co.aaronburt.rtsp.recording

import android.net.Uri
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingRetentionTest {
    private val day = TimeUnit.DAYS.toMillis(1)
    private val gb = 1024L * 1024L * 1024L
    private val now = 100 * day

    private fun rec(id: String, ageDays: Long, sizeGb: Long = 1) =
        Recording(id, id, modifiedMs = now - ageDays * day, sizeBytes = sizeGb * gb)

    @Test
    fun deletesNothingWhenTheLimitsAreOff() {
        val all = listOf(rec("a", 400, 100), rec("b", 1, 100))
        assertTrue(recordingsToDelete(all, RetentionPolicy(), now).isEmpty())
    }

    @Test
    fun deletesRecordingsOlderThanTheAgeLimit() {
        val all = listOf(rec("new", 1), rec("mid", 6), rec("old", 8), rec("older", 40))
        val doomed = recordingsToDelete(all, RetentionPolicy(age = RecordingAgeLimit.Week), now)
        assertEquals(listOf("older", "old"), doomed.map { it.id })
    }

    @Test
    fun deletesTheOldestUntilTheRestFitsTheSizeLimit() {
        val all = listOf(rec("a", 0, 2), rec("b", 1, 2), rec("c", 2, 2), rec("d", 3, 2))
        val doomed = recordingsToDelete(all, RetentionPolicy(size = RecordingSizeLimit.Gb5), now)
        assertEquals(listOf("d", "c"), doomed.map { it.id })
    }

    @Test
    fun alwaysKeepsTheNewestRecording() {
        val all = listOf(rec("huge", 0, 30), rec("old", 30, 1))
        val doomed = recordingsToDelete(all, RetentionPolicy(size = RecordingSizeLimit.Gb5, age = RecordingAgeLimit.Week), now)
        assertEquals(listOf("old"), doomed.map { it.id })
        assertTrue(recordingsToDelete(listOf(rec("only", 365, 99)), RetentionPolicy(RecordingSizeLimit.Gb5, RecordingAgeLimit.Week), now).isEmpty())
    }

    @Test
    fun agedOutRecordingsCountTowardsFreeingSpace() {
        val all = listOf(rec("a", 0, 3), rec("b", 1, 3), rec("old", 10, 3))
        val doomed = recordingsToDelete(all, RetentionPolicy(RecordingSizeLimit.Gb5, RecordingAgeLimit.Week), now)
        // Dropping "old" for its age still leaves 6 GB, so "b" goes as well.
        assertEquals(listOf("old", "b"), doomed.map { it.id })
    }

    @Test
    fun pruneDeletesFromTheStoreAndSavesThePolicy() = runTest {
        val store = ListStore(mutableListOf(rec("a", 0), rec("b", 10), rec("c", 20)))
        val settings = InMemoryRetentionStore()
        val retention = RecordingRetention(store, settings, TestScope(testScheduler), clock = { now })

        retention.setAgeLimit(RecordingAgeLimit.Week)
        testScheduler.advanceUntilIdle()

        assertEquals(RecordingAgeLimit.Week, settings.policy.age)
        assertEquals(listOf("a"), store.items.map { it.id })
    }

    @Test
    fun pruningStoreAsksForAPruneAfterEachSave() {
        var prunes = 0
        val store = PruningRecordingStore(ListStore(mutableListOf()), afterCommit = { prunes++ })
        store.commit(FakePending("x"))
        assertEquals(1, prunes)
    }

    private class ListStore(val items: MutableList<Recording>) : RecordingStore {
        override fun list(): List<Recording> = items.toList()
        override fun uri(id: String): Uri? = null
        override fun delete(id: String): Boolean = items.removeAll { it.id == id }
        override fun create(title: String, startedAtMs: Long): PendingRecording = FakePending(title)
        override fun commit(pending: PendingRecording) = Unit
        override fun discard(pending: PendingRecording) = Unit
    }
}
