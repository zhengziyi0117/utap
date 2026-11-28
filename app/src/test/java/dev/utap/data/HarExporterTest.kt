package dev.utap.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class HarExporterTest {
    @Test fun exportsStandardHar12WithDecodedJsonAndBinaryBase64() {
        val jsonPacket = Packet(
            id = 10,
            timestamp = 1700000000000L,
            app = "Demo",
            packageName = "com.example.demo",
            uid = 10123,
            pid = 42,
            host = "api.example.com",
            path = "/v1/items?page=2&tag=a%2Bb",
            method = "POST",
            status = 200,
            protocol = "HTTP/2",
            bytes = 256,
            durationMs = 88,
            request = "",
            requestHeaders = ":method: POST\n:authority: api.example.com\ncontent-type: application/json\nx-trace: abc",
            responseHeaders = ":status: 200\ncontent-type: application/json",
            requestBodyBase64 = Base64.getEncoder().encodeToString("{\"q\":1}".toByteArray()),
            responseBodyBase64 = Base64.getEncoder().encodeToString("{\"ok\":true}".toByteArray()),
        )
        val pngBytes = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aWoAAAAAASUVORK5CYII=")
        val imgPacket = Packet(
            id = 11,
            timestamp = 1700000001000L,
            app = "Demo",
            host = "cdn.example.com",
            path = "/pixel.png",
            method = "GET",
            status = 200,
            protocol = "HTTP/1.1",
            bytes = pngBytes.size.toLong(),
            pid = 42,
            request = "",
            responseHeaders = "HTTP/1.1 200 OK\nContent-Type: image/png",
            responseBodyBase64 = Base64.getEncoder().encodeToString(pngBytes),
        )

        val har = JSONObject(HarExporter.export(listOf(imgPacket, jsonPacket), "0.5.0"))
        val log = har.getJSONObject("log")
        assertEquals("1.2", log.getString("version"))
        assertEquals("uTap", log.getJSONObject("creator").getString("name"))
        val entries = log.getJSONArray("entries")
        assertEquals(2, entries.length())

        val first = entries.getJSONObject(0)
        assertEquals(88, first.getInt("time"))
        val req = first.getJSONObject("request")
        assertEquals("POST", req.getString("method"))
        assertEquals("https://api.example.com/v1/items?page=2&tag=a%2Bb", req.getString("url"))
        assertEquals("HTTP/2.0", req.getString("httpVersion"))
        assertEquals(2, req.getJSONArray("queryString").length())
        val reqHeaders = req.getJSONArray("headers")
        assertEquals(2, reqHeaders.length())
        assertEquals("{\"q\":1}", req.getJSONObject("postData").getString("text"))
        assertEquals("{\"ok\":true}", first.getJSONObject("response").getJSONObject("content").getString("text"))
        assertFalse(first.getJSONObject("response").getJSONObject("content").has("encoding"))

        val secondContent = entries.getJSONObject(1).getJSONObject("response").getJSONObject("content")
        assertEquals("base64", secondContent.getString("encoding"))
        assertEquals("image/png", secondContent.getString("mimeType"))
    }
}
