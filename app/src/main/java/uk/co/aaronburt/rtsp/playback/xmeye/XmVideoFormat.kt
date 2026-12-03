package uk.co.aaronburt.rtsp.playback.xmeye

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil

/** The Media3 video [Format] of a Xiongmai key frame, shared by playback and by downloads. */
@OptIn(UnstableApi::class)
object XmVideoFormat {
    const val CONTAINER_MIME = "video/x-xiongmai"

    /**
     * The format described by [frame], a key frame whose payload is [payload], at [fps] frames a second.
     * Null while the key frame lacks the parameter sets a decoder needs.
     *
     * @throws ParserException for a video codec the app cannot handle.
     */
    fun fromKeyFrame(frame: XmFrames.Header, payload: ByteArray, fps: Int): Format? {
        val frameCodec = frame.codec ?: return null
        val mime = when (frameCodec) {
            XmFrames.CODEC_H264 -> MimeTypes.VIDEO_H264
            XmFrames.CODEC_H265 -> MimeTypes.VIDEO_H265
            else -> throw ParserException.createForUnsupportedContainerFeature(
                "This recording uses a video format the app cannot play (code $frameCodec)",
            )
        }
        val csd = XmFrames.parameterSets(frameCodec, payload) ?: return null
        val builder = Format.Builder()
            .setSampleMimeType(mime)
            .setContainerMimeType(CONTAINER_MIME)
            .setFrameRate(fps.toFloat())
            .setInitializationData(if (frameCodec == XmFrames.CODEC_H265) listOf(csd.reduce(ByteArray::plus)) else csd)
        var width = frame.width ?: 0
        var height = frame.height ?: 0
        if (frameCodec == XmFrames.CODEC_H264) {
            runCatching {
                val sps = csd[0]
                val parsed = NalUnitUtil.parseSpsNalUnit(sps, 4, sps.size)
                width = parsed.width
                height = parsed.height
                builder.setPixelWidthHeightRatio(parsed.pixelWidthHeightRatio)
                builder.setCodecs(
                    CodecSpecificDataUtil.buildAvcCodecString(
                        parsed.profileIdc,
                        parsed.constraintsFlagsAndReservedZero2Bits,
                        parsed.levelIdc,
                    ),
                )
            }
        }
        if (width > 0 && height > 0) builder.setWidth(width).setHeight(height)
        return builder.build()
    }

    /** True when [a] and [b] need the same decoder set-up, so one MP4 track can carry both. */
    fun sameVideo(a: Format, b: Format): Boolean =
        a.sampleMimeType == b.sampleMimeType && a.width == b.width && a.height == b.height &&
            a.initializationData.size == b.initializationData.size &&
            a.initializationData.indices.all { a.initializationData[it].contentEquals(b.initializationData[it]) }
}
