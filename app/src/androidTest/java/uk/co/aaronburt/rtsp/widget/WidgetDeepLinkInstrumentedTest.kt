package uk.co.aaronburt.rtsp.widget

import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import uk.co.aaronburt.rtsp.MainActivity
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.RtspApplication
import uk.co.aaronburt.rtsp.data.Camera

/** Taps on a widget tile arrive as an intent for MainActivity; the camera's live view must open. */
class WidgetDeepLinkInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = (context.applicationContext as RtspApplication).container.cameraRepository
    private val firstId = "widget-test-${UUID.randomUUID()}"
    private val secondId = "widget-test-${UUID.randomUUID()}"

    @Before
    fun saveCameras() {
        repository.save(Camera(id = firstId, name = "Widget Test Alpha", url = "rtsp://127.0.0.1:9/alpha"))
        repository.save(Camera(id = secondId, name = "Widget Test Bravo", url = "rtsp://127.0.0.1:9/bravo"))
    }

    @After
    fun deleteCameras() {
        repository.delete(firstId)
        repository.delete(secondId)
    }

    // The bottom bar only exists on the top-level screens, so its absence means a detail screen is showing.
    private fun waitForLiveView(name: String) {
        val settings = context.getString(R.string.nav_settings)
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithText(settings).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(name).assertExists()
    }

    @Test
    fun launchingFromTheWidgetOpensTheLiveView() {
        ActivityScenario.launch<MainActivity>(openCameraIntent(context, firstId)).use {
            waitForLiveView("Widget Test Alpha")
        }
    }

    @Test
    fun aTapWhileTheAppIsOpenSwitchesToTheOtherCamera() {
        ActivityScenario.launch<MainActivity>(openCameraIntent(context, firstId)).use { scenario ->
            waitForLiveView("Widget Test Alpha")
            scenario.onActivity { it.startActivity(openCameraIntent(context, secondId)) }
            waitForLiveView("Widget Test Bravo")
            // Tapping the first camera again switches back. It also leaves the activity holding the intent
            // the scenario launched with: ActivityScenario stops tracking an activity whose intent no longer
            // matches its own, and closing it would then wait forever for DESTROYED.
            scenario.onActivity { it.startActivity(openCameraIntent(context, firstId)) }
            waitForLiveView("Widget Test Alpha")
        }
    }
}
