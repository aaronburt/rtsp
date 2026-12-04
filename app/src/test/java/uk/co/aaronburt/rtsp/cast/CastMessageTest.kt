package uk.co.aaronburt.rtsp.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CastMessageTest {
    @Test
    fun encodesTheCastMessageProtobuf() {
        val encoded = CastMessage("s", "d", "n", "{}").encode()
        val body = byteArrayOf(
            0x08, 0x00,
            0x12, 0x01, 's'.code.toByte(),
            0x1A, 0x01, 'd'.code.toByte(),
            0x22, 0x01, 'n'.code.toByte(),
            0x28, 0x00,
            0x32, 0x02, '{'.code.toByte(), '}'.code.toByte(),
        )
        assertArrayEquals(byteArrayOf(0, 0, 0, body.size.toByte()) + body, encoded)
    }

    @Test
    fun roundTripsLongPayloads() {
        val message = CastMessage("sender-0", "receiver-0", "urn:x-cast:com.google.cast.media", "x".repeat(1_000))
        val encoded = message.encode()
        assertEquals(message, CastMessage.decode(encoded.copyOfRange(4, encoded.size)))
    }

    @Test
    fun skipsFieldsItDoesNotUse() {
        // A binary payload (field 7) and an unknown fixed32 field are skipped.
        val bytes = byteArrayOf(0x22, 0x01, 'n'.code.toByte(), 0x3A, 0x02, 1, 2, 0x45, 1, 2, 3, 4)
        assertEquals("n", CastMessage.decode(bytes).namespace)
    }
}
