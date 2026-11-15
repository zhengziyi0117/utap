package dev.netguard.data

import java.util.Locale

enum class CaptureMode { ECAPTURE }
enum class CaptureState { IDLE, STARTING, RUNNING, ERROR }

data class CaptureConfig(
    val binary: String = "",
    val library: String = "/apex/com.android.conscrypt/lib64/libssl.so",
    val sslVersion: String = "",
    val pid: String = "",
    val targetPackage: String = "",
    val targetLabel: String = "",
)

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
    val direction: String = "请求",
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

)

fun formatBytes(value: Long): String = when {
    value < 1024 -> "$value B"
    value < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", value / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", value / 1048576.0)
}

