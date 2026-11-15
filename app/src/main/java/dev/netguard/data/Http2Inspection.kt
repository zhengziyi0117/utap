package dev.netguard.data

/** Inspect complete HTTP/2 frames within one hook event. Keep original bytes separately. */
object Http2Inspection {
    data class Result(val headerText: String, val host: String?, val path: String?, val method: String?, val status: Int?, val stream: Int?)
    fun inspect(data: ByteArray): Result? {
        val preface = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray()
        var offset = if(data.size >= preface.size && data.copyOfRange(0, preface.size).contentEquals(preface)) preface.size else 0
        val description = StringBuilder()
        var host: String? = null; var path: String? = null; var method: String? = null; var status: Int? = null; var stream: Int? = null
        var frames = 0
        while(offset + 9 <= data.size) {
            fun u(i: Int) = data[offset + i].toInt() and 255
            val length = (u(0) shl 16) or (u(1) shl 8) or u(2)
            val type = u(3); val flags = u(4)
            val id = ((u(5) and 127) shl 24) or (u(6) shl 16) or (u(7) shl 8) or u(8)
            if(type > 9 || length > 65536 || offset + 9 + length > data.size || (type in listOf(4, 6) && id != 0)) break
            frames++
            description.append("HTTP/2 ${when(type) { 0 -> "DATA"; 1 -> "HEADERS"; 3 -> "RST_STREAM"; 4 -> "SETTINGS"; 6 -> "PING"; 7 -> "GOAWAY"; 8 -> "WINDOW_UPDATE"; 9 -> "CONTINUATION"; else -> "FRAME $type" }} · stream=$id · $length bytes\n")
            if(type == 1 && flags and 4 != 0 && length > 0) {
                var start = offset + 9
                val end = start + length
                val padding = if(flags and 8 != 0) data[start++].toInt() and 255 else 0
                if(flags and 32 != 0) start += 5
                if(start <= end - padding) {
                    val headers = runCatching { Http2HeaderDecoder.decode(data.copyOfRange(start, end-padding)) }.getOrNull()
                    if(headers != null) {
                        // Expose actual decoded pseudo headers. A block depending on unknown
                        // previous HPACK state remains a frame, never guessed from another connection.
                        if(host == null && method == null && status == null) {
                            host = headers[":authority"]; path = headers[":path"]; method = headers[":method"]; status = headers[":status"]?.toIntOrNull(); stream = id
                        }
                        headers.forEach { (key, value) -> description.append(key).append(": ").append(value).append('\n') }
                    } else description.append("请求头依赖连接压缩上下文，保留原始帧\n")
                }
            }
            description.append('\n')
            offset += 9 + length
        }
        if(frames == 0) return null
        if(offset < data.size) description.append("剩余 ${data.size-offset} 字节可能为跨事件分片，未重组\n")
        return Result(description.toString(), host, path, method, status, stream)
    }
}
