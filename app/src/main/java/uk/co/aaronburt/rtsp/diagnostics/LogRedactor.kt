package uk.co.aaronburt.rtsp.diagnostics

/**
 * Removes secrets from log text before it is stored or shared: passwords and user names in URLs,
 * password/token fields (query strings, JSON, XML, headers) and the random path token of the cast server.
 * Camera credentials are stored encrypted, so none of them may reach the log in the clear.
 */
object LogRedactor {
    const val MASK = "***"

    private val urlUserInfo = Regex("""([A-Za-z][A-Za-z0-9+.-]*://)[^/\s@"'<>]+@""")
    private val secretWords = "password|passwd|pwd|passcode|token|secret|api[_-]?key|access[_-]?key|session[_-]?id|signature|authorization|cookie|nonce"
    // A whole name that holds a secret: userPassword, auth_token, X-Api-Key, or exactly pass, sig or auth.
    private val secretKeys = "[\\w-]*(?:$secretWords)[\\w-]*|pass|sig|auth"
    // key=value or key: value, in query strings, headers and plain text.
    private val keyValue = Regex("""(?i)\b($secretKeys)(\s*[=:]\s*)(?!\*\*\*)(?:"[^"]*"|'[^']*'|[^\s&,;"'<>]+)""")
    // JSON: "PassWord" : "x"
    private val jsonField = Regex("""(?i)("(?:$secretKeys)"\s*:\s*)"[^"]*"""")
    // XML: <wsse:Password ...>x</wsse:Password>
    private val xmlElement = Regex("""(?i)(<(?:[\w-]+:)?[\w-]*(?:password|nonce|secret)[\w-]*(?:\s[^>]*)?>)[^<]+(</)""")
    // HTTP Digest/Basic: Authorization: Digest username="x", response="y"
    private val authHeader = Regex("""(?i)(authorization\s*:\s*)[^\r\n]+""")
    private val digestParam = Regex("""(?i)\b(username|response|cnonce|nonce)(\s*=\s*)"[^"]*"""")
    // The cast server puts a random 24 digit hex token in every path.
    private val castToken = Regex("""/[0-9a-f]{24}/""")

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = urlUserInfo.replace(text) { "${it.groupValues[1]}$MASK@" }
        out = authHeader.replace(out) { "${it.groupValues[1]}$MASK" }
        out = digestParam.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}\"$MASK\"" }
        out = jsonField.replace(out) { "${it.groupValues[1]}\"$MASK\"" }
        out = xmlElement.replace(out) { "${it.groupValues[1]}$MASK${it.groupValues[2]}" }
        out = keyValue.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        out = castToken.replace(out, "/$MASK/")
        return out
    }
}
