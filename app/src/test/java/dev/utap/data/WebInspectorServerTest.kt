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
                requestHeaders = ":method: GET\nx-client: test",
                responseHeaders = ":status: 200\ncontent-type: application/json",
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
}
