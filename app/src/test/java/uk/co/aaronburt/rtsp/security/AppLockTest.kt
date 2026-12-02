package uk.co.aaronburt.rtsp.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {
    private var now = 1_000L
    private fun lock(store: AppLockStore = InMemoryAppLockStore()) = AppLock(store) { now }

    @Test
    fun isOffAndUnlockedByDefault() {
        val lock = lock()
        assertFalse(lock.enabled.value)
        assertFalse(lock.locked.value)
    }

    @Test
    fun startsLockedWhenTurnedOn() {
        val lock = lock(InMemoryAppLockStore(enabled = true))
        assertTrue(lock.locked.value)
        lock.unlock()
        assertFalse(lock.locked.value)
    }

    @Test
    fun turningOnDoesNotLockStraightAway() {
        val lock = lock()
        lock.setEnabled(true)
        assertFalse(lock.locked.value)
    }

    @Test
    fun locksImmediatelyAfterLeavingTheApp() {
        val lock = lock(InMemoryAppLockStore(enabled = true)).apply { unlock() }
        lock.onBackground()
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun staysUnlockedWithinTheTimeout() {
        val lock = lock(InMemoryAppLockStore(enabled = true, timeout = AppLockTimeout.OneMinute)).apply { unlock() }
        lock.onBackground()
        now += 59_000
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun locksOnceTheTimeoutHasPassed() {
        val lock = lock(InMemoryAppLockStore(enabled = true, timeout = AppLockTimeout.OneMinute)).apply { unlock() }
        lock.onBackground()
        now += 60_000
        lock.onForeground()
        assertTrue(lock.locked.value)
    }

    @Test
    fun doesNotLockWhenOff() {
        val lock = lock()
        lock.onBackground()
        now += 10 * 60_000
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun theUnlockPromptDoesNotCountAsLeavingTheApp() {
        val lock = lock(InMemoryAppLockStore(enabled = true))
        lock.authenticating = true
        lock.onBackground()
        lock.authenticating = false
        lock.unlock()
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun comingBackWithoutLeavingDoesNotLock() {
        val lock = lock(InMemoryAppLockStore(enabled = true)).apply { unlock() }
        lock.onForeground()
        assertFalse(lock.locked.value)
    }

    @Test
    fun turningOffUnlocksAndSaves() {
        val store = InMemoryAppLockStore(enabled = true)
        val lock = lock(store)
        lock.setEnabled(false)
        assertFalse(lock.locked.value)
        assertFalse(store.enabled)
    }

    @Test
    fun timeoutIsSaved() {
        val store = InMemoryAppLockStore()
        lock(store).setTimeout(AppLockTimeout.FiveMinutes)
        assertEquals(AppLockTimeout.FiveMinutes, store.timeout)
        assertEquals(AppLockTimeout.FiveMinutes, lock(store).timeout.value)
    }
}
