package dev.utap.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.util.Base64

class PacketReplayTest {
    @Test fun extractsCleanReplayRequestAndExecutesAgainstLocalServer() = runBlocking {
        val packet = Packet(
            id = 1L,
            app = "Demo",
            host = "api.demo.test",
            path = "/submit?a=1",
            method = "POST",
            status = 200,
            bytes = 120,
            pid = 1,
            request = "",
            requestHeaders = ":method: POST\n:authority: api.demo.test\nHost: api.demo.test\nContent-Length: 99\nX-Custom: hello\nContent-Type: application/json",
            requestBodyBase64 = Base64.getEncoder().encodeToString("{\"x\":42}".toByteArray()),
        )
        val req = PacketReplay.fromPacket(packet)
        assertEquals("POST", req.method)
        assertEquals("https://api.demo.test/submit?a=1", req.url)
        assertFalse(req.headersText.contains(":method"))
        assertFalse(req.headersText.contains("Content-Length"))
        assertTrue(req.headersText.contains("X-Custom: hello"))
        assertEquals("{\"x\":42}", req.bodyText)

        // Spin up a minimal one-shot HTTP server on loopback
        val server = ServerSocket(0)
        val received = StringBuilder()
        val worker = Thread {
            server.use { s ->
                s.accept().use { client ->
                    val input = client.getInputStream().bufferedReader()
                    var contentLength = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        received.appendLine(line)
                        if (line.startsWith("Content-Length:", true)) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val chars = CharArray(contentLength)
                        input.read(chars)
                        received.append("BODY:").append(String(chars))
                    }
                    val respBody = "{\"replayed\":true}"
                    val resp = "HTTP/1.1 201 Created\r\nContent-Type: application/json\r\nContent-Length: ${respBody.length}\r\nConnection: close\r\n\r\n$respBody"
                    client.getOutputStream().write(resp.toByteArray())
                    client.getOutputStream().flush()
                }
            }
        }.apply { start() }

        val localReq = req.copy(url = "http://127.0.0.1:${server.localPort}/submit?a=1")
        val res = PacketReplay.execute(localReq)
        worker.join(3000)

        assertEquals("", res.error)
        assertEquals(201, res.statusCode)
        assertTrue(res.bodyPreview.contains("\"replayed\": true"))
        assertTrue(received.toString().contains("X-Custom: hello"))
        assertTrue(received.toString().contains("BODY:{\"x\":42}"))

        val bad = PacketReplay.execute(ReplayRequest("GET", "ftp://example.com", "", ""))
        assertTrue(bad.error.contains("http://"))
    }
}
