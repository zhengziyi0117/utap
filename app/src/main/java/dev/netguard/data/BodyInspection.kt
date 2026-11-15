package dev.netguard.data

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/** Local tools, bounded decompression, and schema-free binary previews. No network requests. */
object BodyInspection {
    const val LIMIT = 262144
    fun unzip(data: ByteArray, encoding: String = ""): ByteArray {
        val encodings=encoding.split(',').map {it.trim().lowercase()}.filter {it.isNotEmpty() && it!="identity"}
        if(encodings.size>1) return encodings.reversed().fold(data) { bytes, type -> unzip(bytes,type) }
        require(encodings.isEmpty() || encodings.single() in listOf("gzip","deflate","br")) { "不支持的压缩格式：$encoding" }
        val gzip = encoding.contains("gzip", true) || (data.size >= 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte())
        val input = when { encoding.trim().equals("br",true) -> org.brotli.dec.BrotliInputStream(ByteArrayInputStream(data)); gzip -> GZIPInputStream(ByteArrayInputStream(data)); encoding.contains("deflate", true) -> InflaterInputStream(ByteArrayInputStream(data)); else -> return data }
        return input.use { stream ->
            val out=java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192)
            while(true) { val n=stream.read(buffer); if(n<0) break; require(out.size()+n<=LIMIT) { "解压结果超过 256 KB" };out.write(buffer,0,n) }
            out.toByteArray()
        }
    }
    fun pretty(text: String): String = when(val value = JSONTokener(text).nextValue()) {
        is JSONObject -> value.toString(2)
        is JSONArray -> value.toString(2)
        else -> error("内容不是 JSON 对象或数组")
    }
    fun hex(data: ByteArray): String = data.take(16384).chunked(16).mapIndexed { line, bytes ->
        "%06x  ".format(line*16) + bytes.joinToString(" ") { "%02x".format(it.toInt() and 255) }.padEnd(47) + "  " + bytes.map { if(it.toInt() in 32..126) it.toInt().toChar() else '.' }.joinToString("")
    }.joinToString("\n") + if(data.size > 16384) "\n… 十六进制预览仅显示前 16 KB" else ""
    fun preview(data: ByteArray, headers: String = ""): String {
        if(data.isEmpty()) return "（正文为空）"
        val encoding = headers.lineSequence().firstOrNull { it.startsWith("content-encoding:", true) }?.substringAfter(':')?.trim().orEmpty()
        val decoded = runCatching { unzip(data, encoding) }.getOrElse { return "解压失败或正文尚未完整：${it.message}\n\n" + hex(data) }
        if(headers.contains("application/grpc", true)) return grpc(decoded, headers.contains("grpc-encoding: gzip", true))
        val text = decoded.toString(Charsets.UTF_8)
        if(text.count { it == '\uFFFD' || (it.code < 32 && it !in "\n\r\t") } > text.length / 20) return "二进制正文 · ${decoded.size} bytes\n\n" + hex(decoded)
        if(text.trimStart().startsWith("{") || text.trimStart().startsWith("[")) return runCatching { pretty(text) }.getOrDefault(text)
        if(headers.contains("application/x-www-form-urlencoded", true)) return text.split('&').joinToString("\n") { entry ->
            val name = entry.substringBefore('='); val value = entry.substringAfter('=', "")
            runCatching { "${URLDecoder.decode(name, "UTF-8")}: ${URLDecoder.decode(value, "UTF-8")}" }.getOrDefault(entry)
        }
        return text
    }
    fun grpc(data: ByteArray, gzip: Boolean): String {
        val out = StringBuilder(); var offset = 0; var messages = 0
        while(offset + 5 <= data.size && messages < 64) {
            val compressed = data[offset].toInt() and 255
            val size = (1..4).fold(0L) { acc, i -> (acc shl 8) or (data[offset+i].toLong() and 255) }
            if(size > LIMIT || size > data.size - offset - 5) break
            var payload = data.copyOfRange(offset+5, offset+5+size.toInt())
            if(compressed == 1) {
                if(!gzip) { out.append("压缩 gRPC 消息需要 grpc-encoding: gzip\n"); break }
                payload = runCatching { unzip(payload, "gzip") }.getOrElse { out.append("gRPC 解压失败：${it.message}\n"); break }
            } else if(compressed != 0) break
            out.append("gRPC 消息 ${++messages} · ${payload.size} bytes\n")
            out.append(runCatching { protobuf(payload) }.getOrElse { hex(payload) }).append('\n')
            offset += 5 + size.toInt()
        }
        if(offset < data.size) out.append("剩余 ${data.size-offset} 字节：消息未完整或格式未知\n")
        return out.toString().ifBlank { "gRPC 正文为空" }
    }
    fun protobuf(data: ByteArray): String {
        var offset = 0; var fields = 0
        fun varint(): Long { var n = 0L; for(i in 0..9) { require(offset < data.size) { "不完整 varint" }; val b = data[offset++].toInt() and 255; n = n or ((b and 127).toLong() shl (7*i)); if(b and 128 == 0) return n }; error("varint 太长") }
        val out = StringBuilder("Protobuf 字段编号（无 schema）\n")
        while(offset < data.size && fields++ < 256) {
            val tag = varint(); val field = tag ushr 3; require(field > 0) { "无效字段" }
            val value = when((tag and 7).toInt()) {
                0 -> varint().toString()
                1 -> { require(offset+8 <= data.size); val b = data.copyOfRange(offset,offset+8); offset+=8; "fixed64 0x"+b.reversed().joinToString("") { "%02x".format(it.toInt() and 255) } }
                2 -> { val size = varint(); require(size in 0..(data.size-offset).toLong()); val b = data.copyOfRange(offset,offset+size.toInt()); offset+=size.toInt(); val text = b.toString(Charsets.UTF_8); if(text.all { it >= ' ' && it != '\uFFFD' }) JSONObject.quote(text) else "bytes(${b.size}) " + Base64.getEncoder().encodeToString(b) }
                5 -> { require(offset+4 <= data.size); val b = data.copyOfRange(offset,offset+4); offset+=4; "fixed32 0x"+b.reversed().joinToString("") { "%02x".format(it.toInt() and 255) } }
                else -> error("未知 wire type")
            }
            out.append("字段 $field: $value\n")
        }
        if(offset < data.size) out.append("… 字段预览上限 256\n")
        return out.toString()
    }
    fun transform(tool: String, text: String): String = when(tool) {
        "JSON 格式化" -> pretty(text)
        "Base64 解码" -> Base64.getDecoder().decode(text.filterNot {it.isWhitespace()}).toString(Charsets.UTF_8)
        "Base64 编码" -> Base64.getEncoder().encodeToString(text.toByteArray())
        "URL 解码" -> URLDecoder.decode(text, "UTF-8")
        "URL 编码" -> URLEncoder.encode(text, "UTF-8")
        "Hex → 文本" -> { val h = text.replace(Regex("\\s+"), ""); require(h.length % 2 == 0); h.chunked(2).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8) }
        "文本 → Hex" -> hex(text.toByteArray())
        "Brotli 解压" -> unzip(Base64.getDecoder().decode(text.filterNot {it.isWhitespace()}), "br").toString(Charsets.UTF_8)
        "Gzip 解压" -> unzip(Base64.getDecoder().decode(text.filterNot {it.isWhitespace()}), "gzip").toString(Charsets.UTF_8)
        "Protobuf" -> protobuf(Base64.getDecoder().decode(text.filterNot {it.isWhitespace()}))
        else -> text
    }
    val tools = listOf("JSON 格式化", "Base64 解码", "Base64 编码", "URL 解码", "URL 编码", "文本 → Hex", "Hex → 文本", "Gzip 解压", "Brotli 解压", "Protobuf")
}
