package dev.utap.data

import org.json.JSONObject
import java.net.URI
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64
import kotlin.math.roundToInt

object HarImporter {
    fun import(rawText: String, idStart: Long = 1L): Result<List<Packet>> = runCatching {
        require(rawText.isNotBlank()) { AppI18n.pick("Import file is empty", "导入文件为空", "匯入檔案為空", "インポートファイルが空です") }
        val root = parseJsonObject(rawText)
        val packets = when {
            root.has("log") -> {
                val log = root.getJSONObject("log")
                val entries = log.getJSONArray("entries")
                val utap = log.optJSONObject("creator")?.optString("name") == "uTap"
                List(entries.length()) { i ->
                    try {
                        fromEntry(entries.getJSONObject(i), Math.addExact(idStart, i.toLong()), utap)
                    } catch (e: Exception) {
                        throw IllegalArgumentException(AppI18n.pick("HAR entry #${i + 1} is invalid: ${e.message}", "第 ${i + 1} 条 HAR 记录无效：${e.message}", "第 ${i + 1} 筆 HAR 記錄無效：${e.message}", "HAR エントリ #${i + 1} が無効です: ${e.message}"), e)
                    }
                }
            }
            root.has("events") -> PacketJsonCodec.decodeAll(root.getJSONArray("events"))
            root.has("favorites") -> root.getJSONArray("favorites").mapObjects {
                PacketJsonCodec.decode(it.getJSONObject("packet"))
            }
            else -> error(AppI18n.pick("Unsupported file format; choose HAR, uTap packet, or favorites JSON", "不支持的文件格式，请选择 HAR、uTap 报文或收藏 JSON", "不支援的檔案格式，請選擇 HAR、uTap 封包或收藏 JSON", "未対応のファイル形式です。HAR・uTap パケット・お気に入り JSON を選択してください"))
        }
        require(packets.isNotEmpty()) { AppI18n.pick("No importable packets found in file", "文件中没有可导入的报文", "檔案中沒有可匯入的封包", "ファイルにインポート可能なパケットがありません") }
        require(packets.distinctBy { it.id }.size == packets.size) { AppI18n.pick("File contains duplicate packet IDs", "文件包含重复的报文 ID", "檔案包含重複的封包 ID", "ファイルに重複したパケット ID が含まれています") }
        packets
    }.recoverCatching { throw IllegalArgumentException(AppI18n.pick("Import failed: ${it.message}", "导入失败：${it.message}", "匯入失敗：${it.message}", "インポート失敗: ${it.message}"), it) }

    private fun fromEntry(entry: JSONObject, id: Long, utap: Boolean): Packet {
        val req = entry.getJSONObject("request")
        val resp = entry.optJSONObject("response") ?: JSONObject()
        val meta = entry.optJSONObject("_utap") ?: JSONObject()
        val uri = URI(req.getString("url"))
        val host = uri.rawAuthority?.substringAfterLast('@').orEmpty()
        require(host.isNotBlank()) { AppI18n.harMissingHost() }
        val path = uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) { AppI18n.harOnlyHttpHttps() }
        val method = req.getString("method")
        val protocol = version(req.optString("httpVersion", resp.optString("httpVersion")))
        val status = resp.nullableInt("status")?.takeIf { it > 0 }
        val request = body(req, req.optJSONObject("postData"), meta.optBoolean("requestBodyDecoded", true), uri.scheme, utap)
        val response = body(resp, resp.optJSONObject("content"), meta.optBoolean("responseBodyDecoded", true))
        val truncated = meta.optBoolean("truncated")
        val note = listOf(meta.optString("decodingNote"), request.note, response.note)
            .filter(String::isNotBlank).joinToString("\n")

        val timestamp = try {
            OffsetDateTime.parse(entry.optString("startedDateTime")).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            System.currentTimeMillis()
        }
        return Packet(
            id = id, timestamp = timestamp, app = meta.optString("app", AppI18n.unknownApp()),
            packageName = meta.optString("packageName"), uid = meta.nullableInt("uid"), pid = meta.optInt("pid"),
            host = host, path = path, method = method, protocol = protocol, status = status,
            durationMs = entry.optDouble("time").takeIf { it.isFinite() && it >= 0 }?.roundToInt(),
            bytes = listOf(req to request, resp to response).sumOf { (part, body) ->
                part.optLong("headersSize", -1).coerceAtLeast(0) +
                    (part.optLong("bodySize", -1).takeIf { it >= 0 } ?: body.bytes.size.toLong())
            },
            connectionId = meta.optString("connectionId"), streamId = meta.nullableInt("streamId"),
            truncated = truncated, decodingNote = note, direction = if (status == null) AppI18n.directionRequest() else AppI18n.directionResponse(),
            requestHeaders = request.headers, responseHeaders = response.headers,
            request = request.preview("$method $path $protocol"),
            response = response.preview(listOfNotNull(status?.let { "${version(resp.optString("httpVersion", protocol))} $it" },
                resp.optString("statusText").takeIf(String::isNotBlank)).joinToString(" ")),
            requestBodyBase64 = BodyPreview.base64(request.bytes), responseBodyBase64 = BodyPreview.base64(response.bytes),
            requestBodyDecoded = request.decoded, responseBodyDecoded = response.decoded,
            requestComplete = meta.optBoolean("requestComplete", !truncated && request.note.isBlank()),
            responseComplete = meta.optBoolean("responseComplete", status != null && !truncated && response.note.isBlank()),
        )
    }

    private fun version(raw: String) = when (raw.uppercase()) {
        "H2", "HTTP/2.0", "HTTP/2" -> "HTTP/2"
        "H3", "HTTP/3.0", "HTTP/3" -> "HTTP/3"
        "" -> "HTTP"
        else -> raw.uppercase()
    }

    private data class HarBody(val headers: String, val bytes: ByteArray, val decoded: Boolean, val note: String) {
        fun preview(startLine: String): String {
            val head = listOf(startLine, headers).filter(String::isNotBlank).joinToString("\n")
            if (bytes.isEmpty()) return head
            val body = BodyPreview.prepare(bytes, headers, decoded)
            if (body.error.isNotBlank()) return "$head\n\n${body.error}"
            val display = when (body.kind) {
                BodyKind.BINARY, BodyKind.IMAGE -> AppI18n.binaryBodyHeader(bytes.size)
                BodyKind.PROTOBUF, BodyKind.GRPC -> runCatching { BodyPreview.format(body, headers) }
                    .getOrElse { AppI18n.binaryBodyHeader(bytes.size) }
                else -> body.text
            }
            return "$head\n\n$display"
        }
    }

    private fun body(
        message: JSONObject, content: JSONObject?, alreadyDecoded: Boolean, scheme: String? = null, legacyPost: Boolean = false,
    ): HarBody {
        val lines = message.optJSONArray("headers")?.mapObjects {
            "${it.getString("name")}: ${it.getString("value")}"
        }.orEmpty().toMutableList()
        if (scheme.equals("http", true)) {
            lines.removeAll { it.startsWith(":scheme:", true) }
            lines.add(0, ":scheme: http")
        }
        val mime = content?.optString("mimeType").orEmpty()
        if (mime.isNotBlank() && lines.none { it.startsWith("content-type:", true) }) lines.add("Content-Type: $mime")
        val headers = lines.joinToString("\n")
        val text = content?.takeUnless { it.isNull("text") }?.getString("text")
        val encoding = content?.optString("encoding", content.optString("_encoding")).orEmpty()
        // Older uTap versions omitted the encoding marker for binary POSTs. Their bodySize
        // was the original byte length, which distinguishes Base64 from literal ASCII text.
        val legacyBytes = if (legacyPost && text != null && encoding.isEmpty() &&
            text.length > message.optLong("bodySize", -1) && message.optLong("bodySize", -1) > 0) {
            runCatching { Base64.getDecoder().decode(text) }.getOrNull()
                ?.takeIf { it.size.toLong() == message.optLong("bodySize") }
        } else null
        val bytes = when {
            text == null -> byteArrayOf()
            legacyBytes != null -> legacyBytes
            encoding.equals("base64", true) -> try {
                Base64.getDecoder().decode(text.filterNot(Char::isWhitespace))
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException(AppI18n.harInvalidBase64(), e)
            }
            encoding.isBlank() || encoding.equals("utf-8", true) -> text.toByteArray(BodyPreview.charset(headers))
            else -> error(AppI18n.harUnsupportedEncoding(encoding))
        }
        val missing = text == null && (message.optLong("bodySize") > 0 || (content?.optLong("size") ?: 0) > 0)
        val note = when {
            missing -> AppI18n.harMissingBody()
            !alreadyDecoded -> AppI18n.harUncompressedRawBody()
            else -> ""
        }
        return HarBody(headers, bytes, bytes.isNotEmpty() && alreadyDecoded && legacyBytes == null, note)
    }
}
