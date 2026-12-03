package dev.utap.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Exports captured packets as standard HAR 1.2 compatible with Chrome DevTools, Charles, Proxyman, and Reqable. */
object HarExporter {
    private val isoFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    private fun parseHeaders(raw: String): JSONArray = JSONArray().apply {
        raw.lineSequence().forEach { line ->
            if (line.isBlank() || line.startsWith(':')) return@forEach
            val sep = line.indexOf(':')
            if (sep <= 0) return@forEach
            val name = line.substring(0, sep).trim()
            if (name.startsWith("HTTP/", ignoreCase = true) || name.contains(' ')) return@forEach
            put(JSONObject().apply {
                put("name", name)
                put("value", line.substring(sep + 1).trim())
            })
        }
    }

    private fun parseQueryString(path: String): JSONArray = JSONArray().apply {
        if (!path.contains('?')) return@apply
        BodyPreview.parameters(path.substringAfter('?')).forEach { field ->
            put(JSONObject().apply {
                put("name", field.name)
                put("value", field.value)
            })
        }
    }

    fun export(packets: List<Packet>, version: String = "0.7.0"): String {
        val entries = JSONArray()
        packets.reversed().forEach { p ->
            val url = PacketActions.url(p)
            val reqBytes = runCatching { Base64.getDecoder().decode(p.requestBodyBase64) }.getOrDefault(byteArrayOf())
            val respBytes = runCatching { Base64.getDecoder().decode(p.responseBodyBase64) }.getOrDefault(byteArrayOf())
            val reqPrepared = if (reqBytes.isNotEmpty()) BodyPreview.prepare(reqBytes, p.requestHeaders, p.requestBodyDecoded) else null
            val respPrepared = if (respBytes.isNotEmpty()) BodyPreview.prepare(respBytes, p.responseHeaders, p.responseBodyDecoded) else null
            val httpVersion = when {
                p.protocol.startsWith("HTTP/2", true) -> "HTTP/2.0"
                p.protocol.startsWith("HTTP/1.0", true) -> "HTTP/1.0"
                else -> "HTTP/1.1"
            }
            val duration = (p.durationMs ?: 0).coerceAtLeast(0)

            val requestJson = JSONObject().apply {
                put("method", p.method)
                put("url", url)
                put("httpVersion", httpVersion)
                put("cookies", JSONArray())
                put("headers", parseHeaders(p.requestHeaders))
                put("queryString", parseQueryString(p.path))
                put("headersSize", -1)
                put("bodySize", reqBytes.size)
                if (reqBytes.isNotEmpty() && reqPrepared != null) {
                    put("postData", JSONObject().apply {
                        put("mimeType", reqPrepared.mime.ifBlank { "application/octet-stream" })
                        val isText = reqPrepared.error.isBlank() && reqPrepared.kind !in listOf(BodyKind.BINARY, BodyKind.IMAGE, BodyKind.GRPC, BodyKind.PROTOBUF)
                        put("text", if (isText) reqPrepared.text else Base64.getEncoder().encodeToString(reqPrepared.bytes))
                        if (!isText) put("encoding", "base64")
                    })
                }
            }

            val contentJson = JSONObject().apply {
                val decodedSize = respPrepared?.bytes?.size ?: respBytes.size
                put("size", decodedSize)
                put("mimeType", respPrepared?.mime?.ifBlank { BodyPreview.mime(p.responseHeaders) }?.ifBlank { "application/octet-stream" } ?: "application/octet-stream")
                if (respBytes.isNotEmpty() && respPrepared != null) {
                    val isText = respPrepared.error.isBlank() && respPrepared.kind !in listOf(BodyKind.BINARY, BodyKind.IMAGE, BodyKind.GRPC, BodyKind.PROTOBUF)
                    if (isText) {
                        put("text", respPrepared.text)
                    } else {
                        put("text", Base64.getEncoder().encodeToString(respPrepared.bytes))
                        put("encoding", "base64")
                    }
                } else {
                    put("text", "")
                }
            }

            val responseJson = JSONObject().apply {
                put("status", p.status ?: 0)
                put("statusText", statusText(p.status))
                put("httpVersion", httpVersion)
                put("cookies", JSONArray())
                put("headers", parseHeaders(p.responseHeaders))
                put("content", contentJson)
                put("redirectURL", BodyPreview.header(p.responseHeaders, "location"))
                put("headersSize", -1)
                put("bodySize", respBytes.size)
            }

            entries.put(JSONObject().apply {
                put("startedDateTime", isoFormat.get()!!.format(Date(p.timestamp)))
                put("time", duration)
                put("request", requestJson)
                put("response", responseJson)
                put("cache", JSONObject())
                put("timings", JSONObject().apply {
                    put("send", 0)
                    put("wait", duration)
                    put("receive", 0)
                })
                put("_utap", JSONObject().apply {
                    put("id", p.id)
                    put("app", p.app)
                    put("packageName", p.packageName)
                    put("uid", p.uid ?: JSONObject.NULL)
                    put("pid", p.pid)
                    put("connectionId", p.connectionId)
                    put("streamId", p.streamId ?: JSONObject.NULL)
                    put("requestComplete", p.requestComplete)
                    put("responseComplete", p.responseComplete)
                    if (reqPrepared?.error?.isNotBlank() == true) put("requestBodyDecoded", false)
                    if (respPrepared?.error?.isNotBlank() == true) put("responseBodyDecoded", false)
                    put("truncated", p.truncated)
                    put("decodingNote", p.decodingNote)
                })
            })
        }

        return JSONObject().apply {
            put("log", JSONObject().apply {
                put("version", "1.2")
                put("creator", JSONObject().apply {
                    put("name", "uTap")
                    put("version", version)
                })
                put("entries", entries)
            })
        }.toString(2)
    }

    private fun statusText(code: Int?): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        null -> ""
        else -> ""
    }
}
