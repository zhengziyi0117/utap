package dev.utap.data

import org.json.JSONObject
import java.net.URI
import java.util.Base64

enum class CodeLanguage(val label: String) {
    CURL("cURL"), PYTHON("Python (requests)"), JAVASCRIPT("JavaScript (fetch)"),
    KOTLIN_OKHTTP("Kotlin (OkHttp)"), RAW_HTTP("Raw HTTP")
}

object CodeGenerator {
    // Python and Kotlin both accept these escapes. Kotlin additionally interpolates dollar signs.
    private fun literal(value: String, kotlin: Boolean = false): String = buildString {
        append('"')
        for (ch in value) append(when (ch) {
            '"' -> "\\\""
            '\\' -> "\\\\"
            '\n' -> "\\n"
            '\r' -> "\\r"
            '\t' -> "\\t"
            '$' -> if (kotlin) "\\$" else "$"
            else -> if (ch.isISOControl()) "\\u%04x".format(ch.code) else ch.toString()
        })
        append('"')
    }

    fun generate(packet: Packet, language: CodeLanguage): String {
        if (language == CodeLanguage.CURL) return PacketActions.curl(packet)
        val url = PacketActions.url(packet)
        val method = packet.method.ifBlank { "GET" }
        val headers = packet.requestHeaders.lineSequence().takeWhile { it.isNotBlank() }
            .filter { it.substringBefore(':').matches(headerName) && ':' in it }
            .map { it.substringBefore(':') to it.substringAfter(':').trim() }
            .filterNot { (name, _) -> name.lowercase() in managedHeaders ||
                (packet.requestBodyDecoded && name.equals("content-encoding", true)) }
            .toList()
        val bytes = Base64.getDecoder().decode(packet.requestBodyBase64.filterNot(Char::isWhitespace))
        val body = bytes.toString(Charsets.UTF_8)
        val binary = !body.toByteArray().contentEquals(bytes) || body.any { it.isISOControl() && it !in "\n\r\t" } ||
            (bytes.isNotEmpty() && BodyPreview.mime(packet.requestHeaders) == "application/octet-stream")
        val encoded = if (binary) Base64.getEncoder().encodeToString(bytes) else ""
        return when (language) {
            CodeLanguage.RAW_HTTP -> {
                val uri = runCatching { URI(url) }.getOrNull()
                val target = if (packet.path.startsWith("http", true) && uri != null)
                    uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                else packet.path.ifBlank { "/" }
                val version = packet.requestHeaders.lineSequence().firstOrNull()?.substringAfterLast(' ')
                    ?.takeIf { it.matches(httpVersion) } ?: packet.protocol.takeIf { it.matches(httpVersion) } ?: "HTTP/1.1"
                val host = BodyPreview.header(packet.requestHeaders, "Host").ifBlank { uri?.rawAuthority ?: packet.host }
                buildString {
                    append("$method $target $version\nHost: $host\n")
                    headers.forEach { (name, value) -> append("$name: $value\n") }
                    if (bytes.isNotEmpty() || BodyPreview.header(packet.requestHeaders, "Content-Length").isNotEmpty())
                        append("Content-Length: ${bytes.size}\n")
                    append('\n')
                    append(if (binary) bytes.toString(Charsets.ISO_8859_1) else body)
                }
            }
            CodeLanguage.PYTHON -> {
                val json = !binary && BodyPreview.kind(packet.requestHeaders, body) == BodyKind.JSON &&
                    runCatching { BodyInspection.pretty(body) }.isSuccess
                buildString {
                    if (binary) append("import base64\n")
                    if (json) append("import json\n")
                    append("import requests\n\nurl = ${literal(url)}\nheaders = {\n")
                    // requests accepts a mapping. Fold split HTTP/2 Cookie fields with the cookie delimiter.
                    for ((key, fields) in headers.groupBy { it.first.lowercase() }) {
                        val separator = if (key == "cookie") "; " else ", "
                        val value = fields.joinToString(separator) { it.second }
                        append("    ${literal(fields.first().first)}: ${literal(value)},\n")
                    }
                    append("}\nresponse = requests.request(${literal(method)}, url, headers=headers")
                    when {
                        binary -> append(", data=base64.b64decode(${literal(encoded)})")
                        json -> append(", json=json.loads(${literal(body)})")
                        body.isNotEmpty() -> append(", data=${literal(body)}.encode(\"utf-8\")")
                    }
                    append(")")
                }
            }
            CodeLanguage.JAVASCRIPT -> buildString {
                append("const url = ${JSONObject.quote(url)};\nfetch(url, {\n  method: ${JSONObject.quote(method)},\n  headers: [\n")
                headers.forEach { (name, value) -> append("    [${JSONObject.quote(name)}, ${JSONObject.quote(value)}],\n") }
                append("  ],\n")
                if (bytes.isNotEmpty() && method.uppercase() !in setOf("GET", "HEAD")) {
                    val expression = if (binary) "Uint8Array.from(atob(${JSONObject.quote(encoded)}), c => c.charCodeAt(0))"
                        else JSONObject.quote(body)
                    append("  body: $expression,\n")
                }
                append("});")
            }
            CodeLanguage.KOTLIN_OKHTTP -> buildString {
                append("import okhttp3.Request\nimport okhttp3.RequestBody.Companion.toRequestBody\n\n")
                append("val request = Request.Builder()\n    .url(${literal(url, true)})\n")
                headers.forEach { (name, value) ->
                    append("    .addHeader(${literal(name, true)}, ${literal(value, true)})\n")
                }
                val expression = when {
                    method.uppercase() in setOf("GET", "HEAD") -> "null"
                    binary -> "java.util.Base64.getDecoder().decode(${literal(encoded)}).toRequestBody()"
                    body.isNotEmpty() || method.uppercase() in setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT") ->
                        "${literal(body, true)}.toRequestBody()"
                    else -> "null"
                }
                append("    .method(${literal(method, true)}, $expression)\n    .build()")
            }
            CodeLanguage.CURL -> PacketActions.curl(packet)
        }
    }

    private val managedHeaders = setOf("content-length", "transfer-encoding", "host")
    private val headerName = Regex("[!#$%&'*+.^_\u0060|~A-Za-z0-9-]+")
    private val httpVersion = Regex("HTTP/[0-9]+(?:\\.[0-9]+)?")
}
