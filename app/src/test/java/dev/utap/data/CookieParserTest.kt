package dev.utap.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CookieParserTest {
    @Test fun multipleHeaderLinesKeepOrderAndEmbeddedEquals() {
        val headers = "Cookie: sid=a=b==; empty=; invalid\r\nOther: ignore=true\r\ncOoKiE: sid=second; =bad"
        assertEquals(listOf(RequestCookie("sid", "a=b=="), RequestCookie("empty", ""),
            RequestCookie("sid", "second")), CookieParser.parseRequestCookies(headers))
    }

    @Test fun responseAttributesAndPacketCount() {
        val raw = "session=a==; DOMAIN=.example.test; Path=/api; Max-Age=3600; " +
            "Expires=Wed, 09 Jun 2027 10:18:14 GMT; SameSite=Lax; HttpOnly; secure"
        val packet = Packet(id = 1, app = "", host = "", path = "/", method = "GET", bytes = 0,
            pid = 0, request = "", requestHeaders = "Cookie: a=b", responseHeaders =
                "HTTP/1.1 200 OK\nSet-Cookie: $raw\nset-cookie: b=\nSet-Cookie: malformed")
        val parsed = CookieParser.parse(packet)
        assertEquals(3, parsed.totalCount)
        assertEquals(listOf(ResponseCookie("session", "a==", ".example.test", "/api",
            "Wed, 09 Jun 2027 10:18:14 GMT", "3600", "Lax", httpOnly = true, secure = true, raw = raw),
            ResponseCookie("b", "", raw = "b=")), parsed.response)
    }
}
