package dev.utap.data

import dev.utap.proto.EcaptureProtocol

class EcaptureEventParser(private val emit: (Packet) -> Unit, private val selfPid: Int? = null, private val wallTime: () -> Long = System::currentTimeMillis) {
    private var sequence = System.currentTimeMillis()
    fun accept(event: EcaptureProtocol.Event) {
        if(event.captureFormat != EcaptureProtocol.CaptureFormat.CAPTURE_FORMAT_TEXT || event.payload.isEmpty) return
        val data = event.payload.toByteArray()
        val text = data.copyOfRange(0, minOf(data.size, 16384)).toString(Charsets.UTF_8)
        val first = text.lineSequence().firstOrNull().orEmpty()
        val request = Regex("^(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|CONNECT|TRACE) (\\S+) HTTP/([\\d.]+)").find(first)
        val response = Regex("^HTTP/[\\d.]+ (\\d{3})").find(first)
        val host = Regex("(?im)^host:\\s*([^\\r\\n]+)").find(text)?.groupValues?.get(1)?.trim()
        val endpoints = listOf(event.srcIp, event.dstIp).filter { it.isNotBlank() }.joinToString(" ↔ ")
        val read = event.direction == "read"
        val h2 = Http2Inspection.inspect(data)
        val content = h2?.headerText ?: text
        // Some vendor kernels expose a suspend offset mismatch in upstream ktime conversion.
        // Display local receive time and retain the producer's timestamp separately.
        emit(Packet(id = sequence++, timestamp = wallTime(), nativeTimestamp = event.timestamp,
            app = if(event.pid.toInt() == selfPid) "uTap" else event.pname.ifBlank { "PID ${event.pid}" }, pid = event.pid.toInt(), host = h2?.host ?: host ?: endpoints.ifBlank { AppI18n.unknownHost() },
            path = h2?.path ?: request?.groupValues?.get(2) ?: if(h2 != null) AppI18n.ecaptureHttp2FramePath() else AppI18n.ecaptureTlsEventPath(), method = h2?.method ?: request?.groupValues?.get(1) ?: if(response != null || h2?.status != null) "RESP" else if(h2 != null) "H2" else "TLS",
            status = h2?.status ?: response?.groupValues?.get(1)?.toIntOrNull(), protocol = if(h2 != null) "HTTP/2" else "TLS", bytes = maxOf(data.size.toLong(), event.originalLength.toLong()),
            request = if(!read) content else "", response = if(read) content else "", direction = if(read) AppI18n.directionReceive() else AppI18n.directionSend(),
            truncated = data.size > 16384 || event.originalLength > data.size,
            threadName = event.pname, nativeUuid = event.uuid,
            payloadBase64 = java.util.Base64.getEncoder().encodeToString(data.copyOfRange(0, minOf(data.size, 16384)))))
    }
}
