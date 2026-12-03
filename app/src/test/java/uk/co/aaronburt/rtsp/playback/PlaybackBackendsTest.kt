package uk.co.aaronburt.rtsp.playback

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.playback.xmeye.Dvrip
import uk.co.aaronburt.rtsp.playback.xmeye.FakeRecorder

class PlaybackBackendsTest {
    private val xmeyeUrl = "rtsp://192.168.9.153:554/user=admin&password=s%40cret&channel=3&stream=0.sdp?real_stream"

    @Test
    fun readsXmeyeLiveUrls() {
        val address = RecorderAddress.parse(xmeyeUrl)!!
        assertEquals("192.168.9.153", address.host)
        assertEquals(554, address.rtspPort)
        assertEquals(3, address.channel)
        assertEquals("admin", address.username)
        assertEquals("s@cret", address.password)
        assertEquals(RecorderType.Xmeye, detectRecorderType(xmeyeUrl))
    }

    @Test
    fun readsHikvisionAndDahuaChannels() {
        val hik = "rtsp://10.0.0.5:8554/Streaming/Channels/201"
        assertEquals(2, RecorderAddress.parse(hik)!!.channel)
        assertEquals(8554, RecorderAddress.parse(hik)!!.rtspPort)
        assertEquals(RecorderType.Hikvision, detectRecorderType(hik))
        val dahua = "rtsp://10.0.0.6/cam/realmonitor?channel=4&subtype=1"
        assertEquals(4, RecorderAddress.parse(dahua)!!.channel)
        assertEquals(RecorderType.Dahua, detectRecorderType(dahua))
        assertNull(detectRecorderType("rtsp://10.0.0.7/stream1"))
    }

    @Test
    fun autoPicksXmeyeFromTheUrlWithoutProbing() = runBlocking {
        var probed = false
        val backend = PlaybackBackends(portOpen = { _, _ -> probed = true; false }).forCamera(camera(xmeyeUrl))
        assertEquals(RecorderType.Xmeye, backend.type)
        assertTrue(backend.canSearch)
        assertFalse(probed)
    }

    @Test
    fun autoFallsBackToTheXmeyePort() = runBlocking {
        val ports = mutableListOf<Int>()
        val backend = PlaybackBackends(portOpen = { _, port -> ports += port; true }).forCamera(camera("rtsp://10.0.0.7/stream1"))
        assertEquals(RecorderType.Xmeye, backend.type)
        assertEquals(listOf(Dvrip.DEFAULT_PORT), ports)
    }

    @Test
    fun autoWithoutAnyClueAsksForTheType() = runBlocking {
        try {
            PlaybackBackends(portOpen = { _, _ -> false }).forCamera(camera("rtsp://10.0.0.7/stream1"))
            fail("Expected an unsupported camera")
        } catch (e: PlaybackException) {
            assertEquals(PlaybackException.Kind.Unsupported, e.kind)
        }
    }

    @Test
    fun offTurnsPlaybackOff() = runBlocking {
        try {
            PlaybackBackends().forCamera(camera(xmeyeUrl).copy(recorderType = RecorderType.Off))
            fail("Expected playback to be off")
        } catch (e: PlaybackException) {
            assertEquals(PlaybackException.Kind.Unsupported, e.kind)
        }
    }

    @Test
    fun chosenTypeOverridesTheGuess() = runBlocking {
        val backend = PlaybackBackends().forCamera(camera(xmeyeUrl).copy(recorderType = RecorderType.Dahua))
        assertEquals(RecorderType.Dahua, backend.type)
        assertFalse(backend.canSearch)
    }

    @Test
    fun rtspBrandsBuildTimedUrlsWithCredentials() = runBlocking {
        val at = LocalDateTime.of(2026, 12, 2, 8, 5, 9)
        val hik = PlaybackBackends().forCamera(
            camera("rtsp://10.0.0.5/Streaming/Channels/201").copy(username = "admin", password = "p w"),
        )
        assertEquals(
            "rtsp://admin:p%20w@10.0.0.5/Streaming/tracks/201?starttime=20261202T080509Z",
            (hik.open(at, emptyList()) as PlaybackSource.Rtsp).url,
        )
        val dahua = PlaybackBackends().forCamera(camera("rtsp://10.0.0.6:5554/cam/realmonitor?channel=4&subtype=0"))
        assertEquals(
            "rtsp://10.0.0.6:5554/cam/playback?channel=4&subtype=0&starttime=2026_12_02_08_05_09",
            (dahua.open(at, emptyList()) as PlaybackSource.Rtsp).url,
        )
    }

    @Test
    fun xmeyeListsTheCamerasChannelWithItsCredentials() = runBlocking {
        val recorder = FakeRecorder { id, _ ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                Dvrip.FILE_QUERY -> listOf(
                    json(
                        id + 1,
                        """{"Ret":100,"OPFileQuery":[{"BeginTime":"2026-12-02 08:00:23","EndTime":"2026-12-02 08:03:30",
                        "FileLength":"0x10","FileName":"/idea0/2026-12-02/003/a.h264"}]}""",
                    ),
                )
                else -> emptyList()
            }
        }
        val backend = PlaybackBackends(transport = recorder).forCamera(camera(xmeyeUrl))
        val spans = backend.recordings(LocalDate.of(2026, 12, 2))
        assertEquals(listOf(RecordingSpan(LocalDateTime.of(2026, 12, 2, 8, 0, 23), LocalDateTime.of(2026, 12, 2, 8, 3, 30), "/idea0/2026-12-02/003/a.h264")), spans)
        val login = recorder.requests.first().second
        assertEquals("admin", login.getString("UserName"))
        assertEquals(Dvrip.sofiaHash("s@cret"), login.getString("PassWord"))
        // Channel 3 in the URL is channel index 2 on the wire.
        assertEquals(2, recorder.requests.first { it.first == Dvrip.FILE_QUERY }.second.getJSONObject("OPFileQuery").getInt("Channel"))
    }

    @Test
    fun xmeyeOpensTheFileHoldingTheTimeOrTheNextOne() = runBlocking {
        val backend = XmeyeBackend("dvr", 34567, 1, "admin", "pw")
        val day = LocalDateTime.of(2026, 12, 2, 8, 0)
        val spans = listOf(
            RecordingSpan(day, day.plusMinutes(3), "a"),
            RecordingSpan(day.plusMinutes(10), day.plusMinutes(12), "b"),
        )
        val inside = backend.open(day.plusMinutes(1), spans) as PlaybackSource.Xmeye
        assertEquals("a", inside.playback.file.fileName)
        assertEquals(day.plusMinutes(1), inside.start)
        val gap = backend.open(day.plusMinutes(5), spans) as PlaybackSource.Xmeye
        assertEquals("b", gap.playback.file.fileName)
        assertEquals(day.plusMinutes(10), gap.start)
        assertNull(backend.open(day.plusMinutes(30), spans))
    }

    private fun camera(url: String) = Camera(id = "c", name = "Cam", url = url)
}
