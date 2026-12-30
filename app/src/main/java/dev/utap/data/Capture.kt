package dev.utap.data

import java.util.Locale

enum class CaptureMode { ECAPTURE }
enum class CaptureState { IDLE, STARTING, RUNNING, ERROR }

data class CaptureConfig(
    val binary: String = "",
    val library: String = RootCapture.APEX_SSL_LIBRARY,
    val sslVersion: String = "",
    val pid: String = "",
    val targetPackage: String = "",
    val targetLabel: String = "",
)

data class WebSocketMessage(
    val timestamp: Long,
    val outgoing: Boolean,
    val opcode: Int,
    val payloadBase64: String,
    val textPreview: String = "",
    val byteCount: Int = 0,
    val truncated: Boolean = false,
) {
    val opcodeName: String get() = when (opcode) {
        1 -> "TEXT"
        2 -> "BIN"
        8 -> "CLOSE"
        9 -> "PING"
        10 -> "PONG"
        else -> "OP$opcode"
    }
}

data class Packet(
    val id: Long,
    val timestamp: Long = System.currentTimeMillis(),
    val app: String,
    val host: String,
    val path: String,
    val method: String,
    val status: Int? = null,
    val protocol: String = "HTTPS",
    val bytes: Long,
    val durationMs: Int? = null,
    val pid: Int,
    val request: String,
    val response: String = "",
    val demo: Boolean = false,
    val direction: String = AppI18n.directionRequest(),
    val truncated: Boolean = false,
    val threadName: String = "",
    val nativeUuid: String = "",
    val payloadBase64: String = "",
    val uid: Int? = null,
    val packageName: String = "",
    val nativeTimestamp: Long = 0,
    val connectionId: String = "",
    val streamId: Int? = null,
    val requestHeaders: String = "",
    val responseHeaders: String = "",
    val requestBodyBase64: String = "",
    val responseBodyBase64: String = "",
    val requestComplete: Boolean = false,
    val responseComplete: Boolean = false,
    val decodingNote: String = "",
    // HAR entity bodies may already be decoded while their original HTTP headers are retained.
    val requestBodyDecoded: Boolean = false,
    val responseBodyDecoded: Boolean = false,
    val webSocketMessages: List<WebSocketMessage> = emptyList(),
)

fun formatBytes(value: Long): String = when {
    value < 1024 -> "$value B"
    value < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", value / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", value / 1048576.0)
}

