package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.Base64

class HarImporterTest {
    private val native = Packet(
        id = 920000000000000013L, timestamp = 1700000000001L, app = "应用", host = "example.test:8080",
        path = "/v1?q=a%2Bb", method = "POST", status = 201, protocol = "HTTP/2", bytes = 999,
        durationMs = 16, pid = 24, request = "请求\n\n提交", response = "响应\n\n返回", demo = true,
        direction = "请求 + 响应", truncated = true, threadName = "worker", nativeUuid = "uuid",
        payloadBase64 = "AQID", uid = 10321, packageName = "example.test", nativeTimestamp = 9223372036854775803,
        connectionId = "connection", streamId = 7, requestHeaders = ":scheme: http\nContent-Type: text/plain",
        responseHeaders = "Content-Type: text/plain", requestBodyBase64 = BodyPreview.base64("提交".toByteArray()),
        responseBodyBase64 = BodyPreview.base64("返回".toByteArray()), requestComplete = true,
        responseComplete = false, decodingNote = "缺片",
    )

    @Test fun harExporterRoundTripRestoresMetadataUrlHeadersAndSearchablePreviews() {
        val p = HarImporter.import(HarExporter.export(listOf(native)), idStart = 80L).getOrThrow().single()
        assertEquals(80L, p.id)
        assertEquals(native.timestamp, p.timestamp)
        assertEquals(native.durationMs, p.durationMs)
        assertEquals(native.method, p.method)
        assertEquals(native.status, p.status)
        assertEquals(native.protocol, p.protocol)
        assertEquals("http://example.test:8080/v1?q=a%2Bb", PacketActions.url(p))
        assertEquals(native.requestHeaders, p.requestHeaders)
        assertEquals(native.responseHeaders, p.responseHeaders)
        assertEquals(native.requestBodyBase64, p.requestBodyBase64)
        assertEquals(native.responseBodyBase64, p.responseBodyBase64)
        assertEquals(native.app, p.app)
        assertEquals(native.packageName, p.packageName)
        assertEquals(native.uid, p.uid)
        assertEquals(native.pid, p.pid)
        assertEquals(native.streamId, p.streamId)
        assertEquals(native.connectionId, p.connectionId)
        assertEquals(native.truncated, p.truncated)
        assertEquals(native.decodingNote, p.decodingNote)
        assertTrue(p.request.startsWith("POST /v1?q=a%2Bb HTTP/2"))
        assertTrue(p.response.startsWith("HTTP/2 201"))
        assertTrue(RequestFilter(query = "返回", area = SearchArea.BODY).matches(p))
        assertTrue(RequestFilter(query = "提交", area = SearchArea.BODY).matches(p))
    }

    private fun har(entry: String) = """{"log":{"version":"1.2","entries":[$entry]}}"""

    @Test fun http3FilterRequiresTaggedHistoryAndMatchesHarAndNativeJson() {
        val raw = har("""{"request":{"method":"GET","url":"https://example.test/","httpVersion":"h3"}}""")
        val imported = HarImporter.import(raw).getOrThrow().single()
        assertEquals("HTTP/3", imported.protocol)
        val packets = listOf("H3", "http/3.0", "HTTP/2", "QUIC", "HTTP/30").mapIndexed { i, protocol ->
            native.copy(id = i + 2L, protocol = protocol)
        }
        val json = JSONObject().put("events", PacketJsonCodec.encodeAll(packets))
        val decoded = HarImporter.import(json.toString()).getOrThrow()
        val filter = RequestFilter(protocol = "HTTP/3")
        assertTrue(filter.matches(imported))
        assertEquals(packets.take(2), decoded.filter(filter::matches))
        assertTrue(RequestFilter.http3Available(decoded, inHistory = true))
        assertFalse(RequestFilter.http3Available(decoded, inHistory = false))
        assertFalse(RequestFilter.http3Available(decoded.drop(2), inHistory = true))
    }

    @Test fun importsProxyHarOffsetBinaryBase64EncodedQueryAndRepeatedHeaders() {
        val raw = har("""{
          "startedDateTime":"2024-04-01T12:30:45.123456+08:00","time":42.7,
          "request":{"method":"POST","url":"http://[::1]:8080/foo%2Fbar?q=a%2Bb&q=2","httpVersion":"h2",
            "headers":[{"name":"X-Test","value":"a"},{"name":"X-Test","value":"b"}],
            "postData":{"text":"aMOp","encoding":"base64","mimeType":"text/plain"}},
          "response":{"status":206,"httpVersion":"HTTP/2.0","headers":[],"bodySize":3,
            "content":{"text":"AP8B","encoding":"base64","mimeType":"application/octet-stream"}}
        }""")
        val p = HarImporter.import(raw).getOrThrow().single()
        assertEquals(Instant.parse("2024-04-01T04:30:45.123Z").toEpochMilli(), p.timestamp)
        assertEquals(43, p.durationMs)
        assertEquals("HTTP/2", p.protocol)
        assertEquals("[::1]:8080", p.host)
        assertEquals("/foo%2Fbar?q=a%2Bb&q=2", p.path)
        assertEquals(":scheme: http\nX-Test: a\nX-Test: b\nContent-Type: text/plain", p.requestHeaders)
        assertEquals("Content-Type: application/octet-stream", p.responseHeaders)
        assertTrue(p.request.endsWith("\n\nhé"))
        assertTrue(p.response.contains("二进制正文"))
        assertArrayEquals(byteArrayOf(0, -1, 1), Base64.getDecoder().decode(p.responseBodyBase64))
        assertEquals(6L, p.bytes)
    }

    @Test fun importsAlreadyDecodedChromeBodyAndKeepsOriginalEncodingHeader() {
        val raw = har("""{"startedDateTime":"bad","time":-1,
          "request":{"method":"GET","url":"https://example.test","httpVersion":"HTTP/1.1"},
          "response":{"status":200,"headers":[{"name":"Content-Encoding","value":"br"}],
            "content":{"text":"中文","mimeType":"text/plain; charset=GB18030"}}}""")
        val before = System.currentTimeMillis()
        val p = HarImporter.import(raw).getOrThrow().single()
        assertTrue(p.timestamp in before..System.currentTimeMillis())
        assertNull(p.durationMs)
        assertEquals("/", p.path)
        assertTrue(p.responseHeaders.contains("Content-Encoding: br"))
        assertTrue(p.response.endsWith("\n\n中文"))
        val prepared = BodyPreview.prepare(Base64.getDecoder().decode(p.responseBodyBase64), p.responseHeaders, p.responseBodyDecoded)
        assertEquals("", prepared.error)
        assertEquals("中文", prepared.text)
        val again = HarImporter.import(HarExporter.export(listOf(p))).getOrThrow().single()
        assertEquals(p.responseBodyBase64, again.responseBodyBase64)
    }

    @Test fun binaryPostDataSurvivesHarReexport() {
        val p = native.copy(requestHeaders = "Content-Type: application/octet-stream", requestBodyBase64 = "AP8B")
        assertEquals("AP8B", HarImporter.import(HarExporter.export(listOf(p))).getOrThrow().single().requestBodyBase64)
    }

    @Test fun importsNativeEventsLosslesslyIncludingUnknownsAndOlderMissingOptionalKeys() {
        val unknown = native.copy(id = 2, status = null, durationMs = null, uid = null, streamId = null,
            requestBodyDecoded = true, responseBodyDecoded = true)
        val root = JSONObject().put("events", PacketJsonCodec.encodeAll(listOf(native, unknown)))
        assertEquals(listOf(native, unknown), HarImporter.import(root.toString(), 500).getOrThrow())
        val legacy = root.getJSONArray("events").getJSONObject(0)
        legacy.remove("requestBodyDecoded")
        legacy.remove("responseBodyDecoded")
        assertEquals(native, PacketJsonCodec.decode(legacy))
    }

    @Test fun extractsFavoritePacketsAndReportsOmittedHarBodies() {
        val favorites = JSONObject().put("favorites", JSONArray().put(JSONObject().put("packet", PacketJsonCodec.encode(native))))
        assertEquals(listOf(native), HarImporter.import(favorites.toString()).getOrThrow())
        val p = HarImporter.import(har("""{"request":{"method":"GET","url":"https://example.test"},
            "response":{"status":200,"content":{"size":25}}}""")).getOrThrow().single()
        assertFalse(p.responseComplete)
        assertTrue(p.decodingNote.contains("未包含正文"))
    }

    @Test fun rejectsEmptyMalformedUnsupportedAndPartiallyInvalidFilesInChinese() {
        val invalid = listOf("", "  ", "{", "[]", "{}", "{\"events\":[]}", "{\"favorites\":[{}]}",
            "{\"log\":{}}", "{\"events\":[{}]}", har("{}"), har("{}") + " trailing",
            har("""{"request":{"url":"https://e.test","method":"POST","postData":{"text":"!!","encoding":"base64"}}}"""))
        invalid.forEach { raw ->
            val failure = HarImporter.import(raw).exceptionOrNull()
            assertTrue(raw, failure?.message?.contains("导入") == true)
        }
    }
}
