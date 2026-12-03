package dev.utap.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ToolboxEngineTest {
    private val engine = ToolboxEngine

    @Test fun knownHashes() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", engine.digest("abc", HashAlgorithm.MD5).getOrThrow())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            engine.digest("abc", HashAlgorithm.SHA256).getOrThrow())
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
            engine.digest("The quick brown fox jumps over the lazy dog", HashAlgorithm.HMAC_SHA256, "key").getOrThrow())
    }

    @Test fun jwtExpiryUsesProvidedClock() {
        fun part(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        val header = part("""{"alg":"HS256"}""")
        val claims = part("""{"iat":0,"exp":1,"sub":"测试"}""")
        val token = "Bearer $header.$claims.sig"
        val jwt = engine.decodeJwt(token, 1001).getOrThrow()
        assertEquals("HS256", JSONObject(jwt.headerJson).getString("alg"))
        assertEquals("测试", JSONObject(jwt.payloadJson).getString("sub"))
        assertTrue(jwt.payloadJson.contains('\n'))
        assertEquals("sig", jwt.signature)
        assertEquals("1970-01-01T00:00:00Z", jwt.issuedAt)
        assertEquals("1970-01-01T00:00:01Z", jwt.expiresAt)
        assertEquals(true, jwt.expired)
        assertEquals(false, engine.decodeJwt(token, 1000).getOrThrow().expired)
        assertNull(engine.decodeJwt("$header.$header.", 0).getOrThrow().expired)
        assertTrue(engine.decodeJwt("one.two").isFailure)
    }

    @Test fun timestampsRoundTrip() {
        for ((raw, millis) in listOf("1700000000" to 1700000000000L, "1700000000123" to 1700000000123L,
            "-1700000000123" to -1700000000123L, "-1" to -1000L, "0000000000001" to 1L)) {
            val lines = engine.timestampToDate(raw).getOrThrow().lines()
            assertEquals(2, lines.size)
            assertTrue(lines.last().endsWith("Z"))
            assertEquals(Math.floorDiv(millis, 1000L) to millis, engine.dateToTimestamp(lines.last()).getOrThrow())
        }
        assertEquals(engine.dateToTimestamp("2020-01-10").getOrThrow(),
            engine.dateToTimestamp("2020-01-10 00:00:00").getOrThrow())
        assertEquals(0L to 0L, engine.dateToTimestamp("1970-01-01T02:00:00+02:00").getOrThrow())
        assertTrue(engine.dateToTimestamp("2020-02-31").isFailure)
    }

    @Test fun unicodeIncludesSurrogatePairs() {
        val escaped = engine.unicodeEscape("A中😀")
        assertEquals("A\\u4e2d\\ud83d\\ude00", escaped)
        assertEquals("A中😀", engine.unicodeUnescape(escaped))
        assertEquals("\\u12zz", engine.unicodeUnescape("\\u12zz"))
    }

    @Test fun regexReportsGroupsAndReplacesAtMost500() {
        val result = engine.testRegex("""^a(\d+)""", "A12\na3", multiline = true, replacement = "[$1]").getOrThrow()
        assertEquals(listOf(RegexMatchItem(0, 0..2, "A12", listOf("12")),
            RegexMatchItem(1, 4..5, "a3", listOf("3"))), result.matches)
        assertEquals("[12]\n[3]", result.replaced)
        val capped = engine.testRegex("a", "a".repeat(501), replacement = "b").getOrThrow()
        assertEquals(500, capped.matches.size)
        assertEquals("b".repeat(500) + "a", capped.replaced)
        assertTrue(engine.testRegex("(", "").isFailure)
    }

    @Test fun aesModesAndEncodingsRoundTrip() {
        val key = "0123456789abcdef"
        val utf = CryptoEncoding.UTF8
        for (mode in AesMode.entries) {
            val iv = if (mode.gcm) key.take(12) else key
            for (encoding in listOf(CryptoEncoding.BASE64, CryptoEncoding.HEX)) {
                val encrypted = engine.aesEncrypt("正文😀", mode, key, utf, iv, utf, encoding).getOrThrow()
                assertEquals("正文😀", engine.aesDecrypt(encrypted, mode, key, utf, iv, utf, encoding).getOrThrow())
                if (mode.needsIv && encoding == CryptoEncoding.BASE64) {
                    val prefixed = BodyPreview.base64(iv.toByteArray() + Base64.getDecoder().decode(encrypted))
                    assertEquals("正文😀", engine.aesDecrypt(prefixed, mode, key, utf, "", utf, encoding, true).getOrThrow())
                }
            }
        }
        assertTrue(engine.aesEncrypt("x", AesMode.CBC_PKCS7, "bad", utf, key, utf, CryptoEncoding.HEX).isFailure)
    }

    @Test fun urlAndFormEncodingPreserveValuesAndOrder() {
        val params = listOf(QueryParam("a b", "中+&=#"), QueryParam("a b", ""), QueryParam("", "v"))
        val form = engine.encodeFormUrlEncoded(params)
        assertEquals("a+b=%E4%B8%AD%2B%26%3D%23&a+b=&=v", form)
        assertEquals(params, engine.decodeFormUrlEncoded(form))
        val base = "https://example.test:8443/a%2Fb"
        val url = engine.applyUrlQueryParams("$base?old=1#f?q", params)
        assertEquals(base + "?" + form.replace("+", "%20") + "#f?q", url)
        assertEquals(params, engine.parseUrlQueryParams(url))
        assertEquals("$base#f?q", engine.applyUrlQueryParams(url, emptyList()))
        assertTrue(engine.parseUrlQueryParams("$base#f?q").isEmpty())
    }
}
