package uk.co.aaronburt.rtsp.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UndoableDeleteRepositoryTest {
    private val a = Camera(id = "a", name = "A", url = "rtsp://h/a")
    private val b = Camera(id = "b", name = "B", url = "rtsp://h/b")

    private fun TestScope.repository(inner: CameraRepository) = UndoableDeleteRepository(
        inner,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        undoWindowMs = 1_000,
    )

    @Test
    fun deletedCameraDisappearsAtOnceButStaysStoredUntilTheWindowEnds() = runTest {
        val inner = FakeCameraRepository(listOf(a, b))
        val repository = repository(inner)
        repository.delete("a")
        assertEquals(listOf("b"), repository.cameras.value.map { it.id })
        assertNull(repository.get("a"))
        assertNotNull(inner.get("a"))
        assertEquals("a", repository.lastDeleted.value?.id)
        advanceTimeBy(1_001)
        assertNull(inner.get("a"))
        assertNull(repository.lastDeleted.value)
    }

    @Test
    fun undoBringsTheCameraBackInItsPlace() = runTest {
        val inner = FakeCameraRepository(listOf(a, b))
        val repository = repository(inner)
        repository.delete("a")
        repository.undo("a")
        advanceTimeBy(2_000)
        assertEquals(listOf("a", "b"), repository.cameras.value.map { it.id })
        assertNotNull(inner.get("a"))
        assertNull(repository.lastDeleted.value)
    }

    @Test
    fun commitDeletesStraightAway() = runTest {
        val inner = FakeCameraRepository(listOf(a, b))
        val repository = repository(inner)
        repository.delete("a")
        repository.commit("a")
        assertNull(inner.get("a"))
        assertEquals(listOf("b"), repository.cameras.value.map { it.id })
    }

    @Test
    fun deletingAMissingCameraDoesNothing() = runTest {
        val repository = repository(FakeCameraRepository(listOf(a)))
        repository.delete("zzz")
        assertNull(repository.lastDeleted.value)
        assertEquals(listOf("a"), repository.cameras.value.map { it.id })
    }
}
