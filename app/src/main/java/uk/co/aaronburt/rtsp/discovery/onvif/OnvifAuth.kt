package uk.co.aaronburt.rtsp.discovery.onvif

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64

data class OnvifCredentials(val username: String, val password: String) {
    val isBlank: Boolean get() = username.isBlank()
}

/** WS-Security UsernameToken with a password digest, which ONVIF devices accept for authenticated calls. */
object WsSecurity {
    private const val SECEXT = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
    private const val UTILITY = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd"
    private const val DIGEST_TYPE =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest"
    private const val BASE64_TYPE =
        "http://docs.oasis-open.org/wss/2004/01/oasis-200401-soap-message-security-1.0#Base64Binary"

    private val random = SecureRandom()

    fun newNonce(): ByteArray = ByteArray(16).also(random::nextBytes)

    /** Base64(SHA-1(nonce + created + password)), as the UsernameToken profile defines it. */
    fun passwordDigest(nonce: ByteArray, created: String, password: String): String {
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(nonce)
        sha1.update(created.toByteArray(Charsets.UTF_8))
        sha1.update(password.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sha1.digest())
    }

    fun created(now: Instant): String = now.truncatedTo(ChronoUnit.SECONDS).toString()

    fun header(credentials: OnvifCredentials, now: Instant, nonce: ByteArray = newNonce()): String {
        val created = created(now)
        val digest = passwordDigest(nonce, created, credentials.password)
        val encodedNonce = Base64.getEncoder().encodeToString(nonce)
        return "<s:Header><wsse:Security s:mustUnderstand=\"1\" xmlns:wsse=\"$SECEXT\" xmlns:wsu=\"$UTILITY\">" +
            "<wsse:UsernameToken><wsse:Username>${OnvifXml.escape(credentials.username)}</wsse:Username>" +
            "<wsse:Password Type=\"$DIGEST_TYPE\">$digest</wsse:Password>" +
            "<wsse:Nonce EncodingType=\"$BASE64_TYPE\">$encodedNonce</wsse:Nonce>" +
            "<wsu:Created>$created</wsu:Created></wsse:UsernameToken></wsse:Security></s:Header>"
    }
}

/** HTTP Digest authentication (RFC 7616), which some cameras require on top of, or instead of, WS-Security. */
object HttpDigest {
    private val param = Regex("""(\w+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^\s,]+))""")

    /** Reads a `Digest …` challenge into its parameters, or null when it is not a Digest challenge. */
    fun parseChallenge(header: String): Map<String, String>? {
        val trimmed = header.trim()
        if (!trimmed.startsWith("Digest", ignoreCase = true)) return null
        return param.findAll(trimmed.substring(6)).associate { match ->
            match.groupValues[1].lowercase() to (match.groups[2]?.value ?: match.groupValues[3])
        }
    }

    fun authorization(
        method: String,
        uri: String,
        username: String,
        password: String,
        challenge: Map<String, String>,
        cnonce: String = newCnonce(),
        nonceCount: Int = 1,
    ): String {
        val realm = challenge["realm"].orEmpty()
        val nonce = challenge["nonce"].orEmpty()
        val algorithm = challenge["algorithm"] ?: "MD5"
        val hashName = if (algorithm.startsWith("SHA-256", ignoreCase = true)) "SHA-256" else "MD5"
        fun hash(value: String) = hex(MessageDigest.getInstance(hashName).digest(value.toByteArray(Charsets.UTF_8)))

        var ha1 = hash("$username:$realm:$password")
        if (algorithm.endsWith("-sess", ignoreCase = true)) ha1 = hash("$ha1:$nonce:$cnonce")
        val ha2 = hash("$method:$uri")
        val qop = challenge["qop"]?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }
        val nc = "%08x".format(nonceCount)
        val response = if (qop != null) hash("$ha1:$nonce:$nc:$cnonce:$qop:$ha2") else hash("$ha1:$nonce:$ha2")

        return buildString {
            append("Digest username=\"").append(username).append("\", realm=\"").append(realm)
            append("\", nonce=\"").append(nonce).append("\", uri=\"").append(uri)
            append("\", response=\"").append(response).append('"')
            challenge["algorithm"]?.let { append(", algorithm=").append(it) }
            challenge["opaque"]?.let { append(", opaque=\"").append(it).append('"') }
            if (qop != null) append(", qop=").append(qop).append(", nc=").append(nc).append(", cnonce=\"").append(cnonce).append('"')
        }
    }

    private fun newCnonce(): String = hex(ByteArray(8).also(SecureRandom()::nextBytes))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
