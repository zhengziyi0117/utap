package dev.utap.data

internal fun recognizableFrameType(type: Int) = type in 0..10 || type == 12 || type == 16

internal fun validFrameHeader(length: Int, type: Int, flags: Int, stream: Int, maxFrameSize: Int): Boolean {
    if (length > maxFrameSize) return false
    return when (type) {
        0 -> stream > 0 && (flags and 8 == 0 || length >= 1)
        1 -> stream > 0 && length >= (if (flags and 8 != 0) 1 else 0) + (if (flags and 32 != 0) 5 else 0)
        5 -> stream > 0 && length >= 4 + (if (flags and 8 != 0) 1 else 0)
        9 -> stream > 0
        2 -> stream > 0 && length == 5
        3 -> stream > 0 && length == 4
        4 -> stream == 0 && length % 6 == 0 && (flags and 1 == 0 || length == 0)
        6 -> stream == 0 && length == 8
        7 -> stream == 0 && length >= 8
        8 -> length == 4
        else -> true
    }
}

/** Inspect complete HTTP/2 frames within one hook event. Keep original bytes separately. */
object Http2Inspection {
    data class Result(val headerText: String, val host: String?, val path: String?, val method: String?, val status: Int?, val stream: Int?)
    fun inspect(data: ByteArray): Result? {
        val preface = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray()
        var offset = if(data.size >= preface.size && data.copyOfRange(0, preface.size).contentEquals(preface)) preface.size else 0
        val description = StringBuilder()
        var host: String? = null; var path: String? = null; var method: String? = null; var status: Int? = null; var stream: Int? = null
        var recognized = offset > 0
        var frames = 0
        while(offset + 9 <= data.size) {
            fun u(i: Int) = data[offset + i].toInt() and 255
            val length = (u(0) shl 16) or (u(1) shl 8) or u(2)
            val type = u(3); val flags = u(4)
            val id = ((u(5) and 127) shl 24) or (u(6) shl 16) or (u(7) shl 8) or u(8)
            if (length > data.size - offset - 9 || !validFrameHeader(length, type, flags, id, 0xffffff)) break
            recognized = recognized || recognizableFrameType(type)
            frames++
            val frameName = when (type) {
                0 -> "DATA"
                1 -> "HEADERS"
                2 -> "PRIORITY"
                3 -> "RST_STREAM"
                4 -> "SETTINGS"
                5 -> "PUSH_PROMISE"
                6 -> "PING"
                7 -> "GOAWAY"
                8 -> "WINDOW_UPDATE"
                9 -> "CONTINUATION"
                10 -> "ALTSVC"
                12 -> "ORIGIN"
                16 -> "PRIORITY_UPDATE"
                else -> "EXTENSION $type"
            }
            description.append("HTTP/2 $frameName · stream=$id · $length bytes\n")
            if(type == 1 && flags and 4 != 0 && length > 0) {
                var start = offset + 9
                val end = start + length
                val padding = if(flags and 8 != 0) data[start++].toInt() and 255 else 0
                if(flags and 32 != 0) start += 5
                if(start <= end - padding) {
                    val block = data.copyOfRange(start, end - padding)
                    val headers = runCatching { Http2HeaderDecoder.decode(block) }.getOrElse {
                        runCatching { Http2HeaderDecoder.decodePartial(block) }.getOrNull()?.let { partial ->
                            if (partial.missingDynamicCount > 0) {
                                description.append(AppI18n.http2MissingDynamic(partial.missingDynamicCount))
                            }
                            partial.headers
                        }
                    }
                    if(headers != null) {
                        // Expose actual decoded pseudo headers. A block depending on unknown
                        // previous HPACK state remains a frame, never guessed from another connection.
                        if(stream == null && headers.isNotEmpty()) {
                            host = headers[":authority"] ?: headers["host"]; path = headers[":path"]; method = headers[":method"]; status = headers[":status"]?.toIntOrNull(); stream = id
                        }
                        headers.forEach { (key, value) -> description.append(key).append(": ").append(value).append('\n') }
                    } else description.append(AppI18n.http2InvalidHeaderBlock())
                }
            }
            description.append('\n')
            offset += 9 + length
        }
        if(frames == 0 || !recognized) return null
        if(offset < data.size) description.append(AppI18n.http2RemainingFragment(data.size-offset))
        return Result(description.toString(), host, path, method, status, stream)
    }
}
