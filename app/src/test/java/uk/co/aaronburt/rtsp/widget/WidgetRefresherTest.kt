package uk.co.aaronburt.rtsp.widget

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.snapshot.CaptureOutcome
import uk.co.aaronburt.rtsp.snapshot.Snapshot
import uk.co.aaronburt.rtsp.snapshot.SnapshotCapturer
import uk.co.aaronburt.rtsp.snapshot.SnapshotStore

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetRefresherTest {
    private class RecordingStore : SnapshotStore {
        val saved = mutableMapOf<String, ByteArray>()
        var failSaves = false
        override val snapshots: StateFlow<Map<String, Snapshot>> = MutableStateFlow(emptyMap())
        override fun save(cameraId: String, jpeg: ByteArray) {
            if (failSaves) error("disk full")
            saved[cameraId] = jpeg
        }
        override fun delete(cameraId: String) = Unit
    }

    private fun camera(id: String) = Camera(id = id, name = id, url = "rtsp://host/$id")

    private class Fixture(scope: TestScope, capturer: SnapshotCapturer, val store: RecordingStore = RecordingStore()) {
        val reports = mutableMapOf<String, Boolean>()
        val refresher = WidgetRefresher(
            capturer = capturer,
            store = store,
            report = { id, online -> reports[id] = online },
            cameraTimeoutMs = 25_000,
            io = StandardTestDispatcher(scope.testScheduler),
        )
    }

    @Test
    fun aCapturedFrameIsSavedAndTheCameraIsOnline() = runTest {
        val fixture = Fixture(this, { CaptureOutcome.Captured(byteArrayOf(1, 2, 3)) })
        fixture.refresher.refresh(listOf(camera("a")))
        assertEquals(listOf<Byte>(1, 2, 3), fixture.store.saved["a"]?.toList())
        assertEquals(mapOf("a" to true), fixture.reports)
    }

    @Test
    fun aCameraThatStreamsWithoutAFrameKeepsItsOldSnapshotButIsOnline() = runTest {
        val fixture = Fixture(this, { CaptureOutcome.Online })
        fixture.refresher.refresh(listOf(camera("a")))
        assertTrue(fixture.store.saved.isEmpty())
        assertEquals(mapOf("a" to true), fixture.reports)
    }

    @Test
    fun failuresAreRecordedAsOfflineAndNeverEscape() = runTest {
        val fixture = Fixture(this, { camera ->
            when (camera.id) {
                "down" -> CaptureOutcome.Offline("unreachable")
                "boom" -> throw IllegalStateException("decoder crashed")
                else -> CaptureOutcome.Online
            }
        })
        fixture.refresher.refresh(listOf(camera("down"), camera("boom"), camera("up")))
        assertEquals(mapOf("down" to false, "boom" to false, "up" to true), fixture.reports)
    }

    @Test
    fun aCaptureThatNeverFinishesTimesOutAsOfflineAndFreesItsPermit() = runTest {
        val fixture = Fixture(this, { camera -> if (camera.id == "stuck") awaitCancellation() else CaptureOutcome.Online })
        val refresher = WidgetRefresher(
            capturer = { camera -> if (camera.id == "stuck") awaitCancellation() else CaptureOutcome.Online },
            store = fixture.store,
            report = { id, online -> fixture.reports[id] = online },
            maxConcurrent = 1,
            cameraTimeoutMs = 25_000,
            io = StandardTestDispatcher(testScheduler),
        )
        refresher.refresh(listOf(camera("stuck"), camera("next")))
        assertEquals(mapOf("stuck" to false, "next" to true), fixture.reports)
        assertEquals(25_000L, testScheduler.currentTime)
    }

    @Test
    fun aFailedSaveDoesNotStopTheRunOrMarkTheCameraOffline() = runTest {
        val store = RecordingStore().apply { failSaves = true }
        val fixture = Fixture(this, { CaptureOutcome.Captured(byteArrayOf(1)) }, store)
        fixture.refresher.refresh(listOf(camera("a")))
        assertEquals(mapOf("a" to true), fixture.reports)
    }

    @Test
    fun noMoreThanTwoCamerasAreCapturedAtOnce() = runTest {
        var active = 0
        var peak = 0
        val fixture = Fixture(this, {
            active++
            peak = maxOf(peak, active)
            delay(1_000)
            active--
            CaptureOutcome.Online
        })
        fixture.refresher.refresh((1..5).map { camera("c$it") })
        assertEquals(2, peak)
        assertEquals(3_000L, testScheduler.currentTime)
        assertEquals(5, fixture.reports.size)
    }

    @Test
    fun anEmptyListDoesNothing() = runTest {
        val started = CompletableDeferred<Unit>()
        val fixture = Fixture(this, { started.complete(Unit); CaptureOutcome.Online })
        fixture.refresher.refresh(emptyList())
        assertTrue(!started.isCompleted)
        assertTrue(fixture.reports.isEmpty())
    }
}
