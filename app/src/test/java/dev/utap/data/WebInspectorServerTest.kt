package dev.utap.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

class WebInspectorServerTest {
    @Test fun enforcesTokenAndServesPacketsDetailHarAndClear() {
        val cleared = AtomicBoolean(false)
        val packets = mutableListOf(
            Packet(
                id = 77L,
                timestamp = 1700000000000L,
                app = "TestApp",
                packageName = "com.test.app",
                host = "api.test.local",
                path = "/v1/ping",
                method = "GET",
                status = 200,
                protocol = "HTTP/2",
                bytes = 64,
                durationMs = 31,
                pid = 100,
                request = "",
                requestHeaders = ":method: GET\n:scheme: http\nx-client: test\nCookie: prefer=compact",
                responseHeaders = ":status: 200\ncontent-type: application/json\nSet-Cookie: mode=dark; Path=/; HttpOnly; Secure",
                responseBodyBase64 = Base64.getEncoder().encodeToString("{\"pong\":true}".toByteArray()),
            )
        )
        val server = WebInspectorServer(
            statusProvider = { JSONObject().put("status", "RUNNING").put("totalBytes", 64) },
            packetsProvider = { packets.toList() },
            onClear = { cleared.set(true); packets.clear() },
            onExportJson = { "{\"ok\":true}" },
            bindAddress = "127.0.0.1",
        )
        val (port, token) = server.start(0)
        try {
            // Unauthorized without token
            val unauth = URL("http://127.0.0.1:$port/api/packets").openConnection() as HttpURLConnection
            assertEquals(401, unauth.responseCode)
            unauth.disconnect()

            // Health is public
            val health = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
            assertEquals(200, health.responseCode)
            health.disconnect()

            // Packets list with token header
            val listConn = (URL("http://127.0.0.1:$port/api/packets").openConnection() as HttpURLConnection).apply {
                setRequestProperty("X-uTap-Token", token)
            }
            assertEquals(200, listConn.responseCode)
            val listJson = JSONObject(listConn.inputStream.bufferedReader().readText())
            assertEquals(1, listJson.getInt("total"))
            assertEquals(31, listJson.getJSONArray("packets").getJSONObject(0).getInt("durationMs"))
            listConn.disconnect()

            // Packet detail
            val detailConn = (URL("http://127.0.0.1:$port/api/packet?id=77&token=$token").openConnection() as HttpURLConnection)
            assertEquals(200, detailConn.responseCode)
            val detailJson = JSONObject(detailConn.inputStream.bufferedReader().readText())
            assertTrue(detailJson.getString("responseBody").contains("\"pong\": true"))
            assertTrue(detailJson.getString("curl").contains("api.test.local/v1/ping"))
            assertEquals("http://api.test.local/v1/ping", detailJson.getString("url"))
            val cookies = detailJson.getJSONObject("cookies")
            val requestCookie = cookies.getJSONArray("request").getJSONObject(0)
            assertEquals("prefer", requestCookie.getString("name"))
            assertEquals("compact", requestCookie.getString("value"))
            val responseCookie = cookies.getJSONArray("response").getJSONObject(0)
            assertEquals("mode", responseCookie.getString("name"))
            assertEquals("/", responseCookie.getString("path"))
            assertTrue(responseCookie.getBoolean("httpOnly"))
            assertTrue(responseCookie.getBoolean("secure"))
            val code = detailJson.getJSONObject("code")
            assertEquals(detailJson.getString("curl"), code.getString("curl"))
            assertTrue(code.getString("python").contains("requests.request("))
            assertTrue(code.getString("fetch").contains("fetch(url"))
            assertTrue(code.getString("okhttp").contains("Request.Builder()"))
            assertTrue(code.getString("raw").startsWith("GET /v1/ping "))
            detailConn.disconnect()

            // HAR download
            val harConn = (URL("http://127.0.0.1:$port/api/har?token=$token").openConnection() as HttpURLConnection)
            assertEquals(200, harConn.responseCode)
            val harJson = JSONObject(harConn.inputStream.bufferedReader().readText())
            assertEquals("1.2", harJson.getJSONObject("log").getString("version"))
            harConn.disconnect()

            // Clear via POST
            val clearConn = (URL("http://127.0.0.1:$port/api/clear").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("X-uTap-Token", token)
            }
            assertEquals(200, clearConn.responseCode)
            assertTrue(cleared.get())
            clearConn.disconnect()
        } finally {
            server.stop()
        }
    }

    private val sample = Packet(id = 17, host = "one.test", method = "POST", path = "/items",
        status = 201, app = "Inspector", bytes = 12, pid = 7, request = "", truncated = true)

    private fun withServer(
        replay: (suspend (ReplayRequest, ReplayOptions) -> ReplayResult)? = null,
        test: (String, String) -> Unit,
    ) {
        val packets = listOf(sample, sample.copy(id = 18, host = "two.test", truncated = false), sample.copy(id = 19, method = "GET"))
        val server = WebInspectorServer({ JSONObject() }, { packets }, {},
            { rows -> JSONObject().put("ids", org.json.JSONArray(rows.map { it.id })).toString() },
            "127.0.0.1", replay)
        val (port, token) = server.start(0)
        try {
            test("http://127.0.0.1:$port", token)
        } finally {
            server.stop()
        }
    }

    private fun call(base: String, token: String, path: String, body: String? = null): Pair<Int, JSONObject> {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.setRequestProperty("X-uTap-Token", token)
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            return status to JSONObject(stream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    @Test fun listAndBothExportsUseTheSameFilters() = withServer { base, token ->
        val query = "?host=ONE.test&method=post&status=2xx&issues=true&q=INSPECTOR"
        fun entries(path: String) = call(base, token, path).second.getJSONObject("log").getJSONArray("entries")
        val har = entries("/api/har$query")
        assertEquals(1, har.length())
        val request = har.getJSONObject(0).getJSONObject("request")
        assertEquals("https://one.test/items", request.getString("url"))
        assertEquals("POST", request.getString("method"))
        assertEquals(3, entries("/api/har").length())
        val ids = call(base, token, "/api/json$query").second.getJSONArray("ids")
        assertEquals(1, ids.length())
        assertEquals(17L, ids.getLong(0))
        val list = call(base, token, "/api/packets$query").second.getJSONArray("packets")
        assertEquals(1, list.length())
        assertEquals(17L, list.getJSONObject(0).getLong("id"))
        assertEquals(3, call(base, token, "/api/json").second.getJSONArray("ids").length())
        assertEquals(2, entries("/api/har?issues=1").length())
        assertEquals(0, entries("/api/har?status=200").length())
        assertEquals(3, entries("/api/har?status=201").length())
        assertEquals(0, entries("/api/har?q=missing").length())
    }

    @Test fun replayRejectsOversizedLengthBeforeReadingBody() = withServer { base, token ->
        val url = URL(base)
        java.net.Socket(url.host, url.port).use { socket ->
            socket.soTimeout = 3000
            val headers = "POST /api/replay HTTP/1.1\r\nHost: localhost\r\nX-uTap-Token: $token\r\n" +
                "Content-Length: ${512 * 1024 + 1}\r\n\r\n"
            socket.getOutputStream().write(headers.toByteArray())
            assertTrue(socket.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 413 "))
        }
    }

    @Test fun replayAcceptsPacketIdAndExplicitRequest() {
        val received = java.util.concurrent.LinkedBlockingQueue<Pair<ReplayRequest, ReplayOptions>>()
        withServer(replay = { request, options ->
            received.add(request to options)
            ReplayResult(statusCode = 202, statusMessage = "Accepted", protocol = "HTTP/2",
                durationMs = 53, headersText = "x-test: ok", bodyPreview = "response",
                finalUrl = request.url, truncated = true)
        }) { base, token ->
            val (status, result) = call(base, token, "/api/replay", """{"id":17}""")
            assertEquals(200, status)
            assertEquals(PacketReplay.fromPacket(sample) to ReplayOptions(), received.remove())
            assertEquals(202, result.getInt("statusCode"))
            assertEquals("Accepted", result.getString("statusMessage"))
            assertEquals("HTTP/2", result.getString("protocol"))
            assertEquals(53L, result.getLong("durationMs"))
            assertEquals("x-test: ok", result.getString("headersText"))
            assertEquals("response", result.getString("bodyPreview"))
            assertEquals("https://one.test/items", result.getString("finalUrl"))
            assertEquals("", result.getString("error"))
            assertTrue(result.getBoolean("truncated"))

            val json = JSONObject().put("method", "PUT").put("url", "http://two.test/submit")
                .put("headersText", "X-Test: explicit").put("bodyText", "正文")
            assertEquals(200, call(base, token, "/api/replay", json.toString()).first)
            assertEquals(ReplayRequest("PUT", "http://two.test/submit", "X-Test: explicit", "正文"),
                received.remove().first)
            assertEquals(401, call(base, "invalid", "/api/replay", json.toString()).first)
            assertEquals(404, call(base, token, "/api/replay", """{"id":404}""").first)
            assertEquals(400, call(base, token, "/api/replay", "{").first)
            assertTrue(received.isEmpty())
        }
    }
}
