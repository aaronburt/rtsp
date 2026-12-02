package uk.co.aaronburt.rtsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenCameraTest {
    @Test
    fun anOpenCameraIntentYieldsItsCameraId() {
        assertEquals("front-door", OpenCamera.cameraIdFrom(OpenCamera.ACTION, "front-door"))
    }

    @Test
    fun theIdIsTrimmed() {
        assertEquals("garage", OpenCamera.cameraIdFrom(OpenCamera.ACTION, "  garage "))
    }

    @Test
    fun otherIntentsAreIgnored() {
        assertNull(OpenCamera.cameraIdFrom("android.intent.action.MAIN", "front-door"))
        assertNull(OpenCamera.cameraIdFrom(null, "front-door"))
    }

    @Test
    fun aMissingOrBlankIdIsIgnored() {
        assertNull(OpenCamera.cameraIdFrom(OpenCamera.ACTION, null))
        assertNull(OpenCamera.cameraIdFrom(OpenCamera.ACTION, ""))
        assertNull(OpenCamera.cameraIdFrom(OpenCamera.ACTION, "   "))
    }
}
