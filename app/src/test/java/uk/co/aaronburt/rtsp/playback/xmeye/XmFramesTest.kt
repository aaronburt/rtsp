package uk.co.aaronburt.rtsp.playback.xmeye

import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XmFramesTest {
    private fun hex(text: String): ByteArray = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun parsesTheKeyFrameHeaderFromAaronsRecorder() {
        // The first 16 bytes the Floureon sent in the playback test.
        val header = hex("000001fc0216a05a1888046b771c0200")
        val kind = XmFrames.kindAt(header)
        assertEquals(XmFrames.Kind.KeyFrame, kind)
        val parsed = XmFrames.parseHeader(kind!!, header)
        assertEquals(XmFrames.CODEC_H264, parsed.codec)
        assertEquals(22, parsed.fps)
        assertEquals(1280, parsed.width)
        assertEquals(720, parsed.height)
        assertEquals(LocalDateTime.of(2026, 12, 2, 8, 32, 24), parsed.time)
        assertEquals(0x021C77, parsed.payloadLength)
    }

    @Test
    fun parsesShortHeaders() {
        assertEquals(1234, XmFrames.parseHeader(XmFrames.Kind.Frame, hex("000001fdd2040000")).payloadLength)
        assertEquals(320, XmFrames.parseHeader(XmFrames.Kind.Audio, hex("000001fa0e024001")).payloadLength)
        assertNull(XmFrames.kindAt(hex("00000167")))
    }

    @Test
    fun timeRoundTrips() {
        val time = LocalDateTime.of(2026, 12, 3, 23, 59, 58)
        assertEquals(time, XmFrames.decodeTime(XmFrames.encodeTime(time)))
    }

    @Test
    fun findsH264ParameterSets() {
        val sps = hex("6764001fac")
        val pps = hex("68ee3cb0")
        val idr = hex("65888040")
        val payload = hex("00000001") + sps + hex("00000001") + pps + hex("000001") + idr
        val sets = XmFrames.parameterSets(XmFrames.CODEC_H264, payload)!!
        assertArrayEquals(hex("00000001") + sps, sets[0])
        assertArrayEquals(hex("00000001") + pps, sets[1])
        assertEquals(3, XmFrames.nalUnits(payload).size)
    }

    @Test
    fun findsH265ParameterSets() {
        val vps = hex("40010c01")
        val sps = hex("42010101")
        val pps = hex("4401c172")
        val payload = hex("00000001") + vps + hex("00000001") + sps + hex("00000001") + pps + hex("00000001") + hex("2601af")
        val sets = XmFrames.parameterSets(XmFrames.CODEC_H265, payload)!!
        assertEquals(3, sets.size)
        assertArrayEquals(hex("00000001") + vps, sets[0])
    }

    @Test
    fun missingParameterSetsGiveNull() {
        assertNull(XmFrames.parameterSets(XmFrames.CODEC_H264, hex("0000000165888040")))
    }
}
