package dev.utap.data

import org.junit.Assert.*
import org.junit.Test

class CurlParserTest {
    private val url = "https://example.test/path"
    private fun parse(args: String) = CurlParser.parse("curl $args").getOrThrow()

    @Test fun getWithRepeatedHeadersAndIgnoredFlags() {
        val req = parse("-ksSLvi --compressed --globoff --http2 -H 'X-Test: one' --header 'X-Test: two' --url '$url'")
        assertEquals("GET", req.method)
        assertEquals(url, req.url)
        assertEquals("X-Test: one\nX-Test: two", req.headersText)
        assertEquals("HEAD", parse("-I $url").method)
    }

    @Test fun dataAndExplicitMethod() {
        val args = "$url --data-raw '@hello world' -d 'b=2'"
        assertEquals("POST", parse(args).method)
        assertEquals("@hello world&b=2", parse(args).bodyText)
        assertEquals("PATCH", parse("-X PATCH $args").method)
    }

    @Test fun jsonDefaultsRespectExistingHeaders() {
        val req = parse("$url --json '{\"a\":1}'")
        assertEquals("POST", req.method)
        assertEquals("{\"a\":1}", req.bodyText)
        assertEquals("application/json", BodyPreview.header(req.headersText, "Content-Type"))
        assertEquals("application/json", BodyPreview.header(req.headersText, "Accept"))
        assertEquals(1, parse("$url --json '{}' -H 'accept: text/plain'").headersText.lines()
            .count { it.startsWith("accept:", true) })
    }

    @Test fun getAppendsBeforeFragment() {
        val req = parse("-G '$url?a=1#fragment' -d b=2 --data-urlencode 'q=tea + milk'")
        assertEquals("GET", req.method)
        assertEquals("$url?a=1&b=2&q=tea%20%2B%20milk#fragment", req.url)
        assertEquals("", req.bodyText)
    }

    @Test fun authCookiesAndOtherHeaderOptions() {
        val req = parse("$url -u user:pass -b 'a=1; b=2' -A 'agent' -e '$url'")
        assertEquals("Basic dXNlcjpwYXNz", BodyPreview.header(req.headersText, "Authorization"))
        assertEquals("a=1; b=2", BodyPreview.header(req.headersText, "Cookie"))
        assertEquals("agent", BodyPreview.header(req.headersText, "User-Agent"))
        assertEquals(url, BodyPreview.header(req.headersText, "Referer"))
    }

    @Test fun quotesEscapesAndContinuations() {
        val req = parse("$url \\\r\n --data-raw $'a\\nb\\t\\x63\\'d' \\\n -d \"x\\\"y\\\\z\\n\\t\" -d 'a|b'")
        assertEquals("a\nb\tc'd&x\"y\\z\n\t&a|b", req.bodyText)
        assertTrue(CurlParser.looksLikeCurl(" curl\t$url"))
        assertTrue(CurlParser.looksLikeCurl("curl\n$url"))
        assertFalse(CurlParser.looksLikeCurl("echo 'a | curl $url'"))
    }

    @Test fun roundTripBothExporters() {
        for (bytes in listOf("isn't \"plain\"".toByteArray(), byteArrayOf(0, -1, 13))) {
            val packet = Packet(id = 1, app = "test", host = "example.test", path = "/path", method = "PUT",
                bytes = bytes.size.toLong(), pid = 1, request = "", requestHeaders = "X-Test: it's fine",
                requestBodyBase64 = BodyPreview.base64(bytes))
            for (command in listOf(PacketActions.curl(packet), PacketReplay.toCurl(PacketReplay.fromPacket(packet)))) {
                assertTrue(CurlParser.looksLikeCurl(command))
                val req = CurlParser.parse(command).getOrThrow()
                assertEquals(url, req.url)
                assertEquals("PUT", req.method)
                assertEquals("it's fine", BodyPreview.header(req.headersText, "X-Test"))
                if (bytes[0] == 0.toByte()) {
                    assertEquals(ReplayBodyMode.BASE64, req.bodyMode)
                    assertEquals(BodyPreview.base64(bytes), req.bodyBase64)
                } else assertEquals(bytes.toString(Charsets.UTF_8), req.bodyText)
            }
        }
    }

    @Test fun invalidInputsFailClearly() {
        assertTrue(CurlParser.parse("curl ftp://host").exceptionOrNull()!!.message!!.contains("http://"))
        for (cmd in listOf("echo hello", "curl $url -H", "curl '$url", "curl $url --data-binary @-"))
            assertTrue(cmd, CurlParser.parse(cmd).isFailure)
    }
}
