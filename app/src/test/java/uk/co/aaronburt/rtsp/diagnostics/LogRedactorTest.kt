package uk.co.aaronburt.rtsp.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {
    private fun assertHidden(input: String, vararg secrets: String) {
        val out = LogRedactor.redact(input)
        secrets.forEach { assertFalse("'$it' leaked in: $out", out.contains(it)) }
    }

    @Test
    fun `credentials in an rtsp url are removed but the host stays`() {
        val out = LogRedactor.redact("Loading rtsp://admin:s3cret@192.168.1.10:554/stream1")
        assertEquals("Loading rtsp://***@192.168.1.10:554/stream1", out)
    }

    @Test
    fun `user only url is removed`() {
        assertEquals("rtsp://***@cam/x", LogRedactor.redact("rtsp://admin@cam/x"))
    }

    @Test
    fun `query string secrets are removed`() {
        assertHidden("GET /snap?user=a&password=hunter2&token=abc123 HTTP/1.1", "hunter2", "abc123")
        assertTrue(LogRedactor.redact("GET /snap?password=hunter2&x=1").contains("x=1"))
    }

    @Test
    fun `json password fields are removed`() {
        assertHidden("""{"UserName":"admin","PassWord":"tlJwpbo6","EncryptType":"MD5"}""", "tlJwpbo6")
        assertTrue(LogRedactor.redact("""{"PassWord":"x","Ret":100}""").contains(""""Ret":100"""))
    }

    @Test
    fun `ws security elements are removed`() {
        val xml = "<wsse:Password Type=\"digest\">abcDEF==</wsse:Password><wsse:Nonce>n0nc3==</wsse:Nonce>"
        assertHidden(xml, "abcDEF", "n0nc3")
    }

    @Test
    fun `authorization headers are removed`() {
        assertHidden("Authorization: Digest username=\"admin\", response=\"deadbeef\"", "admin", "deadbeef")
        assertHidden("authorization: Basic YWRtaW46c2VjcmV0", "YWRtaW46c2VjcmV0")
    }

    @Test
    fun `digest parameters outside a header are removed`() {
        assertHidden("""Digest username="bob", realm="cam", nonce="abc", response="def"""", "bob", "abc\"", "def")
    }

    @Test
    fun `cast server path token is removed`() {
        val out = LogRedactor.redact("GET /0123456789abcdef01234567/live.ts HTTP/1.1")
        assertEquals("GET /***/live.ts HTTP/1.1", out)
    }

    @Test
    fun `ordinary text and similar words are left alone`() {
        val text = "Playback passed: transport=TCP latency=300ms author=kodi 192.168.1.5:8080"
        assertEquals(text, LogRedactor.redact(text))
    }

    @Test
    fun `redaction is idempotent`() {
        val once = LogRedactor.redact("rtsp://a:b@h/p?password=x")
        assertEquals(once, LogRedactor.redact(once))
    }
}
