package dev.utap.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

class PacketReplayTest {
    private fun packet(headers: String, bytes: ByteArray = byteArrayOf()) = Packet(
        id = 1L, app = "Test", host = "api.demo.test", path = "/submit?a=1", method = "POST",
        status = 200, bytes = bytes.size.toLong(), pid = 1, request = "",
        requestHeaders = headers, requestBodyBase64 = Base64.getEncoder().encodeToString(bytes),
    )

    private fun gzip(bytes: ByteArray) = ByteArrayOutputStream().apply {
        GZIPOutputStream(this).use { it.write(bytes) }
    }.toByteArray()

    private data class Received(val startLine: String, val headers: List<Pair<String, String>>, val body: ByteArray) {
        fun header(name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
    }

    private fun response(
        status: String = "200 OK",
        headers: String = "",
        body: ByteArray = byteArrayOf(),
        length: Int = body.size,
    ) = "HTTP/1.1 $status\r\n${headers}Content-Length: $length\r\nConnection: close\r\n\r\n".toByteArray() + body

    private fun readLine(input: BufferedInputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            when (val next = input.read()) {
                -1 -> throw EOFException("incomplete request headers")
                10 -> return line.toString("ISO-8859-1").removeSuffix("\r")
                else -> line.write(next)
            }
        }
    }

    private suspend fun loopback(vararg replies: ByteArray, send: suspend (String) -> Unit): List<Received> =
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val task = FutureTask {
                replies.map { reply ->
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream().buffered()
                        val startLine = readLine(input)
                        val headers = generateSequence { readLine(input).takeIf(String::isNotEmpty) }
                            .map { it.substringBefore(':') to it.substringAfter(':').trim() }.toList()
                        val length = headers.firstOrNull { it.first.equals("content-length", true) }?.second?.toInt() ?: 0
                        val body = ByteArray(length)
                        DataInputStream(input).readFully(body)
                        socket.getOutputStream().write(reply)
                        Received(startLine, headers, body)
                    }
                }
            }
            Thread(task, "uTap replay test server").apply { isDaemon = true; start() }
            send("http://127.0.0.1:${server.localPort}")
            task.get(6, TimeUnit.SECONDS)
        }

    @Test fun extractsCleanReplayRequestAndExecutesAgainstLocalServer() = runBlocking {
        val captured = packet(
            ":method: POST\n:authority: api.demo.test\nHost: api.demo.test\nContent-Length: 99\nX-Custom: hello\nContent-Type: application/json",
            """{"x":42}""".toByteArray(),
        )
        val req = PacketReplay.fromPacket(captured)
        assertEquals("POST", req.method)
        assertEquals("https://api.demo.test/submit?a=1", req.url)
        assertFalse(req.headersText.contains(":method"))
        assertFalse(req.headersText.contains("Content-Length"))
        assertTrue(req.headersText.contains("X-Custom: hello"))
        assertEquals("""{"x":42}""", req.bodyText)
        assertEquals(ReplayBodyMode.TEXT, req.bodyMode)

        val reply = response("201 Created", "Content-Type: application/json\r\n", """{"replayed":true}""".toByteArray())
        val received = loopback(reply) { base ->
            val res = PacketReplay.execute(req.copy(url = "$base/submit?a=1"))
            assertEquals("", res.error)
            assertEquals(201, res.statusCode)
            assertTrue(res.bodyPreview.contains("\"replayed\": true"))
        }.single()
        assertEquals("hello", received.header("X-Custom"))
        assertArrayEquals("""{"x":42}""".toByteArray(), received.body)
        val bad = PacketReplay.execute(ReplayRequest("GET", "ftp://example.com", "", ""))
        assertTrue(bad.error.contains("http://"))
    }

    @Test fun binaryAndCompressedProtobufArriveByteForByte() = runBlocking {
        val binary = byteArrayOf(0, 0x80.toByte(), 10, 13, 0xff.toByte())
        val protobuf = gzip(byteArrayOf(10, 3, 0, 0xff.toByte(), 65))
        val captures = listOf(
            packet("Content-Type: application/octet-stream", binary),
            packet("Content-Type: application/x-protobuf\nContent-Encoding: gzip", protobuf),
        )
        val received = loopback(response(), response()) { base ->
            for (capture in captures) {
                val draft = PacketReplay.fromPacket(capture)
                assertEquals(ReplayBodyMode.BASE64, draft.bodyMode)
                assertEquals(capture.requestBodyBase64, draft.bodyBase64)
                assertEquals("", draft.bodyText)
                val req = draft.copy(
                    url = base, bodyBase64 = draft.bodyBase64.chunked(4).joinToString(" \n"),
                    headersText = draft.headersText + "\nUser-Agent: Mobile/1\nHost: ignored.invalid\ncontent-length: 999\nte: trailers",
                )
                val res = PacketReplay.execute(req)
                assertEquals("", res.error)
                assertTrue(res.sentHeadersText.contains("User-Agent: Mobile/1"))
                assertFalse(res.sentHeadersText.contains("ignored.invalid"))
            }
        }
        assertArrayEquals(binary, received[0].body)
        assertArrayEquals(protobuf, received[1].body)
        assertEquals("gzip", received[1].header("content-encoding"))
        received.forEach {
            assertEquals("Mobile/1", it.header("user-agent"))
            assertEquals(it.body.size.toString(), it.header("content-length"))
            assertNull(it.header("te"))
        }
    }

    @Test fun gzipTextReplaysInItsOriginalCharsetWithNoStaleEncoding() = runBlocking {
        val text = "café"
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        val captured = packet("Content-Type: text/plain; charset=iso-8859-1\nContent-Encoding: gzip", gzip(bytes))
        val req = PacketReplay.fromPacket(captured)
        assertEquals(ReplayBodyMode.TEXT, req.bodyMode)
        assertEquals(text, req.bodyText)
        assertEquals(captured.requestBodyBase64, req.bodyBase64)
        assertFalse(req.headersText.contains("content-encoding", true))
        val received = loopback(response()) { base ->
            assertEquals("", PacketReplay.execute(req.copy(url = base)).error)
        }.single()
        assertNull(received.header("content-encoding"))
        assertArrayEquals(bytes, received.body)
    }

    @Test fun keepsUndecodableCompressedDataAndInvalidCapturedBase64Editable() {
        val captured = packet("Content-Type: application/json\nContent-Encoding: gzip", byteArrayOf(31, 0))
        for (p in listOf(captured, captured.copy(requestBodyBase64 = "!"))) {
            val req = PacketReplay.fromPacket(p)
            assertEquals(ReplayBodyMode.BASE64, req.bodyMode)
            assertEquals(p.requestBodyBase64, req.bodyBase64)
            assertTrue(req.headersText.contains("Content-Encoding: gzip"))
        }
    }

    @Test fun respectsSchemeAbsoluteTargetsAndConnectionScopedHeaders() {
        val captured = packet(
            ":scheme: http\n:method: POST\nte: trailers\nAccept-Encoding: br\nConnection: keep-alive, X-Hop\n" +
                "X-Hop: local\nKeep-Alive: timeout=10\nProxy-Connection: keep-alive\nTransfer-Encoding: chunked\n" +
                "Upgrade: websocket\nHost: example.com\nContent-Length: 5\nX-End: retained",
        )
        val req = PacketReplay.fromPacket(captured)
        assertEquals("http://api.demo.test/submit?a=1", req.url)
        assertEquals("X-End: retained", req.headersText)
        assertEquals("", PacketReplay.fromPacket(captured.copy(host = "未知目标")).url)
        assertEquals("", PacketReplay.fromPacket(captured.copy(host = "")).url)
        val target = "https://example.test:8443/x?y=1"
        assertEquals(target, PacketReplay.fromPacket(captured.copy(host = "未知目标", path = target)).url)
        assertEquals(ReplayRequest("GET", "https://", "User-Agent: uTap-Replay\nAccept: */*", ""), PacketReplay.blank())
    }

    @Test fun followsRedirectsOnlyWhenEnabledAndAppliesProtocolToSharedClient() = runBlocking {
        val protocols = mutableListOf<List<Protocol>>()
        val baseClient = OkHttpClient.Builder().addNetworkInterceptor { chain ->
            protocols.add(chain.connection()!!.route().address.protocols)
            chain.proceed(chain.request())
        }.build()
        val redirect = response("302 Found", "Location: /final\r\n")
        var sentHeaders = emptyList<Pair<String, String>>()
        val seen = loopback(redirect, redirect, response()) { base ->
            val request = PacketReplay.blank().copy(url = "$base/start")
            val first = PacketReplay.execute(request, customClient = baseClient)
            assertEquals("", first.error)
            assertEquals(302, first.statusCode)
            assertEquals("$base/start", first.finalUrl)
            val options = ReplayOptions(followRedirects = true, protocolMode = ReplayProtocolMode.HTTP_1_1)
            val last = PacketReplay.execute(request, options, baseClient)
            assertEquals("", last.error)
            assertEquals(200, last.statusCode)
            assertEquals("$base/final", last.finalUrl)
            assertEquals("HTTP/1.1", last.protocol)
            assertEquals("", last.tlsVersion)
            assertEquals("", last.cipherSuite)
            sentHeaders = PacketReplay.parseHeaders(last.sentHeadersText)
        }
        assertEquals(listOf("GET /start HTTP/1.1", "GET /start HTTP/1.1", "GET /final HTTP/1.1"), seen.map { it.startLine })
        assertEquals(seen.last().headers, sentHeaders)
        assertEquals(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), protocols.first())
        assertEquals(listOf(listOf(Protocol.HTTP_1_1), listOf(Protocol.HTTP_1_1)), protocols.drop(1))
    }

    @Test fun rejectsInvalidBase64BeforeNetworkIo() = runBlocking {
        val req = ReplayRequest("POST", "http://127.0.0.1:1", "", "", "AA!?", ReplayBodyMode.BASE64)
        assertTrue(PacketReplay.execute(req).error.startsWith("Base64 请求体格式无效："))
    }

    @Test fun reportsInvalidEditedHeadersAndUnrepresentableCharacters() = runBlocking {
        val req = ReplayRequest("POST", "http://127.0.0.1:1", "X-First: ok\nInvalid line", "中文")
        assertTrue(PacketReplay.execute(req).error.contains("第 2 行请求头格式无效"))
        val ascii = req.copy(headersText = "Content-Type: text/plain; charset=us-ascii")
        assertTrue(PacketReplay.execute(ascii).error.contains("US-ASCII 无法表示"))
    }

    @Test fun appliesBoundedTimeoutsToEachCall() = runBlocking {
        val observed = mutableListOf<List<Int>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            observed.add(listOf(
                chain.connectTimeoutMillis(), chain.readTimeoutMillis(), chain.writeTimeoutMillis(),
                TimeUnit.NANOSECONDS.toMillis(chain.call().timeout().timeoutNanos()).toInt(),
            ))
            chain.proceed(chain.request())
        }.build()
        loopback(response(), response()) { base ->
            for (seconds in listOf(1, 100)) {
                val result = PacketReplay.execute(PacketReplay.blank().copy(url = base), ReplayOptions(timeoutSec = seconds), client)
                assertEquals("", result.error)
            }
        }
        assertEquals(listOf(List(4) { 5000 }, List(4) { 60000 }), observed)
    }

    @Test fun retainsEncodedResponseAndDistinguishesExactLimitFromTruncation() = runBlocking {
        val zipped = gzip("""{"ok":true}""".toByteArray())
        val oversized = ByteArray(BodyInspection.LIMIT + 1) { 'a'.code.toByte() }
        val exact = oversized.copyOf(BodyInspection.LIMIT)
        val zippedReply = response(headers = "Content-Encoding: gzip\r\nContent-Type: application/json\r\n", body = zipped)
        loopback(zippedReply, response(body = exact), response(body = oversized), response(body = zipped, length = zipped.size + 1)) { base ->
            val req = PacketReplay.blank().copy(url = base)
            val result = PacketReplay.execute(req)
            assertArrayEquals(zipped, result.bodyBytes)
            assertTrue(result.bodyPreview.contains("\"ok\": true"))
            assertFalse(result.truncated)
            for (expectedTruncation in listOf(false, true)) {
                val bounded = PacketReplay.execute(req)
                assertEquals("", bounded.error)
                assertArrayEquals(exact, bounded.bodyBytes)
                assertEquals(expectedTruncation, bounded.truncated)
            }
            val incomplete = PacketReplay.execute(req)
            assertTrue(incomplete.truncated)
            assertTrue(incomplete.error.isNotBlank())
            assertEquals(200, incomplete.statusCode)
            assertArrayEquals(zipped, incomplete.bodyBytes)
        }
        Unit
    }

    @Test fun curlExportsEditedFieldsAndQuotesShellMetacharacters() {
        val req = ReplayRequest("POST", "http://localhost/a'b?x=1&y=2", "X-Note: O'Brien", "@a'\n\$HOME")
        val curl = PacketReplay.toCurl(req)
        assertTrue(curl.contains("'http://localhost/a'\\''b?x=1&y=2'"))
        assertTrue(curl.contains("-H 'X-Note: O'\\''Brien'"))
        assertTrue(curl.contains("--data-raw '@a'\\''\n\$HOME'"))
        assertFalse(PacketReplay.toCurl(req.copy(method = "GET")).contains("--data-raw"))
    }

    @Test fun exportedCurlReachesLoopbackWithLiteralTextAndBinaryBytes() = runBlocking {
        assumeTrue(File("/bin/sh").canExecute() && File("/usr/bin/curl").canExecute())
        val bytes = byteArrayOf(0, 0xff.toByte(), 13, 10)
        val text = "@a'b\n\$(printf expanded)"
        val seen = loopback(response(), response()) { base ->
            val draft = ReplayRequest("POST", "$base/a'b?x=1&y=2", "X-Note: O'Brien", text)
            for (req in listOf(draft, draft.copy(bodyBase64 = Base64.getEncoder().encodeToString(bytes), bodyMode = ReplayBodyMode.BASE64))) {
                val command = PacketReplay.toCurl(req)
                val process = ProcessBuilder("/bin/sh", "-c", command).apply {
                    environment()["NO_PROXY"] = "127.0.0.1"
                    environment()["no_proxy"] = "127.0.0.1"
                    redirectErrorStream(true)
                }.start()
                try {
                    assertTrue(process.waitFor(5, TimeUnit.SECONDS))
                    assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())
                } finally {
                    process.destroy()
                }
            }
        }
        seen.forEach {
            assertEquals("O'Brien", it.header("X-Note"))
            assertEquals("POST /a'b?x=1&y=2 HTTP/1.1", it.startLine)
        }
        assertArrayEquals(text.toByteArray(), seen.first().body)
        assertArrayEquals(bytes, seen.last().body)
    }
}
