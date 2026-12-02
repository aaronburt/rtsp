package uk.co.aaronburt.rtsp.widget

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetUpdateObserverTest {
    private fun signature(version: Long) =
        WidgetSignature(listOf(TileSignature("a", "a", false, WidgetStatus.Online, version)))

    @Test
    fun theStateTheWidgetWasDrawnFromDoesNotTriggerAPush() = runTest {
        val signatures = MutableStateFlow(signature(0))
        var pushes = 0
        val job = WidgetUpdateObserver(signatures, UpdateThrottle(60_000), { testScheduler.currentTime }) { pushes++ }.start(this)
        runCurrent()
        assertEquals(0, pushes)
        job.cancel()
    }

    @Test
    fun theFirstChangePushesStraightAway() = runTest {
        val signatures = MutableStateFlow(signature(0))
        var pushes = 0
        val job = WidgetUpdateObserver(signatures, UpdateThrottle(60_000), { testScheduler.currentTime }) { pushes++ }.start(this)
        runCurrent()
        signatures.value = signature(1)
        runCurrent()
        assertEquals(1, pushes)
        job.cancel()
    }

    @Test
    fun aBurstOfChangesBecomesOnePushAtTheEndOfTheInterval() = runTest {
        val signatures = MutableStateFlow(signature(0))
        val pushTimes = mutableListOf<Long>()
        val job = WidgetUpdateObserver(signatures, UpdateThrottle(60_000), { testScheduler.currentTime }) {
            pushTimes += testScheduler.currentTime
        }.start(this)
        runCurrent()
        signatures.value = signature(1)
        runCurrent()

        // New previews arriving every 10 seconds, as the camera list stores them.
        for (version in 2L..5L) {
            advanceTimeBy(10_000)
            signatures.value = signature(version)
            runCurrent()
        }
        assertEquals(listOf(0L), pushTimes)

        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf(0L, 60_000L), pushTimes)
        job.cancel()
    }

    @Test
    fun anUnchangedSignatureNeverPushes() = runTest {
        val signatures = MutableStateFlow(signature(0))
        var pushes = 0
        val job = WidgetUpdateObserver(signatures, UpdateThrottle(60_000), { testScheduler.currentTime }) { pushes++ }.start(this)
        runCurrent()
        signatures.value = signature(0)
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(0, pushes)
        job.cancel()
    }
}
