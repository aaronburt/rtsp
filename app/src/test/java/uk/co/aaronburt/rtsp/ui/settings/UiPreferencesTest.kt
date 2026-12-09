package uk.co.aaronburt.rtsp.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.rtsp.ui.Routes
import uk.co.aaronburt.rtsp.ui.LastView
import uk.co.aaronburt.rtsp.ui.cameraIdOf
import uk.co.aaronburt.rtsp.ui.lastViewOf

class UiPreferencesTest {
    @Test
    fun defaultsKeepTheDarkThemeAndUseSubStreamOnMobileData() {
        val prefs = InMemoryUiPreferences()
        assertEquals(ThemeMode.Dark, prefs.themeMode.value)
        assertTrue(prefs.subStreamOnMobileData.value)
        assertFalse(prefs.resumeLastView.value)
        assertTrue(prefs.stampSnapshots.value)
    }

    @Test
    fun liveAndMultiviewAreRememberedAndTheListClearsIt() {
        assertEquals(LastView("live/cam"), lastViewOf(Routes.Live, "cam"))
        assertEquals(LastView(Routes.Multiview), lastViewOf(Routes.Multiview, null))
        assertEquals(LastView(null), lastViewOf(Routes.Cameras, null))
        assertEquals(LastView(null), lastViewOf(Routes.Settings, null))
    }

    @Test
    fun formAndPlaybackLeaveTheRememberedCameraAlone() {
        assertNull(lastViewOf(Routes.Edit, "cam"))
        assertNull(lastViewOf(Routes.Playback, "cam"))
    }

    @Test
    fun cameraIdComesFromALiveRoute() {
        assertEquals("cam", cameraIdOf("live/cam"))
        assertNull(cameraIdOf(Routes.Multiview))
        assertNull(cameraIdOf("live/"))
    }
}
