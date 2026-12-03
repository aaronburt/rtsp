package uk.co.aaronburt.rtsp.playback.xmeye

import java.time.LocalDateTime
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DvripClientTest {
    @Test
    fun sofiaHashMatchesPythonDvr() {
        assertEquals("tlJwpbo6", Dvrip.sofiaHash(""))
        assertEquals("6QNMIQGe", Dvrip.sofiaHash("admin"))
        assertEquals("wNidrYHU", Dvrip.sofiaHash("p@ss"))
    }

    @Test
    fun commandHeaderIsLittleEndianWithTerminator() {
        val bytes = Dvrip.command(session = 0x11, sequence = 2, messageId = 1440, json = "{}")
        assertEquals(Dvrip.HEADER_SIZE + 4, bytes.size)
        val header = Dvrip.parseHeader(bytes)
        assertEquals(0x11, header.session)
        assertEquals(2, header.sequence)
        assertEquals(1440, header.messageId)
        assertEquals(4, header.length)
        assertArrayEquals(byteArrayOf('{'.code.toByte(), '}'.code.toByte(), 0x0A, 0x00), bytes.copyOfRange(20, 24))
    }

    @Test
    fun loginSendsTheHashAndKeepsTheSession() {
        val recorder = FakeRecorder { id, _ ->
            listOf(json(id + 1, """{ "AliveInterval" : 21, "ChannelNum" : 4, "DeviceType " : "HVR", "Ret" : 100, "SessionID" : "0x0000002A" }"""))
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "admin")
        assertEquals(0x2A, client.session)
        assertEquals(21, client.aliveIntervalSeconds)
        val (id, body) = recorder.requests.single()
        assertEquals(Dvrip.LOGIN, id)
        assertEquals("6QNMIQGe", body.getString("PassWord"))
        assertEquals("admin", body.getString("UserName"))
    }

    @Test
    fun wrongPasswordIsReportedAsBadLogin() {
        // Aaron's Floureon answers a wrong password with Ret 203.
        val recorder = FakeRecorder { id, _ -> listOf(json(id + 1, """{"AliveInterval":0,"Ret":203}""")) }
        try {
            DvripClient("dvr", transport = recorder).login("admin", "")
            fail("Expected a bad login")
        } catch (e: DvripException) {
            assertEquals(DvripException.Kind.BadLogin, e.kind)
            assertEquals(203, e.code)
        }
    }

    @Test
    fun findFilesPagesThroughFullResults() {
        val day = LocalDateTime.of(2026, 12, 2, 0, 0)
        // 64 files on the first page, then the rest; the second query starts from the last file's start.
        val first = (0 until 64).map { file(day.plusMinutes(it.toLong())) }
        val second = listOf(first.last(), file(day.plusMinutes(64)), file(day.plusMinutes(65)))
        var page = 0
        val recorder = FakeRecorder { id, _ ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11","AliveInterval":20}"""))
                Dvrip.FILE_QUERY -> {
                    val items = if (page++ == 0) first else second
                    listOf(json(id + 1, JSONObject().put("Ret", 100).put("OPFileQuery", org.json.JSONArray(items)).toString()))
                }
                else -> emptyList()
            }
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "pw")
        val files = client.findFiles(1, day, day.withHour(23).withMinute(59).withSecond(59))
        assertEquals(66, files.size)
        assertEquals("/idea0/2026-12-02/002/00.00.00-00.01.00[R][@1][0].h264", files.first().fileName)
        val queries = recorder.requests.filter { it.first == Dvrip.FILE_QUERY }.map { it.second.getJSONObject("OPFileQuery") }
        assertEquals(2, queries.size)
        assertEquals(1, queries[0].getInt("Channel"))
        assertEquals("2026-12-02 00:00:00", queries[0].getString("BeginTime"))
        assertEquals("2026-12-02 01:03:00", queries[1].getString("BeginTime"))
    }

    @Test
    fun noFilesIsAnEmptyList() {
        val recorder = FakeRecorder { id, _ ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                else -> listOf(json(id + 1, """{"Ret":119}"""))
            }
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "pw")
        val day = LocalDateTime.of(2026, 12, 2, 0, 0)
        assertTrue(client.findFiles(0, day, day.plusDays(1)).isEmpty())
    }

    @Test
    fun playbackJoinsMediaMessagesAndStopsAtTheEmptyOne() {
        val file = DvripFile("/idea0/a.h264", LocalDateTime.of(2026, 12, 2, 8, 31, 24), LocalDateTime.of(2026, 12, 2, 8, 36, 57), null)
        val recorder = FakeRecorder { id, body ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                Dvrip.PLAYBACK_CLAIM -> listOf(json(id + 1, """{"Ret":100}"""))
                // As Aaron's recorder does: media arrives as message 1422, then an empty 1422 ends it.
                Dvrip.PLAYBACK -> if (body.getJSONObject("OPPlayBack").getString("Action") == "Start") {
                    listOf(1422 to byteArrayOf(1, 2, 3), json(1007, """{"Ret":100}"""), 1422 to byteArrayOf(4, 5), 1422 to ByteArray(0))
                } else {
                    emptyList()
                }
                else -> emptyList()
            }
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "pw")
        val stream = client.openPlayback(file, file.begin.plusSeconds(60))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), stream.readBytes())
        stream.close()
        val actions = recorder.requests.filter { it.first in setOf(Dvrip.PLAYBACK, Dvrip.PLAYBACK_CLAIM) }
            .map { it.second.getJSONObject("OPPlayBack") }
        assertEquals(listOf("Claim", "Start", "Stop"), actions.map { it.getString("Action") })
        assertEquals("2026-12-02 08:32:24", actions[0].getString("StartTime"))
        assertEquals("/idea0/a.h264", actions[0].getJSONObject("Parameter").getString("FileName"))
        assertEquals("ByName", actions[0].getJSONObject("Parameter").getString("PlayMode"))
    }

    @Test
    fun mediaThatStartsWithABraceIsStillMedia() {
        // A recorder cuts its media messages at arbitrary bytes, so some begin with '{' like a JSON reply.
        // They are told apart by their message id, so none may be dropped or taken for a command reply.
        val file = DvripFile("/idea0/a.h264", LocalDateTime.of(2026, 12, 2, 8, 31, 24), LocalDateTime.of(2026, 12, 2, 8, 36, 57), null)
        val chunks = listOf(
            "{\"Ret\":100}".toByteArray(),
            byteArrayOf('{'.code.toByte(), 0, 0, 1, 0xFD.toByte()),
            "{\"Ret\":203}".toByteArray(),
            byteArrayOf('{'.code.toByte()),
        )
        val recorder = FakeRecorder { id, body ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                Dvrip.PLAYBACK_CLAIM -> listOf(json(id + 1, """{"Ret":100}"""))
                Dvrip.PLAYBACK -> if (body.getJSONObject("OPPlayBack").getString("Action") == "Start") {
                    chunks.map { 1422 to it } + (1422 to ByteArray(0))
                } else {
                    emptyList()
                }
                else -> emptyList()
            }
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "pw")
        val stream = client.openPlayback(file, file.begin)
        assertArrayEquals(chunks.reduce(ByteArray::plus), stream.readBytes())
    }

    @Test
    fun aJsonReplyDuringPlaybackIsStillChecked() {
        val file = DvripFile("/idea0/a.h264", LocalDateTime.of(2026, 12, 2, 8, 31, 24), LocalDateTime.of(2026, 12, 2, 8, 36, 57), null)
        val recorder = FakeRecorder { id, body ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                Dvrip.PLAYBACK_CLAIM -> listOf(json(id + 1, """{"Ret":100}"""))
                Dvrip.PLAYBACK -> if (body.getJSONObject("OPPlayBack").getString("Action") == "Start") {
                    listOf(1422 to byteArrayOf(1, 2), json(1421, """{"Ret":104}"""))
                } else {
                    emptyList()
                }
                else -> emptyList()
            }
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "pw")
        try {
            client.openPlayback(file, file.begin).readBytes()
            fail("Expected the recorder's error")
        } catch (e: DvripException) {
            assertEquals(104, e.code)
        }
    }

    @Test
    fun refusedClaimFails() {
        val recorder = FakeRecorder { id, _ ->
            when (id) {
                Dvrip.LOGIN -> listOf(json(id + 1, """{"Ret":100,"SessionID":"0x11"}"""))
                else -> listOf(json(id + 1, """{"Ret":103}"""))
            }
        }
        val client = DvripClient("dvr", transport = recorder)
        client.login("admin", "pw")
        val now = LocalDateTime.of(2026, 12, 2, 8, 0)
        try {
            client.openPlayback(DvripFile("x", now, now.plusMinutes(1), null), now)
            fail("Expected the claim to fail")
        } catch (e: DvripException) {
            assertEquals(103, e.code)
        }
        assertFalse(recorder.requests.any { it.first == Dvrip.PLAYBACK })
    }

    @Test
    fun parsesAaronsFileListing() {
        val reply = JSONObject(
            """{"Ret":100,"OPFileQuery":[{"BeginTime":"2026-12-02 08:00:23","DiskNo":0,"EndTime":"2026-12-02 08:03:30",
            "FileLength":"0x0001411A","FileName":"/idea0/2026-12-02/001/08.00.23-08.03.30[R][@2946b][3].h264","SerialNo":0}]}""",
        )
        val file = DvripClient.parseFiles(reply).single()
        assertEquals(LocalDateTime.of(2026, 12, 2, 8, 0, 23), file.begin)
        assertEquals(LocalDateTime.of(2026, 12, 2, 8, 3, 30), file.end)
        assertEquals(0x1411AL, file.sizeKb)
    }

    private fun file(begin: LocalDateTime) = JSONObject()
        .put("BeginTime", Dvrip.formatTime(begin))
        .put("EndTime", Dvrip.formatTime(begin.plusMinutes(1)))
        .put("FileLength", "0x00000010")
        .put("FileName", "/idea0/2026-12-02/002/%02d.%02d.00-%02d.%02d.00[R][@1][0].h264".format(
            begin.hour, begin.minute, begin.plusMinutes(1).hour, begin.plusMinutes(1).minute,
        ))
}
