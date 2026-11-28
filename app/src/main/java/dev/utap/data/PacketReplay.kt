package dev.utap.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit

data class ReplayRequest(
    val method: String,
    val url: String,
    val headersText: String,
    val bodyText: String,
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
)

/** Edits and replays a captured HTTP request locally via OkHttp without automatic redirect hiding. */
object PacketReplay {
    private val skipHeaders = setOf("content-length", "host", "transfer-encoding", "connection", "accept-encoding")
    private val allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun fromPacket(p: Packet): ReplayRequest {
        val method = p.method.uppercase().takeIf { it in allowedMethods } ?: "GET"
        val path = if (p.path.startsWith("/")) p.path else "/${p.path}"
        val url = "https://${p.host}$path"
        val headers = p.requestHeaders.lineSequence()
            .filter { line ->
                if (line.isBlank() || line.startsWith(':')) return@filter false
                val idx = line.indexOf(':')
                if (idx <= 0) return@filter false
                val name = line.substring(0, idx).trim()
                if (name.contains(' ')) return@filter false
                name.lowercase() !in skipHeaders
            }
            .joinToString("\n")
        val rawBody = runCatching { Base64.getDecoder().decode(p.requestBodyBase64) }.getOrDefault(byteArrayOf())
        val bodyText = if (rawBody.isEmpty()) "" else {
            val prepared = BodyPreview.prepare(rawBody, p.requestHeaders)
            if (prepared.kind in listOf(BodyKind.BINARY, BodyKind.IMAGE, BodyKind.GRPC, BodyKind.PROTOBUF)) ""
            else prepared.text
        }
        return ReplayRequest(method, url, headers, bodyText)
    }

    fun parseHeaders(headersText: String): List<Pair<String, String>> = headersText.lineSequence()
        .mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(':')) return@mapNotNull null
            val idx = trimmed.indexOf(':')
            if (idx <= 0) return@mapNotNull null
            val name = trimmed.substring(0, idx).trim()
            val value = trimmed.substring(idx + 1).trim()
            if (name.isEmpty() || name.contains(' ')) null else name to value
        }.toList()

    suspend fun execute(req: ReplayRequest, customClient: OkHttpClient? = null): ReplayResult = withContext(Dispatchers.IO) {
        val url = req.url.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            return@withContext ReplayResult(error = "URL 必须以 http:// 或 https:// 开头")
        }
        val method = req.method.trim().uppercase().ifBlank { "GET" }
        val headers = parseHeaders(req.headersText)
        val contentType = headers.firstOrNull { it.first.equals("content-type", true) }?.second
            ?: if (req.bodyText.trimStart().startsWith("{") || req.bodyText.trimStart().startsWith("[")) "application/json; charset=utf-8" else "text/plain; charset=utf-8"

        val builder = try {
            Request.Builder().url(url)
        } catch (e: Exception) {
            return@withContext ReplayResult(error = "URL 格式无效：${e.message}")
        }
        headers.forEach { (k, v) ->
            if (!k.equals("content-length", true) && !k.equals("host", true)) {
                runCatching { builder.addHeader(k, v) }
            }
        }
        val body = when (method) {
            "GET", "HEAD" -> null
            "DELETE", "OPTIONS" -> if (req.bodyText.isNotEmpty()) req.bodyText.toRequestBody(contentType.toMediaTypeOrNull()) else null
            else -> req.bodyText.toRequestBody(contentType.toMediaTypeOrNull())
        }
        try {
            builder.method(method, body)
        } catch (e: Exception) {
            return@withContext ReplayResult(error = "请求方法配置失败：${e.message}")
        }

        val start = System.currentTimeMillis()
        runCatching {
            (customClient ?: client).newCall(builder.build()).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0)
                val out = ByteArrayOutputStream()
                var truncated = false
                resp.body?.byteStream()?.use { input ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (out.size() + n > BodyInspection.LIMIT) {
                            val remain = (BodyInspection.LIMIT - out.size()).coerceAtLeast(0)
                            if (remain > 0) out.write(buf, 0, remain)
                            truncated = true
                            break
                        }
                        out.write(buf, 0, n)
                    }
                }
                val respBytes = out.toByteArray()
                val respHeaders = (0 until resp.headers.size).joinToString("\n") { i ->
                    "${resp.headers.name(i)}: ${resp.headers.value(i)}"
                }
                val prepared = BodyPreview.prepare(respBytes, respHeaders)
                val preview = if (respBytes.isEmpty()) "（正文为空）"
                else runCatching { BodyPreview.format(prepared, respHeaders, prepared.kind) }.getOrDefault(prepared.text)
                ReplayResult(
                    statusCode = resp.code,
                    statusMessage = resp.message,
                    protocol = resp.protocol.toString().uppercase(),
                    durationMs = elapsed,
                    headersText = respHeaders,
                    bodyBytes = respBytes,
                    bodyPreview = preview,
                    truncated = truncated,
                )
            }
        }.getOrElse { e ->
            ReplayResult(
                durationMs = (System.currentTimeMillis() - start).coerceAtLeast(0),
                error = e.message ?: e.javaClass.simpleName,
            )
        }
    }
}
