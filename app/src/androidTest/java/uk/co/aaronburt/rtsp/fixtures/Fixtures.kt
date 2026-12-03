package uk.co.aaronburt.rtsp.fixtures

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

/**
 * The local test servers from tools/rtsp-fixtures (see docs/TESTING.md). Tests that need them skip
 * unless the run passes `rtspTestHost`, and the fake ONVIF camera and XMEye recorder also need
 * `fakeDevices=true`, so a run against the RTSP servers alone still passes.
 */
object Fixtures {
    private val arguments get() = InstrumentationRegistry.getArguments()

    /** The address of the machine running the fixtures; 10.0.2.2 from the emulator. */
    val host: String get() = arguments.getString("rtspTestHost")!!

    const val USERNAME = "viewer"
    const val PASSWORD = "streamtest"

    const val ONVIF_PORT = 8080
    const val WS_DISCOVERY_PORT = 3702
    val onvifDeviceUrl: String get() = "http://$host:$ONVIF_PORT/onvif/device_service"

    const val XMEYE_PORT = 34567
    const val XMEYE_USERNAME = "admin"
    const val XMEYE_PASSWORD = "streamtest"

    fun assumeFakeDevices() {
        assumeTrue(
            "Requires the fake devices from tools/rtsp-fixtures",
            arguments.containsKey("rtspTestHost") && arguments.getString("fakeDevices") == "true",
        )
    }
}
