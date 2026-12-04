package uk.co.aaronburt.rtsp.diagnostics

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogBufferTest {
    @Test
    fun `lines carry level and tag and are redacted`() {
        val log = LogBuffer(clock = { 0 })
        log.log(LogLevel.Warn, "Dlna", "refused rtsp://u:p@cam/x password=abc")
        val line = log.snapshot().single()
        assertTrue(line, line.contains("W/Dlna: refused rtsp://***@cam/x password=***"))
    }

    @Test
    fun `exceptions are summarised with their cause and redacted`() {
        val log = LogBuffer()
        log.log(LogLevel.Error, "T", "boom", RuntimeException("outer token=zzz", IllegalStateException("inner")))
        val text = log.text()
        assertTrue(text.contains("RuntimeException: outer token=***"))
        assertTrue(text.contains("<- IllegalStateException: inner"))
        assertFalse(text.contains("zzz"))
    }

    @Test
    fun `only the newest lines are kept`() {
        val log = LogBuffer(maxLines = 3)
        repeat(5) { log.log(LogLevel.Info, "T", "line $it") }
        assertEquals(3, log.snapshot().size)
        assertTrue(log.snapshot().first().endsWith("line 2"))
    }

    @Test
    fun `the mirror receives redacted text`() {
        val log = LogBuffer()
        val seen = mutableListOf<String>()
        log.mirror = { _, _, message -> seen += message }
        log.log(LogLevel.Info, "T", "password=hunter2")
        assertEquals(listOf("password=***"), seen)
    }

    @Test
    fun `the log survives a restart and rolls over`() {
        val dir = Files.createTempDirectory("applog").toFile()
        try {
            val first = LogBuffer(maxFileBytes = 200)
            first.attach(dir)
            repeat(10) { first.log(LogLevel.Info, "T", "message number $it with some padding") }
            first.flush()
            assertTrue(File(dir, "app.log.1").exists())

            val second = LogBuffer()
            second.attach(dir)
            assertTrue(second.text().contains("message number 9"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `clear empties memory and files`() {
        val dir = Files.createTempDirectory("applog").toFile()
        try {
            val log = LogBuffer()
            log.attach(dir)
            log.log(LogLevel.Info, "T", "hello")
            log.clear()
            log.flush()
            assertTrue(log.snapshot().isEmpty())
            assertEquals("", File(dir, "app.log").readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
