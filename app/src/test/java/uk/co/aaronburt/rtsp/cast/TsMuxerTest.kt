package uk.co.aaronburt.rtsp.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TsMuxerTest {
    private val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1E)
    private val pps = byteArrayOf(0, 0, 0, 1, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
    private val idr = byteArrayOf(0, 0, 0, 1, 0x65) + ByteArray(1_000) { it.toByte() }
    private val slice = byteArrayOf(0, 0, 0, 1, 0x41) + ByteArray(100) { it.toByte() }

    @Test
    fun crcMatchesTheMpegCheckValue() {
        val data = "123456789".toByteArray()
        assertEquals(0x0376E6E7, TsMuxer.crc32Mpeg(data, 0, data.size))
    }

    @Test
    fun outputIsWholeTransportPackets() {
        val muxer = TsMuxer(VideoCodec.H264, listOf(sps, pps))
        listOf(muxer.frame(idr, 0, keyFrame = true), muxer.frame(slice, 40_000, keyFrame = false)).forEach { out ->
            assertEquals(0, out.size % 188)
            for (i in out.indices step 188) assertEquals(0x47.toByte(), out[i])
        }
    }

    @Test
    fun keyFramesStartWithTablesAndParameterSets() {
        val muxer = TsMuxer(VideoCodec.H264, listOf(sps, pps))
        val key = muxer.frame(idr, 0, keyFrame = true)
        assertEquals(0, pid(key, 0))
        assertEquals(0x1000, pid(key, 188))
        assertEquals(0x100, pid(key, 376))
        val payload = videoPayload(key)
        assertTrue(payload.containsSequence(TsMuxer.annexB(sps)))
        assertTrue(payload.containsSequence(pps))

        val other = muxer.frame(slice, 40_000, keyFrame = false)
        assertEquals(0x100, pid(other, 0))
        assertTrue(!videoPayload(other).containsSequence(TsMuxer.annexB(sps)))
    }

    @Test
    fun continuityCountersAdvancePerPid() {
        val muxer = TsMuxer(VideoCodec.H264, listOf(sps, pps))
        val out = muxer.frame(idr, 0, keyFrame = true) + muxer.frame(idr, 40_000, keyFrame = true)
        val counters = mutableMapOf<Int, Int>()
        for (i in out.indices step 188) {
            val pid = pid(out, i)
            val cc = out[i + 3].toInt() and 0x0F
            counters[pid]?.let { assertEquals((it + 1) and 0x0F, cc) }
            counters[pid] = cc
        }
    }

    @Test
    fun timestampsCarryOnAfterARestart() {
        val muxer = TsMuxer(VideoCodec.H264, listOf(sps, pps))
        muxer.frame(idr, 5_000_000, keyFrame = true)
        val before = pts(muxer.frame(slice, 5_040_000, keyFrame = false))
        assertEquals(90_000L + 3_600, before)
        muxer.restart(listOf(sps, pps))
        // The camera's clock went back to zero, but the stream keeps going forward.
        assertEquals(before + 3_600, pts(muxer.frame(idr, 0, keyFrame = true)))
    }

    @Test
    fun everyStreamCarriesASilentAudioTrack() {
        val muxer = TsMuxer(VideoCodec.H264, listOf(sps, pps))
        val out = (0 until 25).map { muxer.frame(if (it == 0) idr else slice, it * 40_000L, keyFrame = it == 0) }
            .reduce { all, next -> all + next }
        // The PMT lists an AAC stream (type 0x0F) on PID 0x101.
        assertTrue(out.containsSequence(byteArrayOf(0x0F, 0xE1.toByte(), 0x01)))
        var audio = ByteArray(0)
        for (i in out.indices step 188) if (pid(out, i) == 0x101) audio += out.copyOfRange(payloadStart(out, i), i + 188)
        // A second of video gets about a second of audio: 47 frames of 11 bytes in 48 kHz AAC.
        val adts = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x4C, 0x40)
        val frames = (0..audio.size - 4).count { at -> adts.indices.all { audio[at + it] == adts[it] } }
        assertTrue("frames=$frames", frames in 40..60)
    }

    @Test
    fun lengthPrefixedFramesAreConvertedToStartCodes() {
        val nal = byteArrayOf(0x65, 1, 2, 3)
        val prefixed = byteArrayOf(0, 0, 0, 4) + nal
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + nal, TsMuxer.annexBFrame(prefixed))
    }

    private fun pid(out: ByteArray, at: Int) = ((out[at + 1].toInt() and 0x1F) shl 8) or (out[at + 2].toInt() and 0xFF)

    private fun payloadStart(out: ByteArray, at: Int): Int =
        if (out[at + 3].toInt() and 0x20 != 0) at + 5 + (out[at + 4].toInt() and 0xFF) else at + 4

    private fun videoPayload(out: ByteArray): ByteArray {
        var all = ByteArray(0)
        for (i in out.indices step 188) if (pid(out, i) == 0x100) all += out.copyOfRange(payloadStart(out, i), i + 188)
        return all
    }

    private fun pts(out: ByteArray): Long {
        val first = (out.indices step 188).first { pid(out, it) == 0x100 }
        val p = payloadStart(out, first) + 9
        return ((out[p].toLong() and 0x0E) shl 29) or ((out[p + 1].toLong() and 0xFF) shl 22) or
            ((out[p + 2].toLong() and 0xFE) shl 14) or ((out[p + 3].toLong() and 0xFF) shl 7) or ((out[p + 4].toLong() and 0xFE) shr 1)
    }

    private fun ByteArray.containsSequence(needle: ByteArray): Boolean =
        (0..size - needle.size).any { start -> needle.indices.all { this[start + it] == needle[it] } }
}
