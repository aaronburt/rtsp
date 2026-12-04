package uk.co.aaronburt.rtsp.discovery.onvif

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

class OnvifException(message: String, val kind: Kind, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind {
        /** The camera refused the username and password, or needs them. */
        Unauthorized,

        /** The camera answered with a SOAP fault, for example an unsupported operation. */
        Fault,

        /** The camera could not be reached or did not answer in time. */
        Network,

        /** The camera answered with something that is not a usable SOAP response. */
        BadResponse,
    }
}

/**
 * Sends SOAP 1.2 requests to an ONVIF service. Authenticated calls carry a WS-Security UsernameToken,
 * and if the camera answers 401 with a Digest challenge the call is retried with HTTP Digest as well.
 *
 * [clockOffset] is the camera's clock minus ours. Cameras reject a UsernameToken whose Created time is
 * far from their own clock, so [OnvifDevice.syncClock] sets it before the first authenticated call.
 * Some cameras (TP-Link Tapo among them) check Created against their local time rather than UTC, so
 * when a token is refused the call is retried once with each of [alternativeClockOffsets], and the
 * offset that works is kept for later calls.
 *
 * Every attempt carries a fresh nonce: cameras with replay protection refuse a nonce they have seen.
 */
class OnvifSoapClient(
    private val credentials: OnvifCredentials?,
    private val timeoutMs: Int = 5_000,
    private val now: () -> Instant = Instant::now,
) {
    @Volatile
    var clockOffset: Duration = Duration.ZERO

    @Volatile
    var alternativeClockOffsets: List<Duration> = emptyList()

    /** Calls [url] with [body] inside a SOAP envelope and returns the response's Body element. */
    suspend fun call(url: String, body: String, authenticate: Boolean = true): Element = withContext(Dispatchers.IO) {
        val creds = credentials?.takeIf { authenticate && !it.isBlank }
            ?: return@withContext attempt(url, body, null, Duration.ZERO)
        val offsets = (listOf(clockOffset) + alternativeClockOffsets).distinct()
        var refused: OnvifException? = null
        for (offset in offsets) {
            try {
                return@withContext attempt(url, body, creds, offset).also { clockOffset = offset }
            } catch (e: OnvifException) {
                if (e.kind != OnvifException.Kind.Unauthorized) throw e
                refused = refused ?: e
            }
        }
        throw refused!!
    }

    private fun attempt(url: String, body: String, creds: OnvifCredentials?, offset: Duration): Element {
        // A new envelope, and so a new nonce, for every request, including the HTTP Digest retry.
        fun envelope() = envelope(creds?.let { WsSecurity.header(it, now().plus(offset)) }.orEmpty(), body)

        var response = post(url, envelope(), authorization = null)
        if (response.code == HttpURLConnection.HTTP_UNAUTHORIZED && creds != null) {
            val challenge = response.challenges.firstNotNullOfOrNull(HttpDigest::parseChallenge)
            if (challenge != null) {
                val uri = URL(url).let { it.file.ifEmpty { "/" } }
                val authorization = HttpDigest.authorization("POST", uri, creds.username, creds.password, challenge)
                response = post(url, envelope(), authorization)
            }
        }
        if (response.code == HttpURLConnection.HTTP_UNAUTHORIZED || response.code == HttpURLConnection.HTTP_FORBIDDEN) {
            AppLog.w("Onvif", "Camera refused the credentials (HTTP ${response.code}, clock offset ${offset.seconds}s)")
            throw OnvifException("Camera rejected the username or password", OnvifException.Kind.Unauthorized)
        }

        val root = runCatching { OnvifXml.parse(response.body) }.getOrElse {
            throw OnvifException("Camera sent an unreadable response (HTTP ${response.code})", OnvifException.Kind.BadResponse, it)
        }
        val responseBody = root.child("Body")
            ?: throw OnvifException("Camera sent a response without a SOAP body", OnvifException.Kind.BadResponse)
        responseBody.child("Fault")?.let {
            AppLog.w("Onvif", "SOAP fault: ${faultException(it).message}")
            throw faultException(it)
        }
        if (response.code !in 200..299) {
            throw OnvifException("Camera answered HTTP ${response.code}", OnvifException.Kind.BadResponse)
        }
        return responseBody
    }

    private class HttpResponse(val code: Int, val body: String, val challenges: List<String>)

    private fun post(url: String, envelope: String, authorization: String?): HttpResponse {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw OnvifException("Invalid ONVIF address $url", OnvifException.Kind.BadResponse, e)
        }
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
            // A new connection for every request: Tapo cameras accept the first authenticated request on a
            // kept-alive connection and refuse every later one with ter:NotAuthorized.
            connection.setRequestProperty("Connection", "close")
            authorization?.let { connection.setRequestProperty("Authorization", it) }
            val bytes = envelope.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            AppLog.d("Onvif", "POST ${url.substringAfter("://")} -> HTTP $code${if (authorization != null) " (digest)" else ""}")
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            val challenges = connection.headerFields.entries
                .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
                .flatMap { it.value }
            return HttpResponse(code, text, challenges)
        } catch (e: OnvifException) {
            throw e
        } catch (e: IOException) {
            AppLog.w("Onvif", "POST ${url.substringAfter("://")} failed", e)
            throw OnvifException("Could not reach the camera's ONVIF service", OnvifException.Kind.Network, e)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val NAMESPACES =
            "xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" " +
                "xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\" " +
                "xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\" " +
                "xmlns:tptz=\"http://www.onvif.org/ver20/ptz/wsdl\" " +
                "xmlns:tt=\"http://www.onvif.org/ver10/schema\""

        fun envelope(header: String, body: String): String =
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><s:Envelope $NAMESPACES>$header<s:Body>$body</s:Body></s:Envelope>"

        private val authFaults = listOf("notauthorized", "failedauthentication", "not authorized", "unauthorized", "authority failure")

        internal fun faultException(fault: Element): OnvifException {
            val codes = fault.descendants("Value").map { it.text }
            val reason = fault.descendant("Text")?.text ?: fault.descendant("faultstring")?.text ?: "SOAP fault"
            val haystack = (codes + reason).joinToString(" ").lowercase()
            val kind = if (authFaults.any { it in haystack }) OnvifException.Kind.Unauthorized else OnvifException.Kind.Fault
            val message = if (kind == OnvifException.Kind.Unauthorized) "Camera rejected the username or password" else reason
            return OnvifException(message, kind)
        }
    }
}
