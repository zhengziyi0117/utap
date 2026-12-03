package dev.utap.data

data class RequestCookie(val name: String, val value: String)

data class ResponseCookie(
    val name: String, val value: String, val domain: String = "", val path: String = "",
    val expires: String = "", val maxAge: String = "", val sameSite: String = "",
    val httpOnly: Boolean = false, val secure: Boolean = false, val raw: String = "",
)

data class PacketCookies(val request: List<RequestCookie>, val response: List<ResponseCookie>) {
    val totalCount: Int get() = request.size + response.size
}

object CookieParser {
    fun parse(packet: Packet): PacketCookies = PacketCookies(
        parseRequestCookies(packet.requestHeaders), parseResponseCookies(packet.responseHeaders),
    )

    private fun values(headers: String, name: String) = headers.lineSequence()
        .takeWhile { it.isNotBlank() }
        .filter { it.contains(':') && it.substringBefore(':').trim().equals(name, true) }
        .map { it.substringAfter(':').trim() }

    private fun pair(entry: String): RequestCookie? {
        val separator = entry.indexOf('=')
        if (separator < 1) return null
        val name = entry.substring(0, separator).trim()
        return if (name.isEmpty()) null else RequestCookie(name, entry.substring(separator + 1).trim())
    }

    fun parseRequestCookies(requestHeaders: String): List<RequestCookie> =
        values(requestHeaders, "Cookie").flatMap { it.splitToSequence(';') }.mapNotNull(::pair).toList()

    fun parseResponseCookies(responseHeaders: String): List<ResponseCookie> =
        values(responseHeaders, "Set-Cookie").mapNotNull { raw ->
            val parts = raw.split(';')
            val cookie = pair(parts.first()) ?: return@mapNotNull null
            val attributes = parts.drop(1).associate {
                it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim()
            }
            ResponseCookie(cookie.name, cookie.value, attributes["domain"].orEmpty(),
                attributes["path"].orEmpty(), attributes["expires"].orEmpty(),
                attributes["max-age"].orEmpty(), attributes["samesite"].orEmpty(),
                "httponly" in attributes, "secure" in attributes, raw)
        }.toList()
}
