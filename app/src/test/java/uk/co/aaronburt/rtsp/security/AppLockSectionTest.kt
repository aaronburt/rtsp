package uk.co.aaronburt.rtsp.security

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uk.co.aaronburt.rtsp.ui.theme.RtspTheme

@RunWith(RobolectricTestRunner::class)
class AppLockSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakeAuthenticator(var available: Boolean, var approve: Boolean) : DeviceAuthenticator {
        val titles = mutableListOf<String>()
        override fun isAvailable() = available
        override fun authenticate(title: String, onSuccess: () -> Unit) {
            titles += title
            if (approve) onSuccess()
        }
    }

    private fun show(lock: AppLock, authenticator: DeviceAuthenticator) {
        compose.setContent {
            RtspTheme {
                CompositionLocalProvider(LocalDeviceAuthenticator provides authenticator) {
                    AppLockSection(appLock = lock)
                }
            }
        }
    }

    @Test
    fun turningOnAsksToUnlockFirst() {
        val lock = AppLock(InMemoryAppLockStore()) { 0L }
        val authenticator = FakeAuthenticator(available = true, approve = true)
        show(lock, authenticator)
        compose.onNodeWithText("App lock").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Turn on app lock"), authenticator.titles)
        assertTrue(lock.enabled.value)
        compose.onNodeWithText("Lock after leaving the app").assertIsDisplayed()
    }

    @Test
    fun staysOffIfTheUnlockIsCancelled() {
        val lock = AppLock(InMemoryAppLockStore()) { 0L }
        show(lock, FakeAuthenticator(available = true, approve = false))
        compose.onNodeWithText("App lock").performClick()
        compose.waitForIdle()
        assertFalse(lock.enabled.value)
    }

    @Test
    fun turningOffAlsoAsksToUnlock() {
        val lock = AppLock(InMemoryAppLockStore(enabled = true)) { 0L }
        val authenticator = FakeAuthenticator(available = true, approve = false)
        show(lock, authenticator)
        compose.onNodeWithText("App lock").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Turn off app lock"), authenticator.titles)
        assertTrue(lock.enabled.value)
    }

    @Test
    fun explainsThatAScreenLockIsNeeded() {
        val lock = AppLock(InMemoryAppLockStore()) { 0L }
        show(lock, FakeAuthenticator(available = false, approve = true))
        compose.onNodeWithText("App lock").performClick()
        compose.waitForIdle()
        assertFalse(lock.enabled.value)
        compose.onNodeWithText("Set a screen lock", substring = true).assertIsDisplayed()
    }
}
