package uk.co.aaronburt.rtsp.desktop

import com.sun.jna.Native
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.freedesktop.gstreamer.Bin
import org.freedesktop.gstreamer.Buffer
import org.freedesktop.gstreamer.BufferFlags
import org.freedesktop.gstreamer.Bus
import org.freedesktop.gstreamer.Caps
import org.freedesktop.gstreamer.Element
import org.freedesktop.gstreamer.ElementFactory
import org.freedesktop.gstreamer.FlowReturn
import org.freedesktop.gstreamer.GhostPad
import org.freedesktop.gstreamer.Gst
import org.freedesktop.gstreamer.Pipeline
import org.freedesktop.gstreamer.Sample
import org.freedesktop.gstreamer.State
import org.freedesktop.gstreamer.elements.AppSink
import org.freedesktop.gstreamer.elements.AppSrc
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.Transport
import uk.co.aaronburt.rtsp.data.splitCredentials
import uk.co.aaronburt.rtsp.player.StreamQuality
import uk.co.aaronburt.rtsp.player.toStreamConfig

internal object MediaRuntime {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var initialised = false

    @Synchronized
    fun initialise() {
        if (initialised) return
        if (Platform.isWindows()) {
            val root = System.getenv("RTSP_GSTREAMER_ROOT")?.let(Path::of)
                ?: System.getProperty("compose.application.resources.dir")?.let(Path::of)?.resolve("gstreamer")
            if (root != null && Files.isDirectory(root)) {
                val bin = root.resolve("bin").toString()
                System.setProperty("jna.library.path", bin)
                Kernel32.INSTANCE.SetEnvironmentVariable("PATH", bin + ";" + System.getenv("PATH").orEmpty())
                check(Native.load("kernel32", LibrarySearch::class.java).SetDllDirectoryW(WString(bin)))
                Kernel32.INSTANCE.SetEnvironmentVariable("GST_PLUGIN_SYSTEM_PATH_1_0", root.resolve("lib/gstreamer-1.0").toString())
                Kernel32.INSTANCE.SetEnvironmentVariable(
                    "GST_PLUGIN_SCANNER", root.resolve("libexec/gstreamer-1.0/gst-plugin-scanner.exe").toString(),
                )
                listOf("gstreamer-1.0", "gstbase-1.0", "gstapp-1.0", "glib-2.0", "gobject-2.0").forEach {
                    NativeLibrary.addSearchPath(it, bin)
                }
            }
        }
        Gst.init(org.freedesktop.gstreamer.Version.of(1, 24))
        initialised = true
    }

    suspend fun shutdown() {
        withTimeout(20_000) {
            saveScope.coroutineContext.job.children.toList().joinAll()
            scope.coroutineContext.job.cancelAndJoin()
        }
        deinitialise()
    }

    @Synchronized
    private fun deinitialise() {
        if (initialised) {
            Gst.deinit()
            initialised = false
        }
    }
}

internal data class VideoFrame(val width: Int, val height: Int, val stride: Int, val bytes: ByteArray)
internal data class StreamDetails(
    val codec: String, val decoder: String, val transport: String, val width: Int, val height: Int,
)

internal data class EncodedVideo(
    val caps: String,
    val pts: Long,
    val dts: Long,
    val duration: Long,
    val keyFrame: Boolean,
    val bytes: ByteArray,
)

private const val REPLAY_NS = 30_000_000_000L
private const val REPLAY_BYTES = 32 * 1024 * 1024

internal class ReplayBuffer {
    private val entries = ArrayDeque<EncodedVideo>()
    private var bytes = 0
    private var latest = 0L
    private val readiness = MutableStateFlow(false)
    val ready = readiness.asStateFlow()

    @Synchronized
    fun offer(sample: EncodedVideo) {
        if (sample.pts < 0 || sample.bytes.size > REPLAY_BYTES) return
        if (entries.firstOrNull()?.caps?.let { it != sample.caps } == true) clear()
        latest = maxOf(latest, sample.pts)
        while (entries.isNotEmpty() &&
            (entries.first().pts < latest - REPLAY_NS || bytes + sample.bytes.size > REPLAY_BYTES || entries.size >= 8_000)
        ) {
            bytes -= entries.removeFirst().bytes.size
            while (entries.firstOrNull()?.keyFrame == false) bytes -= entries.removeFirst().bytes.size
        }
        if (sample.pts >= latest - REPLAY_NS && (entries.isNotEmpty() || sample.keyFrame)) {
            entries.addLast(sample)
            bytes += sample.bytes.size
        }
        readiness.value = entries.size >= 2
    }

    @Synchronized
    fun snapshot(): List<EncodedVideo> = if (ready.value) entries.toList() else emptyList()

    @Synchronized
    fun clear() {
        entries.clear()
        bytes = 0
        latest = 0
        readiness.value = false
    }
}

internal class RtspSession(
    camera: Camera,
    quality: StreamQuality,
    private val mute: MutableStateFlow<Boolean>,
    private val useReplay: Boolean,
    private val tiled: Boolean,
    private val scope: CoroutineScope = MediaRuntime.scope,
) : Closeable {
    private val target = splitCredentials(
        if (quality == StreamQuality.Sub) camera.activeSubUrl?.takeIf { it.isNotBlank() } ?: camera.activeUrl
        else camera.activeUrl,
    )
    private val username = camera.username
    private val password = camera.password
    private val config = camera.toStreamConfig()
    private val picture = MutableStateFlow<VideoFrame?>(null)
    private val info = MutableStateFlow<StreamDetails?>(null)
    private val message = MutableStateFlow("Connecting…")
    private val replay = ReplayBuffer()
    private val sampleSinks = MutableStateFlow<Channel<EncodedVideo>?>(null)
    private val lastVideo = AtomicLong()
    val frames = picture.asStateFlow()
    val details = info.asStateFlow()
    val status = message.asStateFlow()
    val canReplay = replay.ready
    private val stream: Job = scope.launch {
        var attempts = 0
        var tcp = camera.transport != Transport.Udp
        var hardware = Platform.isWindows()
        var switchedTransport = false
        while (true) {
            val failure = try {
                playOnce(tcp, hardware) {
                    attempts = 0
                    message.value = "Live"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Failure.Decoder
            }
            replay.clear()
            sampleSinks.value?.close()
            picture.value = null
            info.value = null
            if (failure == Failure.Decoder && hardware) {
                hardware = false
                continue
            }
            if (failure == Failure.Connection && !switchedTransport && camera.transport != Transport.Tcp) {
                tcp = !tcp
                switchedTransport = true
                continue
            }
            if (failure == Failure.Authentication || failure == Failure.Path || failure == Failure.Codec ||
                failure == Failure.Decoder || !camera.autoReconnect || attempts == 10
            ) {
                message.value = failure.label
                return@launch
            }
            val seconds = (1 shl attempts.coerceAtMost(5)).coerceAtMost(30)
            attempts++
            message.value = "${failure.label}. Retrying in ${seconds}s…"
            delay(seconds * 1_000L)
        }
    }

    @Synchronized
    fun beginRecording(): Channel<EncodedVideo>? {
        if (sampleSinks.value != null || frames.value == null) return null
        return Channel<EncodedVideo>(256).also { sampleSinks.value = it }
    }

    @Synchronized
    fun endRecording(expected: Channel<EncodedVideo>? = sampleSinks.value) {
        if (sampleSinks.value != expected) return
        expected?.close()
        sampleSinks.value = null
    }

    fun bufferedVideo(): List<EncodedVideo> = replay.snapshot()

    override fun close() {
        endRecording()
        stream.cancel()
    }

    private suspend fun playOnce(tcp: Boolean, hardware: Boolean, onLive: () -> Unit): Failure {
        lastVideo.set(0)
        val failed = CompletableDeferred<Failure>()
        val pipeline = Pipeline()
        val source = ElementFactory.make("rtspsrc", "camera")
        source.set("location", target.url)
        (target.username ?: username).takeIf { it.isNotBlank() }?.let { source.set("user-id", it) }
        (target.password ?: password).takeIf { it.isNotEmpty() }?.let { source.set("user-pw", it) }
        source.set("protocols", if (tcp) 4 else 1)
        source.set("latency", config.latencyMs)
        source.set("tcp-timeout", 8_000_000L)
        pipeline.add(source)
        var video: Bin? = null
        var audio: Bin? = null
        source.connect(Element.PAD_ADDED { _, pad ->
            runCatching {
                val format = pad.currentCaps?.getStructure(0) ?: return@PAD_ADDED
                if (format.getName() != "application/x-rtp") return@PAD_ADDED
                val codec = format.getString("encoding-name")?.uppercase() ?: return@PAD_ADDED
                when (format.getString("media")) {
                    "video" -> if (video == null) {
                        if (codec !in setOf("H264", "H265")) {
                            failed.complete(Failure.Codec)
                            return@PAD_ADDED
                        }
                        video = videoBranch(codec, if (tcp) "TCP" else "UDP", hardware, failed)
                        pipeline.add(video)
                        pad.link(video!!.getStaticPad("sink"))
                        check(video!!.syncStateWithParent())
                    }
                    "audio" -> if (!tiled && audio == null) {
                        val depay = when (codec) {
                            "MPEG4-GENERIC" -> "rtpmp4gdepay"
                            "MP4A-LATM" -> "rtpmp4adepay"
                            "PCMA" -> "rtppcmadepay"
                            "PCMU" -> "rtppcmudepay"
                            "OPUS" -> "rtpopusdepay"
                            else -> return@PAD_ADDED
                        }
                        audio = Gst.parseBinFromDescription(
                            "queue ! $depay ! decodebin ! audioconvert ! audioresample ! volume name=level ! autoaudiosink", true,
                        )
                        audio!!.getElementByName("level").set("mute", mute.value)
                        pipeline.add(audio)
                        pad.link(audio!!.getStaticPad("sink"))
                        check(audio!!.syncStateWithParent())
                    }
                }
            }.onFailure { failed.complete(Failure.Decoder) }
        })
        pipeline.bus.connect(Bus.ERROR { element, code, description ->
            val reason = description.lowercase()
            failed.complete(
                when {
                    "unauthorized" in reason || "401" in reason || code == 15 -> Failure.Authentication
                    "not found" in reason || "404" in reason || (code == 3 && element.name == "camera") -> Failure.Path
                    element.name.startsWith("decoder") || "decode" in reason -> Failure.Decoder
                    else -> Failure.Connection
                },
            )
        })
        pipeline.bus.connect(Bus.EOS { failed.complete(Failure.Connection) })
        try {
            pipeline.play()
            val started = System.nanoTime()
            var live = false
            while (true) {
                withTimeoutOrNull(250) { failed.await() }?.let { return it }
                val frame = lastVideo.get()
                if (!live && frame != 0L) {
                    onLive()
                    live = true
                }
                pipeline.getElementByName("level")?.set("mute", mute.value)
                if (System.nanoTime() - (if (frame == 0L) started else frame) > 10_000_000_000L) {
                    return if (live) Failure.Stalled else Failure.Connection
                }
            }
        } finally {
            pipeline.stop()
            pipeline.dispose()
        }
    }

    private fun videoBranch(
        codec: String, transport: String, hardware: Boolean, failed: CompletableDeferred<Failure>,
    ): Bin {
        val hevc = codec == "H265"
        val media = if (hevc) "h265" else "h264"
        val format = if (hevc) "hvc1" else "avc"
        val candidates = buildList {
            if (hardware) add(if (hevc) "d3d11h265dec" else "d3d11h264dec")
            add(if (hevc) "avdec_h265" else "avdec_h264")
            add(if (hevc) "libde265dec" else "openh264dec")
        }
        val decoder = candidates.firstOrNull { runCatching { ElementFactory.find(it) }.isSuccess } ?: error("No decoder")
        val capSize = if (tiled) ",width=[1,640],height=[1,360]" else ""
        val bin = Bin()
        val ingress = ElementFactory.make("queue", "ingress")
        val depay = ElementFactory.make("rtp${media}depay", "depay")
        val tee = ElementFactory.make("tee", "feed")
        val rawQueue = ElementFactory.make("queue", "raw")
        val rawParser = ElementFactory.make("${media}parse", "raw-parser")
        val rawFormat = ElementFactory.make("capsfilter", "decoder-format").also {
            it.set("caps", Caps.fromString("video/x-$media,stream-format=byte-stream,alignment=au"))
        }
        val decode = ElementFactory.make(decoder, "decoder")
        val convert = ElementFactory.make("videoconvertscale", "convert")
        val pictureSink = AppSink("picture").apply {
            caps = Caps.fromString("video/x-raw,format=BGRA$capSize")
            set("emit-signals", true)
            set("max-buffers", 1)
            set("drop", true)
            set("wait-on-eos", false)
        }
        bin.addMany(ingress, depay, tee, rawQueue, rawParser, rawFormat, decode, convert, pictureSink)
        check(Element.linkMany(ingress, depay, tee))
        check(Element.linkMany(tee, rawQueue, rawParser, rawFormat, decode, convert, pictureSink))
        check(bin.addPad(GhostPad("sink", ingress.getStaticPad("sink"))))
        val encodedSink = if (useReplay || !tiled) {
            val queue = ElementFactory.make("queue", "encoded-queue")
            val parser = ElementFactory.make("${media}parse", "encoded-parser")
            AppSink("encoded").apply {
                caps = Caps.fromString("video/x-$media,stream-format=$format,alignment=au")
                set("emit-signals", true)
                set("sync", false)
                set("wait-on-eos", false)
                bin.addMany(queue, parser, this)
                check(Element.linkMany(tee, queue, parser, this))
            }
        } else null
        pictureSink.connect(AppSink.NEW_SAMPLE { sink ->
            sink.consume { sample ->
                val shape = sample.caps.getStructure(0)
                val width = shape.getInteger("width")
                val height = shape.getInteger("height")
                val data = sample.copyBytes()
                if (width > 0 && height > 0 && data.size / height >= width * 4) {
                    picture.value = VideoFrame(width, height, data.size / height, data)
                    lastVideo.set(System.nanoTime())
                    info.value = StreamDetails(codec, decoder, transport, width, height)
                }
            } ?: failed.complete(Failure.Decoder)
            FlowReturn.OK
        })
        encodedSink?.connect(AppSink.NEW_SAMPLE { sink ->
            sink.consume { sample ->
                val recording = sampleSinks.value
                if (!useReplay && recording == null) return@consume
                val buffer = sample.buffer
                val encoded = EncodedVideo(
                    sample.caps.toString(), buffer.presentationTimestamp, buffer.decodeTimestamp,
                    buffer.duration, BufferFlags.DELTA_UNIT !in buffer.flags, sample.copyBytes(),
                )
                if (useReplay) replay.offer(encoded)
                if (recording != null && !recording.trySend(encoded).isSuccess) {
                    recording.close(IllegalStateException("Recording storage could not keep up"))
                }
            } ?: failed.complete(Failure.Decoder)
            FlowReturn.OK
        })
        return bin
    }
}

private interface LibrarySearch : StdCallLibrary {
    fun SetDllDirectoryW(directory: WString): Boolean
}

private enum class Failure(val label: String) {
    Authentication("Authentication failed"),
    Path("Stream path was not found"),
    Decoder("Video could not be decoded"),
    Codec("This video codec is unsupported"),
    Stalled("Video stopped advancing"),
    Connection("Camera is unreachable or the stream ended"),
}

private fun AppSink.consume(onSample: (Sample) -> Unit): Unit? {
    val sample = pullSample() ?: return null
    return try {
        onSample(sample)
    } catch (_: Exception) {
        null
    } finally {
        sample.dispose()
    }
}

private fun Sample.copyBytes(): ByteArray {
    val sampleBuffer = buffer
    val mapped = checkNotNull(sampleBuffer.map(false))
    return try {
        ByteArray(mapped.remaining()).also(mapped::get)
    } finally {
        sampleBuffer.unmap()
    }
}

internal suspend fun saveReplay(folder: Path, name: String, samples: List<EncodedVideo>): Clip? {
    if (samples.isEmpty()) return null
    val start = Instant.now().minusNanos((samples.maxOf { it.pts } - samples.first().pts).coerceAtLeast(0))
    return writeClip(folder, name, start, samples.first()) { muxer -> samples.forEach { muxer.write(it) } }
}

internal suspend fun saveRecording(folder: Path, name: String, samples: Channel<EncodedVideo>): Clip? {
    for (first in samples) {
        if (!first.keyFrame) continue
        return writeClip(folder, name, Instant.now(), first) { muxer ->
            muxer.write(first)
            for (sample in samples) {
                check(sample.caps == first.caps) { "The camera changed video format" }
                muxer.write(sample)
            }
        }
    }
    return null
}

private suspend fun writeClip(
    folder: Path, name: String, start: Instant, first: EncodedVideo, write: suspend (Mp4Muxer) -> Unit,
): Clip = withContext(Dispatchers.IO) {
    Files.createDirectories(folder)
    val output = folder.resolve("${safeName(name)}_${fileDate.format(start)}-${UUID.randomUUID().toString().take(8)}.mp4")
    val pending = Files.createTempFile(folder, ".rtsp-", ".part")
    try {
        Mp4Muxer(pending, first).use { muxer ->
            write(muxer)
            muxer.finish()
        }
        try {
            Files.move(pending, output, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(pending, output)
        }
        Clip(output, name, start)
    } finally {
        Files.deleteIfExists(pending)
    }
}

private class Mp4Muxer(path: Path, first: EncodedVideo) : Closeable {
    private val codec = if (first.caps.startsWith("video/x-h265")) "h265" else "h264"
    private val pipeline = Pipeline()
    private val input = AppSrc("input")
    private val terminal = CompletableDeferred<Unit>()
    private val origin = minOf(first.pts, first.dts.takeIf { it >= 0 } ?: first.pts)

    init {
        try {
            input.caps = Caps.fromString(first.caps)
            input.set("format", 3) // GST_FORMAT_TIME
            input.set("max-bytes", 2_097_152L)
            val parser = ElementFactory.make("${codec}parse", "parser")
            val timestamps = ElementFactory.make("${codec}timestamper", "timestamps")
            val mux = ElementFactory.make("mp4mux", "mux")
            val output = ElementFactory.make("filesink", "output")
            output.set("location", path.toString())
            pipeline.addMany(input, parser, timestamps, mux, output)
            check(Element.linkMany(input, parser, timestamps, mux, output))
            pipeline.bus.connect(Bus.ERROR { _, _, _ ->
                terminal.completeExceptionally(IllegalStateException("The video could not be saved as MP4"))
            })
            pipeline.bus.connect(Bus.EOS { terminal.complete(Unit) })
            pipeline.play()
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    suspend fun write(sample: EncodedVideo) {
        // Keep the writer bounded without blocking a JVM thread inside gst_app_src_push_buffer.
        withTimeout(5_000) {
            while ((input.get("current-level-bytes") as Number).toLong() >= 2_097_152L) {
                if (terminal.isCompleted) terminal.await()
                delay(10)
            }
        }
        val buffer = Buffer(sample.bytes.size)
        val target = checkNotNull(buffer.map(true))
        target.put(sample.bytes)
        buffer.unmap()
        buffer.presentationTimestamp = (sample.pts - origin).coerceAtLeast(0)
        buffer.decodeTimestamp = if (sample.dts >= 0) (sample.dts - origin).coerceAtLeast(0) else -1
        buffer.duration = sample.duration
        if (!sample.keyFrame) buffer.setFlags(EnumSet.of(BufferFlags.DELTA_UNIT))
        check(input.pushBuffer(buffer) == FlowReturn.OK) { "The MP4 writer stopped accepting video" }
    }

    suspend fun finish() {
        check(input.endOfStream() == FlowReturn.OK)
        withTimeout(15_000) { terminal.await() }
    }

    override fun close() {
        pipeline.setState(State.NULL)
        pipeline.dispose()
    }
}


internal class ClipPlayer(path: Path) : Closeable {
    private val player = org.freedesktop.gstreamer.elements.PlayBin("playback", path.toUri())
    val frame = MutableStateFlow<VideoFrame?>(null)
    val status = MutableStateFlow("Opening video…")
    private val sink = Gst.parseBinFromDescription(
        "videoconvert ! video/x-raw,format=BGRA ! appsink name=picture emit-signals=true max-buffers=1 drop=true",
        true,
    )

    init {
        (sink.getElementByName("picture") as AppSink).connect(AppSink.NEW_SAMPLE { output ->
            output.consume { sample ->
                val shape = sample.caps.getStructure(0)
                val width = shape.getInteger("width")
                val height = shape.getInteger("height")
                val bytes = sample.copyBytes()
                if (width > 0 && height > 0 && bytes.size / height >= width * 4) {
                    frame.value = VideoFrame(width, height, bytes.size / height, bytes)
                }
            }
            FlowReturn.OK
        })
        player.setVideoSink(sink)
        player.bus.connect(Bus.ERROR { _, _, _ ->
            frame.value = null
            status.value = "This recording could not be played."
        })
        player.play()
    }

    fun setPlaying(play: Boolean) {
        if (play) player.play() else player.pause()
    }

    override fun close() {
        player.stop()
        player.dispose()
    }
}
