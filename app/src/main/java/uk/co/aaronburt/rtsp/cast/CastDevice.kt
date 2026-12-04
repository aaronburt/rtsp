package uk.co.aaronburt.rtsp.cast

/** A TV or streaming stick on the local network that can play a cast camera. */
sealed interface CastDevice {
    /** Stable while the device is on the network, used to de-duplicate discovery results. */
    val id: String
    val name: String

    /** A Chromecast, Google TV or other Google Cast receiver. It plays the HLS stream. */
    data class Chromecast(override val id: String, override val name: String, val host: String, val port: Int) : CastDevice

    /** A DLNA (UPnP) media renderer, such as an LG webOS TV. It plays the endless MPEG-TS stream. */
    data class Dlna(override val id: String, override val name: String, val avTransportUrl: String) : CastDevice
}

/** Something playing a cast stream on a [CastDevice]. */
interface CastTargetSession {
    /** Tells the device to play [stream]; throws if the device refuses. */
    suspend fun play(stream: CastUrls, title: String)

    /** Stops playback on the device and lets go of it. Never throws. */
    suspend fun stop()
}

/** Where the phone serves the cast stream. */
data class CastUrls(val hls: String, val liveTs: String)
