package uk.co.aaronburt.rtsp.playback.xmeye

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Wire format of the DVR-IP protocol ("Sofia") spoken by Xiongmai/XMEye recorders and their rebadges
 * (Floureon and many others) on TCP port 34567. Every message is a 20-byte little-endian header followed by
 * a payload: JSON terminated by "\n\0" for commands, raw bytes for media.
 *
 * Message ids and field names follow OpenIPC's python-dvr, which is the best public description.
 */
object Dvrip {
    const val DEFAULT_PORT = 34567
    const val HEADER_SIZE = 20

    const val LOGIN = 1000
    const val KEEP_ALIVE = 1006
    const val SYSTEM_INFO = 1020
    const val PLAYBACK = 1420
    const val PLAYBACK_CLAIM = 1424
    const val PLAYBACK_DATA = 1426
    const val FILE_QUERY = 1440

    /**
     * Messages that carry playback media. Aaron's recorder (firmware V4.02.R11) sends it as 1422, the
     * reply id of [PLAYBACK]; python-dvr documents 1426. Either arrives empty to end the playback.
     */
    val PLAYBACK_MEDIA_IDS = setOf(PLAYBACK + 2, PLAYBACK_DATA)

    const val RET_OK = 100

    /** Codes that mean the request worked. 515 is "upgrade successful", which some firmware sends on login. */
    val OK_CODES = setOf(100, 150, 515)

    /** Codes for a wrong user name or password. Xiongmai firmware uses 203; the protocol document lists 106. */
    val BAD_LOGIN_CODES = setOf(106, 203, 205)

    val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun formatTime(time: LocalDateTime): String = time.withNano(0).format(TIME_FORMAT)

    fun parseTime(text: String): LocalDateTime? =
        runCatching { LocalDateTime.parse(text.trim(), TIME_FORMAT) }.getOrNull()

    fun sessionId(session: Int): String = "0x%08X".format(session)

    /** The recorder's password hash: MD5, then each pair of bytes summed and mapped onto 62 characters. */
    fun sofiaHash(password: String): String {
        val md5 = MessageDigest.getInstance("MD5").digest(password.toByteArray(Charsets.UTF_8))
        val chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        return buildString(8) {
            for (i in md5.indices step 2) {
                append(chars[((md5[i].toInt() and 0xFF) + (md5[i + 1].toInt() and 0xFF)) % 62])
            }
        }
    }

    fun header(session: Int, sequence: Int, messageId: Int, length: Int): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(0xFF.toByte())
            put(0)
            put(0)
            put(0)
            putInt(session)
            putInt(sequence)
            put(0)
            put(0)
            putShort(messageId.toShort())
            putInt(length)
        }.array()

    /** A JSON command ready to send: header, JSON text, then the "\n\0" terminator the firmware expects. */
    fun command(session: Int, sequence: Int, messageId: Int, json: String): ByteArray {
        val body = json.toByteArray(Charsets.UTF_8)
        return header(session, sequence, messageId, body.size + 2) + body + byteArrayOf(0x0A, 0x00)
    }

    data class Header(val session: Int, val sequence: Int, val messageId: Int, val length: Int)

    fun parseHeader(bytes: ByteArray): Header {
        if (bytes.size < HEADER_SIZE || bytes[0] != 0xFF.toByte()) throw IOException("Not a DVR-IP message")
        val buffer = ByteBuffer.wrap(bytes, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val session = buffer.getInt(4)
        val sequence = buffer.getInt(8)
        val messageId = buffer.getShort(14).toInt() and 0xFFFF
        val length = buffer.getInt(16)
        if (length < 0 || length > MAX_PAYLOAD) throw IOException("DVR-IP message too large ($length bytes)")
        return Header(session, sequence, messageId, length)
    }

    /** The JSON text of a command reply, without the terminator or stray control bytes some firmware adds. */
    fun jsonText(payload: ByteArray): String {
        val kept = payload.filter { (it.toInt() and 0xFF) >= 0x20 || it == 0x09.toByte() || it == 0x0A.toByte() || it == 0x0D.toByte() }
        // Device strings (channel titles) are often GBK or Latin-1 rather than UTF-8; Latin-1 never fails.
        return String(kept.toByteArray(), Charsets.ISO_8859_1).trim()
    }

    private const val MAX_PAYLOAD = 16 * 1024 * 1024
}

/** A recording file as listed by OPFileQuery, in the recorder's own wall-clock time. */
data class DvripFile(
    val fileName: String,
    val begin: LocalDateTime,
    val end: LocalDateTime,
    val sizeKb: Long?,
)

class DvripException(message: String, val code: Int? = null, val kind: Kind = Kind.Protocol, cause: Throwable? = null) :
    IOException(message, cause) {
    enum class Kind { BadLogin, Network, Protocol }
}
