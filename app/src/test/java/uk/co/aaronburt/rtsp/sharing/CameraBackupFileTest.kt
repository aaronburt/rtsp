package uk.co.aaronburt.rtsp.sharing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import uk.co.aaronburt.rtsp.data.Camera

@RunWith(RobolectricTestRunner::class)
class CameraBackupFileTest {
    private val cameras = listOf(
        Camera(id = "1", name = "Front door", url = "rtsp://192.168.1.20:554/stream1", username = "admin", password = "s3cret"),
        Camera(
            id = "2", name = "Garden", url = "rtsp://192.168.1.21/live",
            subUrl = "rtsp://192.168.1.21/sub", favourite = true,
            remoteUrl = "rtsp://vpn.example/live", remoteSubUrl = "rtsp://vpn.example/sub", useRemote = true,
        ),
    )

    @Test
    fun aBackupFileRestoresTheSameCameras() {
        val password = "correct horse".toCharArray()
        val text = CameraBackupFile.encode(EncryptedCameraBackup.encode(cameras, password.copyOf()))
        val restored = EncryptedCameraBackup.decode(CameraBackupFile.parse(text), password)
        assertEquals(cameras.map { it.copy(id = "") }, restored)
    }

    @Test
    fun theFileDoesNotContainCredentialsInTheClear() {
        val text = CameraBackupFile.encode(EncryptedCameraBackup.encode(cameras, "pin1234567".toCharArray()))
        assertFalse(text.contains("s3cret"))
        assertFalse(text.contains("192.168.1.20"))
        assertTrue(text.startsWith("#"))
    }

    @Test
    fun windowsLineEndingsAndBlankLinesAreIgnored() {
        val pages = listOf("RTSPBACKUP1:a:1:2:abc", "RTSPBACKUP1:a:2:2:def")
        val text = CameraBackupFile.encode(pages).replace("\n", "\r\n") + "\r\n\r\n"
        assertEquals(pages, CameraBackupFile.parse(text))
    }

    @Test
    fun aFileWithNoBackupIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { CameraBackupFile.parse("# just a comment\n\n") }
        assertThrows(IllegalArgumentException::class.java) {
            CameraBackupFile.parse("x".repeat(CameraBackupFile.MAX_FILE_BYTES + 1))
        }
    }

    @Test
    fun fileNamesUseTheBackupExtension() {
        assertTrue(CameraBackupFile.fileName(0L).matches(Regex("rtsp-cameras-\\d{8}-\\d{4}\\.rtspbackup")))
    }
}
