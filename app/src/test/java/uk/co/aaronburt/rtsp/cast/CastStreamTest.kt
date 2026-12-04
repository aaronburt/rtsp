package uk.co.aaronburt.rtsp.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastStreamTest {
    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E)
    private val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
    private val idr = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3)
    private val slice = byteArrayOf(0, 0, 0, 1, 0x41, 1, 2, 3)

    /** Feeds [seconds] of 25 fps video with a key frame every [gop] frames. */
    private fun CastStream.feed(seconds: Int, gop: Int = 50, startUs: Long = 0) {
        repeat(seconds * 25) { i -> frame(if (i % gop == 0) idr else slice, startUs + i * 40_000L, keyFrame = i % gop == 0) }
    }

    @Test
    fun segmentsAreCutAtKeyFrames() {
        val stream = CastStream()
        stream.setFormat(VideoCodec.H264, listOf(sps, pps))
        stream.feed(seconds = 9)
        val playlist = stream.playlist(waitMs = 0)!!
        assertTrue(playlist.contains("#EXT-X-TARGETDURATION:2"))
        assertTrue(playlist.contains("#EXTINF:2.000,\nseg0.ts"))
        assertTrue(playlist.contains("seg3.ts"))
        assertNotNull(stream.segment(0))
        assertNull(stream.segment(4)) // Still being written.
    }

    @Test
    fun longKeyFrameIntervalsAreSplit() {
        val stream = CastStream()
        stream.setFormat(VideoCodec.H264, listOf(sps, pps))
        stream.feed(seconds = 20, gop = 250)
        val playlist = stream.playlist(waitMs = 0)!!
        assertTrue(playlist, playlist.lines().filter { it.startsWith("#EXTINF:") }.all { it.removePrefix("#EXTINF:").removeSuffix(",").toDouble() <= 6.0 })
    }

    @Test
    fun noPlaylistBeforeTheFirstSegment() {
        val stream = CastStream()
        stream.setFormat(VideoCodec.H264, listOf(sps, pps))
        assertNull(stream.playlist(waitMs = 0))
    }

    @Test
    fun liveReadersJoinAtAKeyFrame() {
        val stream = CastStream()
        stream.setFormat(VideoCodec.H264, listOf(sps, pps))
        stream.frame(idr, 0, keyFrame = true)
        val reader = stream.openLive()
        stream.frame(slice, 40_000, keyFrame = false)
        assertNull(reader.next(0))
        stream.frame(idr, 80_000, keyFrame = true)
        val first = reader.next(0)!!
        assertEquals(0, first[1].toInt() and 0x1F) // Starts with the PAT.
        stream.close()
        assertEquals(0, reader.next(0)!!.size)
        reader.close()
    }

    @Test
    fun aChangedPictureIsADiscontinuity() {
        val stream = CastStream()
        stream.setFormat(VideoCodec.H264, listOf(sps, pps))
        stream.feed(seconds = 3)
        stream.setFormat(VideoCodec.H264, listOf(sps + byteArrayOf(1), pps))
        stream.feed(seconds = 5)
        assertTrue(stream.playlist(waitMs = 0)!!.contains("#EXT-X-DISCONTINUITY"))
    }
}
