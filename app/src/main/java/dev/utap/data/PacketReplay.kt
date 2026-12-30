package dev.utap.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class ReplayBodyMode {
    TEXT, BASE64;
    val label: String get() = when (this) {
        TEXT -> AppI18n.pick("Text", "文本", "文字", "テキスト")
        BASE64 -> AppI18n.pick("Base64 bytes", "Base64 字节", "Base64 位元組", "Base64 バイト")
    }
}
enum class ReplayProtocolMode {
    AUTO, HTTP_1_1;
    val label: String get() = when (this) {
        AUTO -> AppI18n.pick("Auto H2/H1", "自动 H2/H1", "自動 H2/H1", "自動 H2/H1")
        HTTP_1_1 -> AppI18n.pick("HTTP/1.1 only", "仅 HTTP/1.1", "僅 HTTP/1.1", "HTTP/1.1 のみ")
    }
}

data class ReplayOptions(
    val followRedirects: Boolean = false,
    val protocolMode: ReplayProtocolMode = ReplayProtocolMode.AUTO,
    val timeoutSec: Int = 20,
)

data class ReplayRequest(
    val method: String,
    val url: String,
    val headersText: String,
    val bodyText: String,
    val bodyBase64: String = "",
    val bodyMode: ReplayBodyMode = ReplayBodyMode.TEXT,
)

data class ReplayResult(
    val statusCode: Int = 0,
    val statusMessage: String = "",
    val protocol: String = "",
    val durationMs: Long = 0,
    val headersText: String = "",
    val bodyBytes: ByteArray = byteArrayOf(),
    val bodyPreview: String = "",
    val truncated: Boolean = false,
    val error: String = "",
    val tlsVersion: String = "",
    val cipherSuite: String = "",
    val finalUrl: String = "",
    val sentHeadersText: String = "",
    val bodyPreviewFailed: Boolean = false,
)

object PacketReplay {
    private val managedHeaders = setOf(
        "content-length", "host", "transfer-encoding", "connection", "keep-alive",
        "proxy-connection", "upgrade", "te", "trailer",
    )
    internal val methods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
    private val binaryKinds = setOf(BodyKind.BINARY, BodyKind.IMAGE, BodyKind.GRPC, BodyKind.PROTOBUF)
    private val baseClient by lazy { OkHttpClient() }

    fun blank() = ReplayRequest("GET", "https://", "User-Agent: uTap-Replay\nAccept: */*", "")

    fun fromPacket(p: Packet): ReplayRequest {
        val method = p.method.uppercase().takeIf { it in methods } ?: "GET"
        val url = PacketActions.url(p)
        val raw = runCatching { decodeBytes(p.requestBodyBase64) }.getOrNull()
        val prepared = raw?.takeIf { it.isNotEmpty() }?.let { BodyPreview.prepare(it, p.requestHeaders, p.requestBodyDecoded) }
        // A multipart upload or a misleading text MIME type may contain bytes a text editor cannot round-trip.
        val useBytes = when {
            raw == null -> true
            prepared == null -> false
            prepared.kind in binaryKinds || prepared.error.isNotBlank() -> true
            else -> !prepared.bytes.contentEquals(prepared.text.toByteArray(BodyPreview.charset(p.requestHeaders)))
        }
        val headers = filterHeaders(parseHeaders(p.requestHeaders))
            .filterNot { (name, _) ->
                name.equals("accept-encoding", true) ||
                    ((p.requestBodyDecoded || (prepared != null && !useBytes)) && name.equals("content-encoding", true))
            }
            .joinToString("\n") { (name, value) -> "$name: $value" }
        return ReplayRequest(
            method = method, url = url, headersText = headers,
            bodyText = if (useBytes) "" else prepared?.text.orEmpty(),
            bodyBase64 = p.requestBodyBase64,
            bodyMode = if (useBytes) ReplayBodyMode.BASE64 else ReplayBodyMode.TEXT,
        )
    }

    private fun decodeBytes(text: String): ByteArray = try {
        Base64.getDecoder().decode(text.filterNot(Char::isWhitespace))
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException(AppI18n.invalidBase64Body(e.message), e)
    }

    fun parseHeaders(headersText: String): List<Pair<String, String>> = parseHeaders(headersText, strict = false)

    private fun parseHeaders(headersText: String, strict: Boolean) = headersText.lineSequence()
        .mapIndexedNotNull { index, input ->
            val line = input.trim()
            if (line.isEmpty() || line.startsWith(':')) return@mapIndexedNotNull null
            val idx = line.indexOf(':')
            val name = line.substringBefore(':').trim()
            if (idx <= 0 || name.any(Char::isWhitespace)) {
                require(!strict) { AppI18n.invalidHeaderLine(index + 1) }
                null
            } else name to line.substring(idx + 1).trim()
        }.toList()

    private fun filterHeaders(headers: List<Pair<String, String>>): List<Pair<String, String>> {
        val skipped = managedHeaders + headers.filter { it.first.equals("connection", true) }
            .flatMap { it.second.split(',') }.map { it.trim().lowercase() }
        return headers.filterNot { it.first.lowercase() in skipped }
    }

    private fun buildRequest(req: ReplayRequest): Request {
        val url = req.url.trim()
        require(url.startsWith("http://", true) || url.startsWith("https://", true)) {
            AppI18n.invalidUrlScheme()
        }
        val builder = try {
            Request.Builder().url(url)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(AppI18n.invalidUrlFormat(e.message), e)
        }
        val headers = filterHeaders(parseHeaders(req.headersText, strict = true))
        headers.forEach { (name, value) -> builder.addHeader(name, value) }
        if (headers.none { it.first.equals("User-Agent", true) }) builder.header("User-Agent", "uTap-Replay")
        // Own gzip negotiation so the result retains the encoded bytes and BodyPreview decodes them once.
        if (headers.none { it.first.equals("Accept-Encoding", true) || it.first.equals("Range", true) }) {
            builder.header("Accept-Encoding", "gzip")
        }

        val method = req.method.trim().uppercase().ifBlank { "GET" }
        val body = if (method == "GET" || method == "HEAD") null else {
            val binary = req.bodyMode == ReplayBodyMode.BASE64
            val declaredType = headers.lastOrNull { it.first.equals("Content-Type", true) }?.second
            val bytes = if (binary) decodeBytes(req.bodyBase64) else {
                val charset = BodyPreview.charset("Content-Type: ${declaredType.orEmpty()}")
                req.bodyText.toByteArray(charset).also {
                    require(it.toString(charset) == req.bodyText) { AppI18n.bodyUnencodableCharset(charset.name()) }
                }
            }
            if (bytes.isEmpty() && method in listOf("OPTIONS", "DELETE")) null else {
                val type = declaredType ?: when {
                    binary -> "application/octet-stream"
                    req.bodyText.trimStart().startsWith("{") || req.bodyText.trimStart().startsWith("[") -> "application/json; charset=utf-8"
                    else -> "text/plain; charset=utf-8"
                }
                bytes.toRequestBody(type.toMediaTypeOrNull())
            }
        }
        return builder.method(method, body).build()
    }

    fun toCurl(req: ReplayRequest): String {
        val request = buildRequest(req)
        fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"
        val args = mutableListOf("curl --globoff -X ${quote(request.method)} --url ${quote(request.url.toString())}")
        if (request.method == "HEAD") args += "--head"
        // cURL otherwise supplies form encoding for --data, even for binary bodies.
        val headers = request.headers.newBuilder().apply {
            request.body?.contentType()?.let { set("Content-Type", it.toString()) }
        }.build()
        if (headers["Accept"] == null) args += "-H 'Accept:'"
        headers.forEach { (name, value) ->
            args += "-H " + quote(if (value.isEmpty()) "$name;" else "$name: $value")
        }
        var prefix = ""
        request.body?.let { body ->
            val bytes = Buffer().use { buffer ->
                body.writeTo(buffer)
                buffer.readByteArray()
            }
            if (req.bodyMode == ReplayBodyMode.TEXT && '\u0000' !in req.bodyText && bytes.contentEquals(req.bodyText.toByteArray())) {
                args += "--data-raw ${quote(req.bodyText)}"
            } else {
                prefix = "printf '%s' ${quote(Base64.getEncoder().encodeToString(bytes))} | base64 -d | "
                args += "--data-binary @-"
            }
        }
        return prefix + args.joinToString(" \\\n  ")
    }

    suspend fun execute(req: ReplayRequest, client: OkHttpClient?): ReplayResult =
        execute(req, ReplayOptions(), client)

    suspend fun execute(
        req: ReplayRequest,
        options: ReplayOptions = ReplayOptions(),
        customClient: OkHttpClient? = null,
    ): ReplayResult = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        try {
            val request = buildRequest(req)
            val timeout = options.timeoutSec.coerceIn(5, 60).toLong()
            val protocols = when (options.protocolMode) {
                ReplayProtocolMode.AUTO -> listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
                ReplayProtocolMode.HTTP_1_1 -> listOf(Protocol.HTTP_1_1)
            }
            val client = (customClient ?: baseClient).newBuilder()
                .followRedirects(options.followRedirects)
                .followSslRedirects(options.followRedirects)
                .protocols(protocols)
                .callTimeout(timeout, TimeUnit.SECONDS)
                .connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS)
                .writeTimeout(timeout, TimeUnit.SECONDS)
                .build()
            val call = client.newCall(request)
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    val result = call.execute().use { readResponse(it, start) }
                    continuation.resume(result)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ReplayResult(durationMs = elapsedMs(start), error = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun elapsedMs(start: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    private fun readResponse(resp: Response, start: Long): ReplayResult {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var truncated = false
        var error = ""
        try {
            resp.body?.byteStream()?.let { input ->
                while (true) {
                    val remaining = BodyInspection.LIMIT - out.size()
                    val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
                    if (count < 0) break
                    out.write(buffer, 0, minOf(count, remaining))
                    if (count > remaining) {
                        truncated = true
                        break
                    }
                }
            }
        } catch (e: IOException) {
            truncated = true
            error = AppI18n.responseInterrupted(e.message)
        }
        val duration = elapsedMs(start)
        val bytes = out.toByteArray()
        val headers = resp.headers.asText()
        val prepared = BodyPreview.prepare(bytes, headers)
        var previewFailed = false
        val preview = when {
            bytes.isEmpty() -> AppI18n.emptyBody()
            prepared.error.isNotBlank() -> "${prepared.error}\n\n${BodyInspection.hex(bytes)}"
            else -> try {
                BodyPreview.format(prepared, headers)
            } catch (e: Exception) {
                previewFailed = true
                val fallback = if (prepared.kind in binaryKinds) BodyInspection.hex(prepared.bytes) else prepared.text
                AppI18n.bodyParseFailed(prepared.kind.label, e.message, fallback)
            }
        }
        return ReplayResult(
            statusCode = resp.code, statusMessage = resp.message,
            protocol = if (resp.protocol == Protocol.HTTP_2) "HTTP/2" else resp.protocol.toString().uppercase(),
            tlsVersion = resp.handshake?.tlsVersion?.javaName.orEmpty(),
            cipherSuite = resp.handshake?.cipherSuite?.javaName.orEmpty(),
            finalUrl = resp.request.url.toString(), durationMs = duration,
            sentHeadersText = resp.networkResponse?.let(::sentHeaders).orEmpty(),
            headersText = headers, bodyBytes = bytes, bodyPreview = preview, truncated = truncated, error = error,
            bodyPreviewFailed = previewFailed,
        )
    }

    private fun Headers.asText() = joinToString("\n") { (name, value) -> "$name: $value" }

    private fun sentHeaders(network: Response): String {
        val request = network.request
        if (network.protocol != Protocol.HTTP_2) return request.headers.asText()
        // OkHttp's bridge records logical headers. HTTP/2 transmits pseudo-headers and omits Connection/Host.
        val url = request.url
        val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val fields = mutableListOf(":method: ${request.method}", ":path: $path")
        request.header("Host")?.let { fields += ":authority: $it" }
        fields += ":scheme: ${url.scheme}"
        val skipped = setOf("connection", "host", "keep-alive", "proxy-connection", "transfer-encoding", "encoding", "upgrade")
        request.headers.forEach { (name, value) ->
            val lower = name.lowercase()
            if (lower !in skipped && (lower != "te" || value == "trailers")) fields += "$lower: $value"
        }
        return fields.joinToString("\n")
    }
}
