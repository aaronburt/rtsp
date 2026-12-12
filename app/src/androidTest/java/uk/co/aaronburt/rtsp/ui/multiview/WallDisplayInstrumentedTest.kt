package uk.co.aaronburt.rtsp.ui.multiview

import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewmodel.compose.viewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import uk.co.aaronburt.rtsp.MainActivity
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ui.cameras.CamerasViewModel
import uk.co.aaronburt.rtsp.data.FakeCameraRepository
import uk.co.aaronburt.rtsp.data.sampleCameras
import uk.co.aaronburt.rtsp.ui.live.PlayerSlot
import uk.co.aaronburt.rtsp.ui.theme.RtspTheme

class WallDisplayInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun keepsTheCurrentPageAndPlayersWhileHidingControlsAndKeepingTheScreenOn() {
        val cameras = sampleCameras().take(5)
        val repository = FakeCameraRepository(cameras)
        val showingMultiview = mutableStateOf(true)
        val opened = mutableListOf<String>()
        val playerMounts = mutableMapOf<String, Int>()
        val slot: PlayerSlot = { camera, _, _, _, _ ->
            DisposableEffect(camera.id) {
                playerMounts[camera.id] = (playerMounts[camera.id] ?: 0) + 1
                onDispose { }
            }
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                RtspTheme {
                    if (showingMultiview.value) {
                        MultiviewScreen(
                            viewModel = viewModel { CamerasViewModel(repository) },
                            playerSlot = slot,
                            onOpenCamera = { opened.add(it) },
                            onExit = { showingMultiview.value = false },
                            showClock = true,
                            useMainStream = false,
                            chosenCameraIds = cameras.map { it.id },
                        )
                    }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val pageOne = compose.activity.getString(R.string.multiview_next_page, 1, 2)
        val pageTwo = compose.activity.getString(R.string.multiview_next_page, 2, 2)
        val chooseCameras = compose.activity.getString(R.string.multiview_choose_cameras)
        val hallway = compose.onNodeWithContentDescription("Hallway")
        val enter = compose.onNodeWithText(compose.activity.getString(R.string.multiview_wall_display))
        val exit = compose.onNodeWithContentDescription(compose.activity.getString(R.string.multiview_exit_wall_display))

        compose.onNodeWithContentDescription(pageOne).performScrollTo().performClick()
        hallway.assertHasClickAction()
        compose.runOnIdle { assertFalse(keepsScreenOn()) }

        enter.performScrollTo().performClick()
        compose.onNodeWithContentDescription(chooseCameras).assertDoesNotExist()
        compose.onNodeWithContentDescription(pageTwo).assertDoesNotExist()
        hallway.assertHasNoClickAction().performTouchInput { click() }
        compose.runOnIdle {
            assertTrue(keepsScreenOn())
            assertTrue(opened.isEmpty())
        }

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithContentDescription(pageTwo).assertExists()
        hallway.assertHasClickAction()
        compose.runOnIdle { assertFalse(keepsScreenOn()) }

        enter.performScrollTo().performClick()
        exit.performClick()
        compose.onNodeWithContentDescription(chooseCameras).assertExists()
        compose.runOnIdle {
            assertFalse(keepsScreenOn())
            assertEquals(1, playerMounts.getValue("hallway"))
        }

        enter.performScrollTo().performClick()
        compose.runOnIdle { showingMultiview.value = false }
        exit.assertDoesNotExist()
        compose.runOnIdle { assertFalse(keepsScreenOn()) }
    }

    private fun keepsScreenOn(): Boolean =
        (compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
}
