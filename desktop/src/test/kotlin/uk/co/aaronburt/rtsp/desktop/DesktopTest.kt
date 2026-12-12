package uk.co.aaronburt.rtsp.desktop

import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.Transport
import uk.co.aaronburt.rtsp.player.StreamQuality

class DesktopTest {
    @get:Rule val deadline: Timeout = Timeout.seconds(75)

    companion object {
        @AfterClass
        @JvmStatic
        fun stopNativeRuntime() = runBlocking { MediaRuntime.shutdown() }
    }

    @Test
    fun portableBackupPreservesHomeAndRemoteAndFavourites() {
        val folder = Files.createTempDirectory("rtsp-backup")
        try {
            val file = folder.resolve("camera.rtspbackup")
            val camera = Camera("front", "Front", "rtsp://home/stream", remoteUrl = "rtsp://vpn/stream",
                useRemote = true, favourite = true, username = "viewer", password = "fixture-secret")
            writeBackup(file, listOf(camera), "test pin".toCharArray())
            assertFalse(Files.readString(file).contains("fixture-secret"))
            assertEquals(listOf(camera.copy(id = "")), readBackup(file, "test pin".toCharArray()))
            Library(folder).use { library ->
                library.importCameras(readBackup(file, "test pin".toCharArray()))
                val imported = library.cameras.value.single()
                assertTrue(imported.id.isNotEmpty())
                assertEquals(camera.copy(id = imported.id), imported)
            }
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun rollingBufferStartsAtKeyframeAndClearsAtFormatChange() {
        val replay = ReplayBuffer()
        for (time in 0L..38L) {
            replay.offer(EncodedVideo("avc", time * 1_000_000_000, -1, -1, time % 2L == 0L, byteArrayOf(1)))
        }
        val clip = replay.snapshot()
        assertTrue(clip.first().keyFrame)
        assertEquals(8_000_000_000, clip.first().pts)
        assertEquals(38_000_000_000, clip.last().pts)
        replay.offer(EncodedVideo("hevc", 0, -1, -1, true, byteArrayOf(1)))
        assertTrue(replay.snapshot().isEmpty())
    }

    @Test
    fun nineStreamsAdvanceConcurrently() {
        runBlocking {
            val url = fixture("RTSP_FIXTURE_URL")
            val sessions = List(9) { session(url, tiled = true, replay = false) }
            try {
                withTimeout(35_000) {
                    sessions.map { item ->
                        async {
                            val first = item.frames.first { it != null }
                            assertEquals(640, first?.width)
                            assertNotNull(item.frames.first { it != null && it !== first })
                        }
                    }.awaitAll()
                }
            } finally {
                sessions.forEach(RtspSession::close)
            }
        }
    }

    @Test
    fun h264ReplayAndHevcReplayOpenAsMp4() {
        runBlocking {
            val sources = listOf(
                Triple(fixture("RTSP_FIXTURE_URL"), "H264", Transport.Udp),
                Triple(fixture("RTSP_HEVC_FIXTURE_URL"), "H265", Transport.Tcp),
            )
            val folder = Files.createTempDirectory("rtsp-replay")
            try {
                for ((url, codec, transport) in sources) {
                    session(url, transport = transport).use { item ->
                        withTimeout(30_000) { item.canReplay.first { it } }
                        assertEquals(codec, item.details.first { it != null }?.codec)
                        assertEquals(transport.name.uppercase(), item.details.value?.transport)
                        val clip = checkNotNull(saveReplay(folder, codec, item.bufferedVideo()))
                        assertTrue(Files.size(clip.path) > 0)
                        ClipPlayer(clip.path).use { player ->
                            val frame = withTimeout(15_000) { player.frame.first { it != null } }
                            assertEquals(640, frame?.width)
                        }
                    }
                }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }
    }

    @Test
    fun startAndStopRecordingProducesAPlayableFile() {
        runBlocking {
            val folder = Files.createTempDirectory("rtsp-recording")
            try {
                session(fixture("RTSP_FIXTURE_URL"), replay = false).use { item ->
                    withTimeout(20_000) { item.frames.first { it != null } }
                    val samples = checkNotNull(item.beginRecording())
                    val saving = async { saveRecording(folder, "Fixture", samples) }
                    delay(2_000)
                    item.endRecording()
                    val clip = checkNotNull(withTimeout(20_000) { saving.await() })
                    Library(folder).use { library ->
                        library.addClip(clip)
                        assertEquals(clip.path, library.clips.value.single().path)
                        ClipPlayer(clip.path).use { player ->
                            assertNotNull(withTimeout(15_000) { player.frame.first { it != null } })
                        }
                    }
                }
            } finally {
                folder.toFile().deleteRecursively()
            }
        }
    }

    @Test
    fun exposesAuthenticationAndMissingStreamSeparately() {
        runBlocking {
            val url = fixture("RTSP_FIXTURE_URL")
            session(url.replace("streamtest@", "bad-password@")).use {
                assertEquals("Authentication failed", withTimeout(15_000) { it.status.first { s -> s != "Connecting…" } })
            }
            session(url.substringBeforeLast('/') + "/missing").use {
                assertEquals("Stream path was not found", withTimeout(15_000) { it.status.first { s -> s != "Connecting…" } })
            }
        }
    }

    private fun fixture(variable: String): String {
        val url = System.getenv(variable).orEmpty()
        assumeTrue("RTSP fixture must be explicitly configured", url.isNotBlank())
        MediaRuntime.initialise()
        return url
    }

    private fun session(
        url: String,
        replay: Boolean = true,
        tiled: Boolean = false,
        transport: Transport = Transport.Tcp,
    ) = RtspSession(
        Camera(UUID.randomUUID().toString(), "Fixture", url, transport = transport, autoReconnect = false),
        StreamQuality.Main, MutableStateFlow(true), useReplay = replay, tiled = tiled,
    )
}
