package uk.co.aaronburt.rtsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenCameraTest {
    private val token = "secret"

    private fun parse(action: String? = OpenCamera.ACTION, id: String? = "front-door", sent: String? = token) =
        OpenCamera.cameraIdFrom(action, id, sent, expectedToken = token)

    @Test
    fun anOpenCameraIntentYieldsItsCameraId() {
        assertEquals("front-door", parse())
    }

    @Test
    fun theIdIsTrimmed() {
        assertEquals("garage", parse(id = "  garage "))
    }

    @Test
    fun otherIntentsAreIgnored() {
        assertNull(parse(action = "android.intent.action.MAIN"))
        assertNull(parse(action = null))
    }

    @Test
    fun aMissingOrBlankIdIsIgnored() {
        assertNull(parse(id = null))
        assertNull(parse(id = ""))
        assertNull(parse(id = "   "))
    }

    @Test
    fun anIntentWithoutTheWidgetsTokenIsIgnored() {
        assertNull(parse(sent = null))
        assertNull(parse(sent = ""))
        assertNull(parse(sent = "guessed"))
    }

    @Test
    fun anEmptyExpectedTokenNeverMatches() {
        assertNull(OpenCamera.cameraIdFrom(OpenCamera.ACTION, "front-door", "", expectedToken = ""))
    }
}
