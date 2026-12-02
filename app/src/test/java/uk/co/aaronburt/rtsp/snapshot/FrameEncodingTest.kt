package uk.co.aaronburt.rtsp.snapshot

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.co.aaronburt.rtsp.player.FrameSize

class FrameEncodingTest {
    @Test
    fun aLargeFrameIsScaledDownKeepingItsAspectRatio() {
        assertEquals(640 to 360, captureSize(FrameSize(1920, 1080), 0, 0, 640))
    }

    @Test
    fun aSmallFrameIsNeverScaledUp() {
        assertEquals(320 to 180, captureSize(FrameSize(320, 180), 0, 0, 640))
    }

    @Test
    fun theLimitIsClampedToTheSupportedRange() {
        assertEquals(1920 to 1080, captureSize(FrameSize(3840, 2160), 0, 0, 5_000))
        assertEquals(1 to 1, captureSize(FrameSize(1920, 1080), 0, 0, 0))
    }

    @Test
    fun pixelRatioWidensTheFrame() {
        assertEquals(640 to 120, captureSize(FrameSize(960, 360, pixelRatio = 2f), 0, 0, 640))
    }

    @Test
    fun theViewSizeIsUsedWhenTheStreamSizeIsUnknown() {
        assertEquals(400 to 300, captureSize(null, 400, 300, 640))
        assertEquals(640 to 480, captureSize(null, 1280, 960, 640))
    }
}
